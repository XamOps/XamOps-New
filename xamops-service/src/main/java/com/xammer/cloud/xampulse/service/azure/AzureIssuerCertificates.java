package com.xammer.cloud.xampulse.service.azure;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bouncycastle.asn1.ASN1IA5String;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The certificates between an Azure attested document's signer and a root the JDK trusts. The metadata service puts
 * only the signer ({@code CN=metadata.azure.com}) in the signature, and Microsoft asks relying parties not to pin its
 * intermediates, so each one is fetched from the "CA issuers" address its child certificate names (the Authority
 * Information Access extension) and cached for a day. On 2026-12-17 the chain was: signer, "Microsoft TLS G2 RSA CA OCSP
 * 10", "Microsoft TLS RSA Root G2" (cross-signed), then "DigiCert Global Root G2", which the JDK trusts.
 *
 * <p>Only certificate files on Microsoft's own certificate hosts are fetched ({@code /pkiops/certs/*.crt}, as Azure's
 * chain names them): a forged signer cannot make this server request anything else. Every check before this one uses
 * data a caller controls, so the server fetches at most {@link #FETCH_BUDGET} files per {@link #FETCH_WINDOW}, whoever
 * asks; past that, a proof that needs a fetch is answered "try again later". Azure's real chain needs two fetches a day.
 * A fetched certificate is kept only when it really issued the certificate that linked to it, so a wrong answer
 * cannot block Azure enrolment for the day. Even then it is only a candidate: {@link AzureAttestationVerifier} still
 * builds and checks the whole path to a trusted root.
 */
@Component("xpAzureIssuerCertificates")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class AzureIssuerCertificates {

    private static final Logger log = LoggerFactory.getLogger(AzureIssuerCertificates.class);

    static final Set<String> ALLOWED_HOSTS = Set.of("www.microsoft.com", "caissuers.microsoft.com");
    /** Signer, at most three intermediates, then a root: more than that is not a chain Azure uses. */
    static final int MAX_FETCHES = 3;
    static final int MAX_BYTES = 16 * 1024;
    static final Duration TIMEOUT = Duration.ofSeconds(5);
    static final String CERT_PATH = "/pkiops/certs/";
    static final int FETCH_BUDGET = 20;
    static final Duration FETCH_WINDOW = Duration.ofMinutes(10);

    /** Something that cannot be checked right now (a fetch failed). The agent is told to try again later. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    /** Fetches one certificate file; replaced in tests. */
    @FunctionalInterface
    public interface Fetcher {
        byte[] get(URI uri) throws IOException, InterruptedException;
    }

    private final Fetcher fetcher;
    private final Clock clock;
    private final Cache<String, X509Certificate> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(24)).maximumSize(64).build();
    private Instant windowStart = Instant.EPOCH;
    private int fetchesInWindow;
    private boolean warnedInWindow;

    public AzureIssuerCertificates() {
        this(httpFetcher(), Clock.systemUTC());
    }

    public AzureIssuerCertificates(Fetcher fetcher) {
        this(fetcher, Clock.systemUTC());
    }

    public AzureIssuerCertificates(Fetcher fetcher, Clock clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    /**
     * The issuers above {@code signer}, nearest first, stopping at the first one a trust anchor issued.
     *
     * @throws Unavailable when a certificate the chain needs could not be fetched, or this window's fetches are spent
     */
    public List<X509Certificate> issuersOf(X509Certificate signer, Set<TrustAnchor> anchors) {
        Set<String> anchorSubjects = new HashSet<>();
        for (TrustAnchor a : anchors) {
            if (a.getTrustedCert() != null) {
                anchorSubjects.add(a.getTrustedCert().getSubjectX500Principal().getName());
            }
        }
        List<X509Certificate> out = new ArrayList<>();
        X509Certificate current = signer;
        for (int i = 0; i < MAX_FETCHES; i++) {
            if (anchorSubjects.contains(current.getIssuerX500Principal().getName()) || selfIssued(current)) {
                break;
            }
            Optional<URI> uri = caIssuersUri(current);
            if (uri.isEmpty()) {
                break; // nothing to follow: the path check decides
            }
            String key = uri.get().toString();
            X509Certificate issuer = cache.getIfPresent(key);
            if (issuer == null) {
                if (!takeFetch()) {
                    throw new Unavailable("too many issuer certificate fetches; try again later");
                }
                issuer = fetch(uri.get());
                if (!issued(issuer, current)) {
                    // Not the certificate the link promised (a forged signer pointing at another real one, or a bad
                    // answer on the way): kept out of the cache, and the path check refuses.
                    break;
                }
                cache.put(key, issuer);
            } else if (!issued(issuer, current)) {
                break;
            }
            out.add(issuer);
            current = issuer;
        }
        return out;
    }

    /** One fetch from the budget, or false when this window's budget is spent (logged once per window). */
    private synchronized boolean takeFetch() {
        Instant now = clock.instant();
        if (!now.isBefore(windowStart.plus(FETCH_WINDOW))) {
            windowStart = now;
            fetchesInWindow = 0;
            warnedInWindow = false;
        }
        if (fetchesInWindow >= FETCH_BUDGET) {
            if (!warnedInWindow) {
                warnedInWindow = true;
                log.warn("XamPulse: {} Azure issuer certificate fetches in {} minutes; more wait for the next window",
                        FETCH_BUDGET, FETCH_WINDOW.toMinutes());
            }
            return false;
        }
        fetchesInWindow++;
        return true;
    }

    /** {@code issuer} is named as {@code child}'s issuer and its key verifies {@code child}'s signature. */
    static boolean issued(X509Certificate issuer, X509Certificate child) {
        if (!issuer.getSubjectX500Principal().equals(child.getIssuerX500Principal())) {
            return false;
        }
        try {
            child.verify(issuer.getPublicKey());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The first "CA issuers" address that is a certificate file on an allowed Microsoft host, http or https. */
    static Optional<URI> caIssuersUri(X509Certificate cert) {
        byte[] ext = cert.getExtensionValue(Extension.authorityInfoAccess.getId());
        if (ext == null) {
            return Optional.empty();
        }
        try {
            AuthorityInformationAccess aia = AuthorityInformationAccess.getInstance(JcaX509ExtensionUtils.parseExtensionValue(ext));
            for (AccessDescription d : aia.getAccessDescriptions()) {
                if (!AccessDescription.id_ad_caIssuers.equals(d.getAccessMethod())
                        || d.getAccessLocation().getTagNo() != GeneralName.uniformResourceIdentifier) {
                    continue;
                }
                URI uri = URI.create(ASN1IA5String.getInstance(d.getAccessLocation().getName()).getString());
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                String path = uri.getRawPath() == null ? "" : uri.getRawPath().toLowerCase(Locale.ROOT);
                if ((scheme.equals("http") || scheme.equals("https")) && ALLOWED_HOSTS.contains(host)
                        && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 80 || uri.getPort() == 443)
                        && path.startsWith(CERT_PATH) && path.endsWith(".crt") && !path.contains("..") && !path.contains("%2f")
                        && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                    return Optional.of(uri);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    private X509Certificate fetch(URI uri) {
        try {
            byte[] body = fetcher.get(uri);
            if (body == null || body.length == 0 || body.length > MAX_BYTES) {
                throw new Unavailable("issuer certificate has an unexpected size");
            }
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(body));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted");
        } catch (Unavailable e) {
            throw e;
        } catch (Exception e) {
            log.warn("XamPulse Azure issuer certificate could not be fetched from {}: {}", uri.getHost(), e.getClass().getSimpleName());
            throw new Unavailable("issuer certificate could not be fetched");
        }
    }

    private static boolean selfIssued(X509Certificate c) {
        return c.getIssuerX500Principal().equals(c.getSubjectX500Principal());
    }

    /** The JDK's trusted roots (its cacerts), the same set TLS connections from this server trust. */
    public static Set<TrustAnchor> jdkTrustAnchors() {
        try {
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((KeyStore) null);
            Set<TrustAnchor> out = new HashSet<>();
            for (TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager x) {
                    for (X509Certificate c : x.getAcceptedIssuers()) {
                        out.add(new TrustAnchor(c, null));
                    }
                }
            }
            if (out.isEmpty()) {
                throw new IllegalStateException("the JDK trusts no root certificates");
            }
            return Set.copyOf(out);
        } catch (Exception e) {
            throw new IllegalStateException("could not read the JDK's trusted root certificates", e);
        }
    }

    /** Plain GET, no redirects, five-second limits, at most {@link #MAX_BYTES} read. */
    static Fetcher httpFetcher() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
        return uri -> {
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build();
            HttpResponse<InputStream> res = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = res.body()) {
                if (res.statusCode() != 200) {
                    throw new IOException("HTTP " + res.statusCode());
                }
                byte[] b = in.readNBytes(MAX_BYTES + 1);
                if (b.length > MAX_BYTES) {
                    throw new IOException("too large");
                }
                return b;
            }
        };
    }
}
