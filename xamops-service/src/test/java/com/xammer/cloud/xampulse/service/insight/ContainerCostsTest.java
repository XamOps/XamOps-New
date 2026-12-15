package com.xammer.cloud.xampulse.service.insight;

import com.xammer.cloud.xampulse.dto.XpContainerCosts;
import com.xammer.cloud.xampulse.dto.XpEc2Facts;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The instance's price split over its containers by their average CPU and memory. */
class ContainerCostsTest {

    private static final double GIB = 1024.0 * 1024 * 1024;
    private static final Set<Long> FOUR_STEPS = new TreeSet<>(List.of(0L, 300L, 600L, 900L));

    private static XpEc2Facts facts(Integer vcpus, Long memoryMiB) {
        return new XpEc2Facts("i-1", "us-east-1", "web-1", "running", "m5.xlarge", vcpus, memoryMiB, "x86_64", "Linux/UNIX", false, null,
                null, null, null, "us-east-1a", null, null, null, null, null, null, null, null, "on-demand", null, null, null, List.of(),
                true, true, false, Map.of(), List.of(), null, List.of(), List.of(), null);
    }

    private static Map<Long, Double> each(double v, long... steps) {
        Map<Long, Double> m = new HashMap<>();
        for (long t : steps) {
            m.put(t, v);
        }
        return m;
    }

    private static final CostPerformanceService.Price LIST = new CostPerformanceService.Price(0.192, "ON_DEMAND_LIST",
            List.of("AWS on-demand list price; Savings Plans, Reserved Instances, EBS and data transfer are not included."));

    @Test
    void eachContainerPaysItsAverageShareOfCpuAndMemoryAndTheRowsAddUpToThePrice() {
        Map<String, Map<Long, Double>> cores = Map.of("shop", each(1.0, 0, 300, 600, 900), "billing", each(2.0, 600, 900));
        Map<String, Map<Long, Double>> memory = Map.of("shop", each(4 * GIB, 0, 300, 600, 900));

        XpContainerCosts c = CostPerformanceService.split("i-1", facts(4, 16384L), LIST, FOUR_STEPS, cores, memory, 4);

        // 4 vCPUs x 0.031611 against 16 GiB x 0.004237: CPU pays 65.1% of the price.
        assertEquals(0.651, c.cpuWeight(), 1e-9);
        assertEquals(140.16, c.monthlyUsd(), 1e-9);
        assertEquals(List.of("shop", "billing"), c.containers().stream().map(XpContainerCosts.Row::name).toList(), "biggest share first");
        XpContainerCosts.Row shop = c.containers().get(0);
        assertEquals(1.0, shop.cores());
        assertEquals(25.0, shop.cpuPct());
        assertEquals(25.0, shop.memPct());
        assertEquals(25.0, shop.sharePct());
        assertEquals(35.04, shop.monthlyUsd(), 1e-9);
        XpContainerCosts.Row billing = c.containers().get(1);
        assertEquals(1.0, billing.cores(), "two cores for half the range: one on average");
        assertEquals(0.0, billing.memPct());
        assertEquals(16.3, billing.sharePct());
        assertEquals(22.81, billing.monthlyUsd(), 1e-9);
        assertEquals(58.7, c.rest().sharePct(), 1e-9, "host programs and unused capacity: the rest of the price");
        assertEquals(50.0, c.rest().cpuPct());
        assertNull(c.others());
        assertEquals(1.0, c.coverage());
        assertTrue(c.notes().get(0).contains("65% for CPU and 35% for memory"), c.notes().get(0));
    }

    @Test
    void withoutAPriceTheSharesAreStillShownAndNoDollarFigureIsMadeUp() {
        CostPerformanceService.Price none = new CostPerformanceService.Price(null, null, List.of("No price shown: pricing is not available in this deployment."));
        XpContainerCosts c = CostPerformanceService.split("i-1", facts(4, 16384L), none, FOUR_STEPS,
                Map.of("shop", each(1.0, 0, 300, 600, 900)), Map.of(), 4);
        assertNull(c.hourlyUsd());
        assertNull(c.monthlyUsd());
        assertEquals(16.3, c.containers().get(0).sharePct());
        assertNull(c.containers().get(0).monthlyUsd());
        assertTrue(c.notes().contains("No price shown: pricing is not available in this deployment."));
    }

    @Test
    void manyContainersFoldIntoOneRowAndAShortReportSaysOverWhatTime() {
        Map<String, Map<Long, Double>> cores = new HashMap<>();
        for (int i = 0; i < 15; i++) {
            cores.put(String.format("c%02d", i), each(0.1 * (15 - i), 0, 300));
        }
        XpContainerCosts c = CostPerformanceService.split("i-1", facts(8, 32768L), LIST, new TreeSet<>(List.of(0L, 300L)), cores, Map.of(), 10);

        assertEquals(CostPerformanceService.SHOWN_CONTAINERS, c.containers().size());
        assertEquals(3, c.othersCount());
        assertNotNull(c.others());
        assertEquals("3 more containers", c.others().name());
        assertEquals(0.6, c.others().cores(), 1e-9, "0.3 + 0.2 + 0.1");
        assertEquals(0.2, c.coverage());
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("reported for 20% of the range")), c.notes().toString());
    }

    @Test
    void unknownSizeOrNoDataIsSaidNotGuessed() {
        XpContainerCosts unknown = CostPerformanceService.split("i-1", facts(null, null), LIST, FOUR_STEPS,
                Map.of("shop", each(1.0, 0)), Map.of(), 4);
        assertNull(unknown.cpuWeight());
        assertNull(unknown.containers().get(0).sharePct());
        assertTrue(unknown.notes().stream().anyMatch(n -> n.contains("cannot be split")));

        XpContainerCosts silent = CostPerformanceService.split("i-1", facts(4, 16384L), LIST, Set.of(), Map.of(), Map.of(), 4);
        assertTrue(silent.containers().isEmpty());
        assertNull(silent.rest());
        assertNull(silent.coverage());
        assertTrue(silent.notes().get(0).contains("reported no CPU"));
    }
}
