package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.xampulse.exception.XamPulseException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The hosts an APM read is narrowed to: from the one-host parameter older links send and the list the page sends. */
class XamPulseApmControllerHostsTest {

    @Test
    void noHostMeansEveryHost() {
        assertEquals(List.of(), XamPulseApmController.hosts(null, null));
        assertEquals(List.of(), XamPulseApmController.hosts(" ", Arrays.asList("", null)));
    }

    @Test
    void theOldOneHostLinkAndTheListAreReadTogetherInOrderOnce() {
        assertEquals(List.of("i-0abc", "i-0def"), XamPulseApmController.hosts("i-0abc", List.of("i-0def", "i-0abc")));
        assertEquals(List.of("i-0abc"), XamPulseApmController.hosts("i-0abc", null));
        assertEquals(List.of("vm-1.westeurope"), XamPulseApmController.hosts(null, List.of(" vm-1.westeurope ")));
    }

    @Test
    void aHostIdThatIsNotOneIsRefused() {
        assertThrows(XamPulseException.class, () -> XamPulseApmController.hosts(null, List.of("i-1' OR 1=1")));
        assertThrows(XamPulseException.class, () -> XamPulseApmController.hosts("i-1\n", null));
        assertThrows(XamPulseException.class, () -> XamPulseApmController.hosts(null, List.of("x".repeat(65))));
    }

    @Test
    void atMostAHundredHosts() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < XamPulseApmController.MAX_HOSTS; i++) {
            many.add("i-" + i);
        }
        assertEquals(XamPulseApmController.MAX_HOSTS, XamPulseApmController.hosts(null, many).size());
        many.add("i-one-more");
        assertThrows(XamPulseException.class, () -> XamPulseApmController.hosts(null, many));
    }
}
