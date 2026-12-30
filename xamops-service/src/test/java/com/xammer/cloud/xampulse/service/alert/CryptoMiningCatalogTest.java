package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
/** The crypto-mining definition sits in its own list; the curated names, ports and domains match what they should. */
class CryptoMiningCatalogTest {
    private final PredefinedAlertCatalog catalog = new PredefinedAlertCatalog(new HealthScoreService());
    @Test
    void theDefinitionIsCriticalImmediateDefaultOnAndInTheSecurityListOnly() {
        PredefinedAlertCatalog.Definition d = catalog.definition(PredefinedAlertCatalog.CRYPTO_MINING);
        assertEquals("crypto_mining", d.key());
        assertEquals("Possible crypto mining", d.title());
        assertEquals("CRITICAL", d.severity());
        assertNull(d.condition());
        assertTrue(d.immediate());
        assertTrue(PredefinedAlertCatalog.defaultEnabled("crypto_mining"));
        assertTrue(catalog.threshold("crypto_mining").isEmpty(), "no editable threshold");
        assertEquals(List.of(d), catalog.securityDefinitions());
        assertEquals(32, catalog.everyDefinition().size());
        assertEquals(d, catalog.everyDefinition().get(31));
        assertTrue(catalog.description(d, null).startsWith("A process on the miner list using 80% of a CPU core or more for 13 of 15 minutes"));
        assertTrue(catalog.description(d, null).endsWith("for 10 of 15 minutes; opens an incident at once."));
    }
    @Test
    void theExistingListsAreUnchanged() {
        assertEquals(25, catalog.definitions().size());
        assertEquals(11, catalog.metricDefinitions().size());
        assertEquals(31, catalog.allDefinitions().size());
        assertEquals(6, catalog.applicationDefinitions().size());
        assertTrue(catalog.allDefinitions().stream().noneMatch(x -> x.key().equals("crypto_mining")));
        assertEquals(java.util.Set.of("apm_error_spike", "apm_latency_spike", "apm_traffic_stopped", "log_error_burst",
                "swap_usage", "swap_in", "container_memory_limit", "container_cpu_limit", "cloudwatch_alarm"), PredefinedAlertCatalog.DEFAULT_OFF);
    }
    @Test
    void minerNamesMatchTheListAndItsVersionedForms() {
        for (String yes : List.of("xmrig", "xmrig-6.21.0", "XMRig", "xmr-stak-rx", "cpuminer-opt", "kinsing2", "kdevtmpfsi", "t-rex",
                "xmrig (deleted)", "minerd_x", "sysrv.x", "srbminer")) {
            assertTrue(CryptoMiningCatalog.minerName(yes), yes);
        }
        for (String no : List.of("xmrigger", "minerdb", "t-rexx", "trex-server", "kinsingly", "miner", "", "java", "gradle")) {
            assertFalse(CryptoMiningCatalog.minerName(no), no);
        }
        assertFalse(CryptoMiningCatalog.minerName(null));
        assertEquals("^(?:xmrig|xmr-stak|minerd|cpuminer|ccminer|t-rex|nbminer|lolminer|phoenixminer|ethminer|teamredminer|srbminer|"
                + "nanominer|bzminer|kdevtmpfsi|kinsing|kthreaddi|sysrv)(?:[-_.0-9].*| \\(deleted\\))?$", CryptoMiningCatalog.MINER_REGEX);
    }
    @Test
    void poolPortsAndDomains() {
        for (int p : List.of(3333, 4444, 5555, 7777, 14433, 14444, 45700)) {
            assertTrue(CryptoMiningCatalog.poolPort(p), String.valueOf(p));
        }
        for (int p : List.of(80, 443, 8888, 9999, 22, 3334)) {
            assertFalse(CryptoMiningCatalog.poolPort(p), String.valueOf(p));
        }
        for (String yes : List.of("nanopool.org", "xmr-eu1.nanopool.org", "pool.supportxmr.com", "POOL.SUPPORTXMR.COM.", "gulf.moneroocean.stream",
                "rx.unmineable.com", "auto.c3pool.com")) {
            assertTrue(CryptoMiningCatalog.poolDomain(yes), yes);
        }
        for (String no : List.of("notnanopool.org", "nanopool.org.evil.com", "supportxmr.co", "example.com", "", ".")) {
            assertFalse(CryptoMiningCatalog.poolDomain(no), no);
        }
        assertEquals(12, CryptoMiningCatalog.POOL_DOMAIN_SUFFIXES.size());
    }
    @Test
    void agentProcessesAndNextSteps() {
        assertTrue(CryptoMiningCatalog.agentName("otelcol-contrib"));
        assertTrue(CryptoMiningCatalog.agentName("xampulse-agent"));
        assertFalse(CryptoMiningCatalog.agentName("xmrig"));
        assertTrue(CryptoMiningCatalog.NEXT_STEPS.startsWith(" Suggested next steps (XamPulse runs nothing): isolate the server"));
        assertTrue(CryptoMiningCatalog.NEXT_STEPS.endsWith("(SSH logins, exposed ports, recent deploys or images)."));
    }
}
