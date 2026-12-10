package com.xammer.cloud.xampulse.service.alert;

import java.util.List;
import java.util.Map;

/** Test access to the predefined alerts' JVM judgements from other packages (the ClickHouse round trip). */
public final class PredefinedHostSignalsAccess {

    private PredefinedHostSignalsAccess() {}

    public record Hit(String key, String instanceId, String text) {}

    public static List<Hit> jvmHeap(List<Map<String, Object>> floors, List<Map<String, Object>> maxRows, double pctLimit) {
        return PredefinedHostSignals.jvmHeap(floors, maxRows, pctLimit).stream().map(h -> new Hit(h.key(), h.instanceId(), h.text())).toList();
    }

    public static List<Hit> jvmGc(List<Map<String, Object>> rows, double pctLimit) {
        return PredefinedHostSignals.jvmGc(rows, pctLimit).stream().map(h -> new Hit(h.key(), h.instanceId(), h.text())).toList();
    }
}
