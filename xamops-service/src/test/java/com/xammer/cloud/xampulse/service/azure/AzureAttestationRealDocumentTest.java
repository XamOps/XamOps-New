package com.xammer.cloud.xampulse.service.azure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bouncycastle.cms.CMSSignedData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A real attested document from an Azure VM, checked against Microsoft's real chain (fetched live) and the JDK's
 * roots. Runs only when {@code XP_AZURE_PROOF_FILE} names a file holding the metadata service's answer
 * ({@code {"encoding":"pkcs7","signature":"..."}}) and {@code XP_AZURE_PROOF_NONCE} the nonce it was asked with.
 * Such a file names a real subscription and VM: keep it out of the repository.
 *
 * <p>The clock is set a minute after the document's own {@code createdOn}, so a capture from earlier in the day can
 * be checked; freshness itself is covered by AzureAttestationVerifierTest.
 */
@EnabledIfEnvironmentVariable(named = "XP_AZURE_PROOF_FILE", matches = ".+")
class AzureAttestationRealDocumentTest {

    @Test
    void aRealAttestedDocumentChecksOut() throws Exception {
        JsonNode answer = new ObjectMapper().readTree(Files.readString(Path.of(System.getenv("XP_AZURE_PROOF_FILE"))));
        String signature = answer.path("signature").asText();
        String nonce = System.getenv("XP_AZURE_PROOF_NONCE");
        assertNotNull(nonce, "set XP_AZURE_PROOF_NONCE to the nonce the document was fetched with");

        byte[] content = (byte[]) new CMSSignedData(Base64.getDecoder().decode(signature.replaceAll("\\s", "")))
                .getSignedContent().getContent();
        String createdOn = new ObjectMapper().readTree(content).path("timeStamp").path("createdOn").asText();
        Instant at = OffsetDateTime.parse(createdOn, AzureAttestationVerifier.AZURE_TIME).toInstant().plusSeconds(60);

        AzureAttestationVerifier verifier = new AzureAttestationVerifier(new AzureIssuerCertificates(),
                AzureIssuerCertificates.jdkTrustAnchors(), Clock.fixed(at, ZoneOffset.UTC));
        AzureAttestationVerifier.Identity id = verifier.verify(signature, nonce);
        assertTrue(id.vmId().matches("^[0-9a-f-]{36}$"));
        assertTrue(id.subscriptionId().matches("^[0-9a-f-]{36}$"));
        assertThrows(AzureAttestationVerifier.Rejected.class, () -> verifier.verify(signature, "ffffffffffffffffffffffffffffffff"));
        System.out.println("Real Azure attested document verified (sku " + id.sku() + ")");
    }
}
