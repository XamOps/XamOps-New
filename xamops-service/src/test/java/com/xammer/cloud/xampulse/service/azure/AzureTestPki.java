package com.xammer.cloud.xampulse.service.azure;

import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Set;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.cms.IssuerAndSerialNumber;
import org.bouncycastle.asn1.cms.SignedData;
import org.bouncycastle.asn1.cms.SignerIdentifier;
import org.bouncycastle.asn1.cms.SignerInfo;
import org.bouncycastle.asn1.cms.Time;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A made-up certificate authority shaped like the one behind Azure's attested documents: a root, an intermediate the
 * signer's "CA issuers" link points to, and a signer certificate. Everything is generated per test run; no real
 * Microsoft certificate, subscription or VM id is involved.
 */
final class AzureTestPki {

    static final String INTERMEDIATE_URL = "http://www.microsoft.com/pkiops/certs/Test%20Issuing%20CA.crt";
    private static final AtomicLong SERIAL = new AtomicLong(1000);
    private static final DateTimeFormatter AZURE_TIME = DateTimeFormatter.ofPattern("MM/dd/yy HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);

    /**
     * The signing time stamped into every signature. Fixed to the test clock rather than the real one: the signature
     * check compares it with the certificate's validity, and the certificates are dated around the test clock.
     */
    final Instant signingTime;
    final KeyPair rootKey;
    final X509Certificate root;
    final KeyPair intermediateKey;
    final X509Certificate intermediate;

    AzureTestPki(String name, Instant now) throws Exception {
        signingTime = now.minusSeconds(60);
        rootKey = rsa();
        root = ca(new X500Name("CN=" + name + " Root"), rootKey, new X500Name("CN=" + name + " Root"), rootKey.getPrivate(), now, null);
        intermediateKey = rsa();
        intermediate = ca(new X500Name("CN=" + name + " Issuing CA"), intermediateKey, new X500Name("CN=" + name + " Root"),
                rootKey.getPrivate(), now, null);
    }

    static KeyPair rsa() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    /** A signer certificate issued by the intermediate, with these DNS names and this "CA issuers" link (null: none). */
    Signer signer(Instant now, String aiaUrl, String... dnsNames) throws Exception {
        return signer(now.minusSeconds(86_400), now.plusSeconds(90L * 86_400), aiaUrl, dnsNames);
    }

    Signer signer(Instant notBefore, Instant notAfter, String aiaUrl, String... dnsNames) throws Exception {
        KeyPair kp = rsa();
        X509Certificate cert = leaf(new X500Name("CN=metadata.azure.com"), kp, intermediate.getSubjectX500Principal().getName(),
                intermediateKey.getPrivate(), notBefore, notAfter, aiaUrl, dnsNames);
        return new Signer(kp.getPrivate(), cert, signingTime);
    }

    /** A self-signed signer certificate: right name, no issuer anyone trusts. */
    static Signer selfSigned(Instant now, String... dnsNames) throws Exception {
        KeyPair kp = rsa();
        X509Certificate cert = leaf(new X500Name("CN=metadata.azure.com"), kp, "CN=metadata.azure.com", kp.getPrivate(),
                now.minusSeconds(86_400), now.plusSeconds(86_400), null, dnsNames);
        return new Signer(kp.getPrivate(), cert, now.minusSeconds(60));
    }

    record Signer(PrivateKey key, X509Certificate cert, Instant signingTime) {

        /** The base64 PKCS#7 an Azure VM's metadata service returns as {@code signature}, over this JSON. */
        String sign(String json) throws Exception {
            return Base64.getEncoder().encodeToString(signDer(json.getBytes(StandardCharsets.UTF_8), true, this));
        }

        /**
         * The same, laid out exactly as Azure's metadata service lays it out (checked against a real document): no
         * signed attributes, {@code sha256WithRSAEncryption} in both digest fields and {@code rsaEncryption} as the
         * signature algorithm, the RSA signature made over the JSON itself.
         */
        String signAsAzure(String json) throws Exception {
            return Base64.getEncoder().encodeToString(signWithoutAttributes(json.getBytes(StandardCharsets.UTF_8),
                    PKCSObjectIdentifiers.sha256WithRSAEncryption, "SHA256withRSA", key, cert));
        }
    }

    /**
     * A SignedData with one SignerInfo and no signed attributes: {@code digestField} is written in both digest algorithm
     * fields, and the signature is {@code algorithm} by {@code key} over the content, as for Azure's documents.
     */
    static byte[] signWithoutAttributes(byte[] content, ASN1ObjectIdentifier digestField, String algorithm, PrivateKey key,
                                        X509Certificate cert) throws Exception {
        Signature s = Signature.getInstance(algorithm);
        s.initSign(key);
        s.update(content);
        AlgorithmIdentifier digest = new AlgorithmIdentifier(digestField, DERNull.INSTANCE);
        X509CertificateHolder holder = new JcaX509CertificateHolder(cert);
        SignerInfo signerInfo = new SignerInfo(
                new SignerIdentifier(new IssuerAndSerialNumber(holder.getIssuer(), holder.getSerialNumber())),
                digest, (ASN1Set) null, new AlgorithmIdentifier(PKCSObjectIdentifiers.rsaEncryption, DERNull.INSTANCE),
                new DEROctetString(s.sign()), (ASN1Set) null);
        SignedData signedData = new SignedData(new DERSet(digest),
                new ContentInfo(CMSObjectIdentifiers.data, new DEROctetString(content)),
                new DERSet(holder.toASN1Structure()), null, new DERSet(signerInfo));
        return new ContentInfo(CMSObjectIdentifiers.signedData, signedData).getEncoded(ASN1Encoding.DER);
    }

    static byte[] signDer(byte[] content, boolean encapsulate, Signer... signers) throws Exception {
        CMSSignedDataGenerator gen = new CMSSignedDataGenerator();
        for (Signer s : signers) {
            ContentSigner cs = new JcaContentSignerBuilder("SHA256withRSA").build(s.key());
            ASN1EncodableVector attrs = new ASN1EncodableVector();
            attrs.add(new Attribute(CMSAttributes.signingTime, new DERSet(new Time(Date.from(s.signingTime())))));
            gen.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build())
                    .setSignedAttributeGenerator(new DefaultSignedAttributeTableGenerator(new AttributeTable(attrs)))
                    .build(cs, s.cert()));
            gen.addCertificate(new JcaX509CertificateHolder(s.cert()));
        }
        return gen.generate(new CMSProcessableByteArray(content), encapsulate).getEncoded();
    }

    /** The signed JSON of an attested document, laid out as Azure lays it out. */
    static String document(String nonce, String vmId, String subscriptionId, Instant createdOn, Instant expiresOn) {
        return "{\"licenseType\":\"\",\"nonce\":\"" + nonce + "\",\"plan\":{\"name\":\"\",\"product\":\"\",\"publisher\":\"\"},"
                + "\"sku\":\"server\",\"subscriptionId\":\"" + subscriptionId + "\",\"timeStamp\":{\"createdOn\":\""
                + AZURE_TIME.format(createdOn) + " -0000\",\"expiresOn\":\"" + AZURE_TIME.format(expiresOn) + " -0000\"},"
                + "\"vmId\":\"" + vmId + "\"}";
    }

    private static X509Certificate ca(X500Name subject, KeyPair kp, X500Name issuer, PrivateKey issuerKey, Instant now,
                                      String aiaUrl) throws Exception {
        X509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(issuer, BigInteger.valueOf(SERIAL.incrementAndGet()),
                Date.from(now.minusSeconds(365L * 86_400)), Date.from(now.plusSeconds(5L * 365 * 86_400)), subject, kp.getPublic());
        b.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        if (aiaUrl != null) {
            b.addExtension(Extension.authorityInfoAccess, false, aia(aiaUrl));
        }
        return sign(b, issuerKey);
    }

    private static X509Certificate leaf(X500Name subject, KeyPair kp, String issuerDn, PrivateKey issuerKey, Instant notBefore,
                                        Instant notAfter, String aiaUrl, String... dnsNames) throws Exception {
        X509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(new X500Name(issuerDn), BigInteger.valueOf(SERIAL.incrementAndGet()),
                Date.from(notBefore), Date.from(notAfter), subject, kp.getPublic());
        b.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        if (dnsNames.length > 0) {
            GeneralName[] names = new GeneralName[dnsNames.length];
            for (int i = 0; i < dnsNames.length; i++) {
                names[i] = new GeneralName(GeneralName.dNSName, dnsNames[i]);
            }
            b.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(names));
        }
        if (aiaUrl != null) {
            b.addExtension(Extension.authorityInfoAccess, false, aia(aiaUrl));
        }
        return sign(b, issuerKey);
    }

    private static AuthorityInformationAccess aia(String url) {
        return new AuthorityInformationAccess(new AccessDescription(AccessDescription.id_ad_caIssuers,
                new GeneralName(GeneralName.uniformResourceIdentifier, url)));
    }

    private static X509Certificate sign(X509v3CertificateBuilder b, PrivateKey issuerKey) throws Exception {
        return new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuerKey)));
    }
}
