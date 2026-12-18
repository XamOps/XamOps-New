package com.xammer.cloud.xampulse.service.azure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.security.Signature;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertStore;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks an Azure VM's identity proof: the {@code signature} of the attested document from the VM's metadata service
 * ({@code /metadata/attested/document?nonce=...}), a base64 PKCS#7 SignedData that carries the signed JSON.
 * The checks, in order, all must pass:
 * <ol>
 *   <li>one signer, whose certificate is in the signature, and the signature over the content verifies with it (Azure
 *       lays its signature out unusually, see {@link #signatureVerifies});</li>
 *   <li>that certificate names {@code metadata.azure.com} or a subdomain of it (public Azure; Microsoft's guidance);</li>
 *   <li>the signed nonce is the one this server issued, the document was created within the last ten minutes (five
 *       minutes of clock skew allowed) and has not expired;</li>
 *   <li>{@code vmId} and {@code subscriptionId} are GUIDs;</li>
 *   <li>the signer's path to a root the JDK trusts builds and verifies now (intermediates fetched, see
 *       AzureIssuerCertificates). Last, because it is the only check that can make this server fetch anything.</li>
 * </ol>
 * Revocation is not checked: the signer certificate lives about three months and the nonce limits a proof to one
 * minute. The document says nothing of the VM's location or tags; the caller reads those from Azure.
 */
@Service("xpAzureAttestationVerifier")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class AzureAttestationVerifier {

    /** The VM and subscription, lower-cased; {@code sku} is the image SKU, for logs only. */
    public record Identity(String vmId, String subscriptionId, String sku) {}

    /** The proof is not acceptable. The message is for logs only and is never sent to the agent. */
    public static class Rejected extends RuntimeException {
        public Rejected(String message) {
            super(message);
        }
    }

    static final int MAX_CHARS = 32 * 1024;
    static final Duration MAX_AGE = Duration.ofMinutes(10);
    static final Duration MAX_SKEW = Duration.ofMinutes(5);
    /** Azure's timeStamp format, for example {@code 12/17/26 07:17:17 -0000}. */
    static final DateTimeFormatter AZURE_TIME = DateTimeFormatter.ofPattern("MM/dd/yy HH:mm:ss xx", Locale.ROOT);
    private static final String DOMAIN = "metadata.azure.com";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AzureIssuerCertificates issuers;
    private final Set<TrustAnchor> anchors;
    private final Clock clock;

    @Autowired
    public AzureAttestationVerifier(AzureIssuerCertificates issuers) {
        this(issuers, AzureIssuerCertificates.jdkTrustAnchors(), Clock.systemUTC());
    }

    public AzureAttestationVerifier(AzureIssuerCertificates issuers, Set<TrustAnchor> anchors, Clock clock) {
        this.issuers = issuers;
        this.anchors = Set.copyOf(anchors);
        this.clock = clock;
    }

    /**
     * @throws Rejected when the proof is not acceptable
     * @throws AzureIssuerCertificates.Unavailable when an issuer certificate could not be fetched (try again later)
     */
    public Identity verify(String attestation, String expectedNonce) {
        if (attestation == null || attestation.isBlank() || attestation.length() > MAX_CHARS || expectedNonce == null) {
            throw new Rejected("missing or oversized attestation");
        }
        byte[] der;
        try {
            der = Base64.getDecoder().decode(attestation.replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new Rejected("attestation is not base64");
        }

        CMSSignedData cms;
        byte[] content;
        X509Certificate signer;
        try {
            cms = new CMSSignedData(der);
            if (cms.getSignedContent() == null || !CMSObjectIdentifiers.data.getId().equals(cms.getSignedContentTypeOID())) {
                throw new Rejected("no signed data content");
            }
            content = (byte[]) cms.getSignedContent().getContent();
            Collection<SignerInformation> signers = cms.getSignerInfos().getSigners();
            if (signers.size() != 1) {
                throw new Rejected("expected one signer, found " + signers.size());
            }
            SignerInformation si = signers.iterator().next();
            @SuppressWarnings("unchecked")
            Collection<X509CertificateHolder> matches = cms.getCertificates().getMatches(si.getSID());
            if (matches.size() != 1) {
                throw new Rejected("signer certificate not in the signature");
            }
            signer = new JcaX509CertificateConverter().getCertificate(matches.iterator().next());
            if (!signatureVerifies(si, content, signer)) {
                throw new Rejected("signature does not verify");
            }
        } catch (Rejected e) {
            throw e;
        } catch (CMSException e) {
            throw new Rejected("signature does not verify or is not PKCS#7: " + e.getClass().getSimpleName());
        } catch (Exception e) {
            throw new Rejected("signature could not be checked: " + e.getClass().getSimpleName());
        }

        if (!namesMetadataService(signer)) {
            throw new Rejected("signer is not " + DOMAIN);
        }
        // The content checks first: they cost nothing, and a proof that fails them never makes this server fetch.
        Identity identity = identity(content, expectedNonce);
        checkPath(signer);
        return identity;
    }

    /**
     * Whether the signer's signature over the content verifies with its certificate.
     *
     * <p>Azure's documents carry no signed attributes, and their SignerInfo names the signature algorithm
     * ({@code sha256WithRSAEncryption}) where PKCS#7 names the digest ({@code sha256}), with {@code rsaEncryption} as the
     * signature algorithm. BouncyCastle cannot make a digest from a signature algorithm and throws, so every real Azure
     * proof was refused. Without signed attributes PKCS#7 signs the content itself (RFC 5652, section 5.4), so such a
     * signature is checked here, as RSA with the named SHA-2 digest over the content. Any other algorithm is refused. A
     * signature with signed attributes goes through BouncyCastle's standard check.
     */
    static boolean signatureVerifies(SignerInformation si, byte[] content, X509Certificate signer) throws Exception {
        if (si.getSignedAttributes() != null) {
            return si.verify(new JcaSimpleSignerInfoVerifierBuilder().build(signer));
        }
        String digest = si.getDigestAlgOID();
        String algorithm = RSA_BY_DIGEST.getOrDefault(digest, RSA_BY_SIGNATURE.get(digest));
        String encryption = si.getEncryptionAlgOID();
        if (algorithm == null || !(RSA_ENCRYPTION.equals(encryption) || algorithm.equals(RSA_BY_SIGNATURE.get(encryption)))) {
            throw new Rejected("unsupported signature algorithm " + digest + " / " + encryption);
        }
        Signature check = Signature.getInstance(algorithm);
        check.initVerify(signer.getPublicKey());
        check.update(content);
        return check.verify(si.getSignature());
    }

    private static final String RSA_ENCRYPTION = PKCSObjectIdentifiers.rsaEncryption.getId();
    /** A SignerInfo's digest algorithm, as PKCS#7 names it, to the RSA signature that uses it. */
    private static final Map<String, String> RSA_BY_DIGEST = Map.of(
            NISTObjectIdentifiers.id_sha256.getId(), "SHA256withRSA",
            NISTObjectIdentifiers.id_sha384.getId(), "SHA384withRSA",
            NISTObjectIdentifiers.id_sha512.getId(), "SHA512withRSA");
    /** The RSA signature algorithms, as Azure names them in the digest field. */
    private static final Map<String, String> RSA_BY_SIGNATURE = Map.of(
            PKCSObjectIdentifiers.sha256WithRSAEncryption.getId(), "SHA256withRSA",
            PKCSObjectIdentifiers.sha384WithRSAEncryption.getId(), "SHA384withRSA",
            PKCSObjectIdentifiers.sha512WithRSAEncryption.getId(), "SHA512withRSA");

    /** The signer certificate's DNS names include metadata.azure.com or a subdomain of it. */
    static boolean namesMetadataService(X509Certificate cert) {
        try {
            Collection<List<?>> names = cert.getSubjectAlternativeNames();
            if (names == null) {
                return false;
            }
            for (List<?> n : names) {
                if (n.size() >= 2 && Integer.valueOf(2).equals(n.get(0)) && n.get(1) instanceof String dns) {
                    String d = dns.toLowerCase(Locale.ROOT);
                    if (d.equals(DOMAIN) || (d.endsWith("." + DOMAIN) && !d.startsWith("*"))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private void checkPath(X509Certificate signer) {
        List<X509Certificate> candidates = new ArrayList<>(issuers.issuersOf(signer, anchors));
        candidates.add(signer);
        try {
            X509CertSelector target = new X509CertSelector();
            target.setCertificate(signer);
            PKIXBuilderParameters params = new PKIXBuilderParameters(anchors, target);
            params.setRevocationEnabled(false);
            params.setDate(Date.from(clock.instant()));
            params.addCertStore(CertStore.getInstance("Collection", new CollectionCertStoreParameters(candidates)));
            CertPathBuilder.getInstance("PKIX").build(params);
        } catch (Exception e) {
            throw new Rejected("signer does not chain to a trusted root: " + e.getClass().getSimpleName());
        }
    }

    private Identity identity(byte[] content, String expectedNonce) {
        JsonNode doc;
        try {
            doc = JSON.readTree(content);
        } catch (Exception e) {
            throw new Rejected("signed content is not JSON");
        }
        if (doc == null || !doc.isObject()) {
            throw new Rejected("signed content is not a JSON object");
        }
        if (!expectedNonce.equals(doc.path("nonce").asText(null))) {
            throw new Rejected("signed nonce differs");
        }
        Instant now = clock.instant();
        Instant created = time(doc.path("timeStamp").path("createdOn").asText(null), "createdOn");
        Instant expires = time(doc.path("timeStamp").path("expiresOn").asText(null), "expiresOn");
        if (created.isAfter(now.plus(MAX_SKEW)) || created.isBefore(now.minus(MAX_AGE))) {
            throw new Rejected("document is not fresh");
        }
        if (!expires.isAfter(now)) {
            throw new Rejected("document has expired");
        }
        String vmId = doc.path("vmId").asText(null);
        String subscriptionId = doc.path("subscriptionId").asText(null);
        if (!HostIds.isGuid(vmId) || !HostIds.isGuid(subscriptionId)) {
            throw new Rejected("vmId or subscriptionId is not a GUID");
        }
        String sku = doc.path("sku").asText("");
        return new Identity(vmId.toLowerCase(Locale.ROOT), subscriptionId.toLowerCase(Locale.ROOT),
                sku.length() > 64 ? sku.substring(0, 64) : sku);
    }

    private static Instant time(String s, String field) {
        if (s == null) {
            throw new Rejected("no " + field);
        }
        try {
            return OffsetDateTime.parse(s.trim(), AZURE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            throw new Rejected(field + " is not in Azure's format");
        }
    }
}
