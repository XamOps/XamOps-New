package com.xammer.cloud.xampulse.service.azure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Azure identity proof against a made-up CA shaped like Azure's (see AzureTestPki): what passes, and each way a
 * proof can be forged, replayed, stale or uncheckable.
 */
class AzureAttestationVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-17T07:20:00Z");
    private static final String VM = "0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final String SUB = "11111111-2222-4333-8444-555555555555";
    private static final String NONCE = "0123456789abcdef0123456789abcdef";

    private static AzureTestPki pki;
    private static AzureTestPki otherPki;
    private static AzureTestPki.Signer good;

    private final Map<String, byte[]> served = new HashMap<>();
    private final List<URI> fetched = new ArrayList<>();
    private AzureAttestationVerifier verifier;

    @BeforeAll
    static void pki() throws Exception {
        pki = new AzureTestPki("Test", NOW);
        otherPki = new AzureTestPki("Other", NOW);
        good = pki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "eastus.metadata.azure.com", "metadata.azure.com");
    }

    @BeforeEach
    void setUp() throws Exception {
        served.put(AzureTestPki.INTERMEDIATE_URL, pki.intermediate.getEncoded());
        verifier = verifierAt(NOW, pki.root);
    }

    private AzureAttestationVerifier verifierAt(Instant now, X509Certificate... roots) {
        AzureIssuerCertificates issuers = new AzureIssuerCertificates(uri -> {
            fetched.add(uri);
            byte[] b = served.get(uri.toString());
            if (b == null) {
                throw new IOException("HTTP 404");
            }
            return b;
        });
        Set<TrustAnchor> anchors = new java.util.HashSet<>();
        for (X509Certificate r : roots) {
            anchors.add(new TrustAnchor(r, null));
        }
        return new AzureAttestationVerifier(issuers, anchors, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static String doc(String nonce) {
        return AzureTestPki.document(nonce, VM, SUB, NOW.minusSeconds(163), NOW.plusSeconds(6 * 3600 - 163));
    }

    // ------------------------------------------------------------------ accepted

    @Test
    void aProofSignedByAzuresChainGivesTheVmAndSubscription() throws Exception {
        String upper = AzureTestPki.document(NONCE, VM.toUpperCase(), SUB.toUpperCase(), NOW.minusSeconds(163), NOW.plusSeconds(3600));
        AzureAttestationVerifier.Identity id = verifier.verify(good.sign(upper), NONCE);
        assertEquals(VM, id.vmId(), "lower-cased: the host id must not depend on how Azure printed the GUID");
        assertEquals(SUB, id.subscriptionId());
        assertEquals("server", id.sku());
        assertEquals(List.of(URI.create(AzureTestPki.INTERMEDIATE_URL)), fetched, "the intermediate is fetched from the signer's link");
    }

    @Test
    void theIntermediateIsFetchedOnceAndThenReused() throws Exception {
        verifier.verify(good.sign(doc(NONCE)), NONCE);
        verifier.verify(good.sign(doc(NONCE)), NONCE);
        assertEquals(1, fetched.size());
    }

    @Test
    void lineBreaksInTheBase64AreIgnored() throws Exception {
        String b64 = good.sign(doc(NONCE));
        String wrapped = b64.replaceAll("(.{76})", "$1\n");
        assertEquals(VM, verifier.verify(wrapped, NONCE).vmId());
    }

    @Test
    void fiveMinutesOfClockSkewAreAllowed() throws Exception {
        String ahead = AzureTestPki.document(NONCE, VM, SUB, NOW.plusSeconds(4 * 60), NOW.plusSeconds(3600));
        assertEquals(VM, verifier.verify(good.sign(ahead), NONCE).vmId());
    }

    @Test
    void azuresTimeFormatIsRead() {
        assertEquals(Instant.parse("2026-12-17T07:17:17Z"),
                OffsetDateTime.parse("12/17/26 07:17:17 -0000", AzureAttestationVerifier.AZURE_TIME).toInstant());
        assertEquals(Instant.parse("2026-12-17T07:17:17Z"),
                OffsetDateTime.parse("12/17/26 07:17:17 +0000", AzureAttestationVerifier.AZURE_TIME).toInstant());
        assertEquals(Instant.parse("2026-12-17T01:47:17Z"),
                OffsetDateTime.parse("12/17/26 07:17:17 +0530", AzureAttestationVerifier.AZURE_TIME).toInstant());
    }

    // ------------------------------------------------------------------ forged

    @Test
    void contentChangedAfterSigningIsRejected() throws Exception {
        byte[] der = Base64.getDecoder().decode(good.sign(doc(NONCE)));
        byte[] vm = VM.getBytes(StandardCharsets.US_ASCII);
        int at = indexOf(der, vm);
        assertTrue(at > 0);
        der[at] = (byte) (der[at] == '0' ? '1' : '0'); // another VM's id, same length
        assertRejected(Base64.getEncoder().encodeToString(der), NONCE);
    }

    @Test
    void aSignerThatDoesNotNameTheMetadataServiceIsRejected() throws Exception {
        var s = pki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "metadata.azure.com.attacker.example", "attacker.example");
        assertRejected(s.sign(doc(NONCE)), NONCE);
        var lookalike = pki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "evilmetadata.azure.com");
        assertRejected(lookalike.sign(doc(NONCE)), NONCE);
        var none = pki.signer(NOW, AzureTestPki.INTERMEDIATE_URL);
        assertRejected(none.sign(doc(NONCE)), NONCE);
        assertTrue(fetched.isEmpty(), "rejected before anything is fetched");
    }

    @Test
    void aSelfSignedSignerIsRejectedWithoutFetching() throws Exception {
        var s = AzureTestPki.selfSigned(NOW, "metadata.azure.com");
        assertRejected(s.sign(doc(NONCE)), NONCE);
        assertTrue(fetched.isEmpty());
    }

    @Test
    void aChainToARootTheServerDoesNotTrustIsRejected() throws Exception {
        served.put(AzureTestPki.INTERMEDIATE_URL, otherPki.intermediate.getEncoded());
        var s = otherPki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "metadata.azure.com");
        assertRejected(s.sign(doc(NONCE)), NONCE);
    }

    @Test
    void anIntermediateFromTheWrongCaDoesNotCompleteTheChainAndIsNotRemembered() throws Exception {
        served.put(AzureTestPki.INTERMEDIATE_URL, otherPki.intermediate.getEncoded());
        assertRejected(good.sign(doc(NONCE)), NONCE);
        served.put(AzureTestPki.INTERMEDIATE_URL, pki.intermediate.getEncoded());
        assertEquals(VM, verifier.verify(good.sign(doc(NONCE)), NONCE).vmId(), "a wrong answer must not block Azure for a day");
        assertEquals(2, fetched.size());
    }

    @Test
    void aForgedSignerPointingAtTheRealIntermediateDoesNotDisplaceIt() throws Exception {
        verifier.verify(good.sign(doc(NONCE)), NONCE); // the real intermediate is now cached
        var forged = otherPki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "metadata.azure.com");
        assertRejected(forged.sign(doc(NONCE)), NONCE);
        assertEquals(VM, verifier.verify(good.sign(doc(NONCE)), NONCE).vmId());
        assertEquals(1, fetched.size());
    }

    @Test
    void aLinkToAnotherHostIsNeverFetched() throws Exception {
        String evil = "http://attacker.example/Test%20Issuing%20CA.crt";
        served.put(evil, pki.intermediate.getEncoded());
        var s = pki.signer(NOW, evil, "metadata.azure.com");
        assertRejected(s.sign(doc(NONCE)), NONCE);
        assertTrue(fetched.isEmpty(), "only Microsoft's certificate hosts are fetched from");
        for (String bad : List.of("http://www.microsoft.com:8080/x.crt", "http://user@www.microsoft.com/x.crt",
                "ftp://www.microsoft.com/x.crt", "file:///etc/passwd", "http://www.microsoft.com.attacker.example/x.crt")) {
            var t = pki.signer(NOW, bad, "metadata.azure.com");
            assertTrue(AzureIssuerCertificates.caIssuersUri(t.cert()).isEmpty(), bad);
        }
        assertTrue(AzureIssuerCertificates.caIssuersUri(good.cert()).isPresent());
    }

    @Test
    void anExpiredSignerCertificateIsRejected() throws Exception {
        var s = pki.signer(NOW.minusSeconds(90L * 86_400), NOW.minusSeconds(30), AzureTestPki.INTERMEDIATE_URL, "metadata.azure.com");
        assertRejected(s.sign(doc(NONCE)), NONCE);
    }

    @Test
    void twoSignersAreRejected() throws Exception {
        var other = pki.signer(NOW, AzureTestPki.INTERMEDIATE_URL, "metadata.azure.com");
        byte[] der = AzureTestPki.signDer(doc(NONCE).getBytes(StandardCharsets.UTF_8), true, good, other);
        assertRejected(Base64.getEncoder().encodeToString(der), NONCE);
    }

    @Test
    void aDetachedSignatureIsRejected() throws Exception {
        byte[] der = AzureTestPki.signDer(doc(NONCE).getBytes(StandardCharsets.UTF_8), false, good);
        assertRejected(Base64.getEncoder().encodeToString(der), NONCE);
    }

    @Test
    void anythingThatIsNotAProofIsRejected() {
        assertRejected(null, NONCE);
        assertRejected("", NONCE);
        assertRejected("   ", NONCE);
        assertRejected("not base64 !!", NONCE);
        assertRejected(Base64.getEncoder().encodeToString("{\"nonce\":\"x\"}".getBytes(StandardCharsets.UTF_8)), NONCE);
        assertRejected("A".repeat(AzureAttestationVerifier.MAX_CHARS + 4), NONCE);
    }

    @Test
    void signedContentThatIsNotADocumentIsRejected() throws Exception {
        assertRejected(good.sign("not json"), NONCE);
        assertRejected(good.sign("[1,2]"), NONCE);
        assertRejected(good.sign(AzureTestPki.document(NONCE, "not-a-guid", SUB, NOW, NOW.plusSeconds(3600))), NONCE);
        assertRejected(good.sign(AzureTestPki.document(NONCE, VM, "../../x", NOW, NOW.plusSeconds(3600))), NONCE);
        assertRejected(good.sign(doc(NONCE).replace("createdOn", "created")), NONCE);
        assertRejected(good.sign(doc(NONCE).replace(" -0000", "Z")), NONCE);
    }

    // ------------------------------------------------------------------ replayed or stale

    @Test
    void aProofForAnotherNonceIsRejected() throws Exception {
        assertRejected(good.sign(doc("ffffffffffffffffffffffffffffffff")), NONCE);
        assertRejected(good.sign(doc(NONCE)), null);
        assertTrue(fetched.isEmpty(), "the nonce is checked before anything is fetched");
    }

    @Test
    void aDocumentOlderThanTenMinutesIsRejected() throws Exception {
        String old = AzureTestPki.document(NONCE, VM, SUB, NOW.minusSeconds(11 * 60), NOW.plusSeconds(3600));
        assertRejected(good.sign(old), NONCE);
        assertTrue(fetched.isEmpty());
    }

    @Test
    void aDocumentFromMoreThanFiveMinutesAheadIsRejected() throws Exception {
        String ahead = AzureTestPki.document(NONCE, VM, SUB, NOW.plusSeconds(6 * 60), NOW.plusSeconds(3600));
        assertRejected(good.sign(ahead), NONCE);
    }

    @Test
    void anExpiredDocumentIsRejected() throws Exception {
        String expired = AzureTestPki.document(NONCE, VM, SUB, NOW.minusSeconds(120), NOW);
        assertRejected(good.sign(expired), NONCE);
    }

    // ------------------------------------------------------------------ uncheckable now

    @Test
    void anIntermediateThatCannotBeFetchedMeansTryAgainNotNo() throws Exception {
        served.clear();
        String proof = good.sign(doc(NONCE));
        assertThrows(AzureIssuerCertificates.Unavailable.class, () -> verifier.verify(proof, NONCE));
        served.put(AzureTestPki.INTERMEDIATE_URL, pki.intermediate.getEncoded());
        assertEquals(VM, verifier.verify(proof, NONCE).vmId(), "a failed fetch is not remembered");
    }

    @Test
    void aFetchedFileThatIsNotACertificateMeansTryAgain() throws Exception {
        served.put(AzureTestPki.INTERMEDIATE_URL, "<html>maintenance</html>".getBytes(StandardCharsets.UTF_8));
        String proof = good.sign(doc(NONCE));
        assertThrows(AzureIssuerCertificates.Unavailable.class, () -> verifier.verify(proof, NONCE));
        served.put(AzureTestPki.INTERMEDIATE_URL, new byte[AzureIssuerCertificates.MAX_BYTES + 1]);
        assertThrows(AzureIssuerCertificates.Unavailable.class, () -> verifier.verify(proof, NONCE));
    }

    @Test
    void theJdkTrustsRootsForTheRealChain() {
        Set<TrustAnchor> anchors = AzureIssuerCertificates.jdkTrustAnchors();
        assertTrue(anchors.stream().anyMatch(a -> a.getTrustedCert().getSubjectX500Principal().getName().contains("DigiCert Global Root G2")),
                "Azure's chain ends at DigiCert Global Root G2 (seen 2026-12-17)");
    }

    // ------------------------------------------------------------------ names

    @Test
    void onlyTheMetadataServiceAndItsSubdomainsAreAccepted() throws Exception {
        assertTrue(AzureAttestationVerifier.namesMetadataService(good.cert()));
        assertTrue(AzureAttestationVerifier.namesMetadataService(pki.signer(NOW, (String) null, "METADATA.AZURE.COM").cert()));
        assertTrue(AzureAttestationVerifier.namesMetadataService(pki.signer(NOW, (String) null, "centralindia.metadata.azure.com").cert()));
        assertFalse(AzureAttestationVerifier.namesMetadataService(pki.signer(NOW, (String) null, "*.metadata.azure.com").cert()));
        assertFalse(AzureAttestationVerifier.namesMetadataService(pki.signer(NOW, (String) null, "metadata.azure.com.example").cert()));
        assertFalse(AzureAttestationVerifier.namesMetadataService(pki.signer(NOW, (String) null, "azure.com").cert()));
    }

    private void assertRejected(String proof, String nonce) {
        assertThrows(AzureAttestationVerifier.Rejected.class, () -> verifier.verify(proof, nonce));
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
