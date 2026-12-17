package com.xammer.cloud.xampulse.service.agent;

import com.xammer.cloud.xampulse.service.stream.TicketStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Single-use enrolment nonces: 128 random bits, kept 60 seconds, bound to what the agent asked about, consumed
 * atomically (get-and-delete) so a captured identity proof cannot be replayed.
 *
 * <p>An EC2 agent's nonce is bound to its region. An Azure agent's is bound to {@link #AZURE}: its location is read
 * from Azure after the proof checks out, never taken from the agent. Azure signs the nonce inside the VM's attested
 * document. Its documentation describes a 10-digit string, but it signs the 32 hex characters used for EC2 too
 * (checked on a Central India VM on 2026-12-17), so Azure agents get the same 128 bits. {@link #issueAzureDigits} is the
 * documented 10-digit form, for an agent whose metadata service refuses the long one. It is still single-use and lives
 * 60 seconds, and the document is signed by Microsoft, so the nonce only has to stop a replay.
 */
@Service("xpEnrollmentNonceService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class EnrollmentNonceService {

    public static final Duration TTL = Duration.ofSeconds(60);
    /** What an Azure agent's nonce is bound to. Not a region name of either cloud, so the bindings never mix. */
    public static final String AZURE = "azure";
    private static final String PREFIX = "xp:enroll-nonce:";

    private final TicketStore store;
    private final SecureRandom random = new SecureRandom();

    public EnrollmentNonceService(TicketStore store) {
        this.store = store;
    }

    /** A nonce for an EC2 agent in this region. */
    public String issue(String region) {
        byte[] b = new byte[16];
        random.nextBytes(b);
        String nonce = HexFormat.of().formatHex(b);
        store.put(PREFIX + nonce, region, TTL);
        return nonce;
    }

    /** A nonce for an Azure agent: 32 hex characters, like {@link #issue}. */
    public String issueAzure() {
        return issue(AZURE);
    }

    /**
     * The documented 10-digit form of an Azure nonce (see the class comment). Ten digits can repeat within a minute, so
     * an outstanding nonce is never overwritten: a repeat is drawn again.
     */
    public String issueAzureDigits() {
        for (int attempt = 0; attempt < 8; attempt++) {
            String nonce = String.format("%010d", (random.nextLong() & Long.MAX_VALUE) % 10_000_000_000L);
            if (store.putIfAbsent(PREFIX + nonce, AZURE, TTL)) {
                return nonce;
            }
        }
        throw new IllegalStateException("no free 10-digit enrolment nonce");
    }

    /** True exactly once per issued nonce, and only for what it was issued for (the region, or {@link #AZURE}). */
    public boolean consume(String nonce, String binding) {
        if (nonce == null || binding == null) {
            return false;
        }
        boolean wellFormed = nonce.matches("^[0-9a-f]{32}$") || (AZURE.equals(binding) && nonce.matches("^[0-9]{10}$"));
        if (!wellFormed) {
            return false;
        }
        Optional<String> bound = store.getAndDelete(PREFIX + nonce);
        return bound.isPresent() && bound.get().equals(binding);
    }
}
