package com.xammer.cloud.controller;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class KytteUpstreamTest {

    @Test
    void listsTheConsoleReads() {
        assertThat(KytteUpstream.allowed("/v2/workflows/agents")).isTrue();
        assertThat(KytteUpstream.allowed("/v1/workflows/definitions/c20557dd-a232-48ce-80d8-6c230baf7521/inventory")).isTrue();
        assertThat(KytteUpstream.allowed("/v2/issues/rule_taskless_compression")).isTrue();
        assertThat(KytteUpstream.allowed("/v2/remediation-flows/summary")).isTrue();
        assertThat(KytteUpstream.allowed("/v1/request-types")).isTrue();
        assertThat(KytteUpstream.allowed("/v1/analytics/cost/tokens")).isTrue();
        assertThat(KytteUpstream.allowed("/v1/analytics/verdicts/timeseries")).isTrue();
        assertThat(KytteUpstream.allowed("/v2/autonomous-actions/runs")).isTrue();
    }

    @Test
    void refusesKytteAdminDataAndAnythingElse() {
        assertThat(KytteUpstream.allowed("/v1/auth/me")).isFalse();
        assertThat(KytteUpstream.allowed("/v1/settings/users")).isFalse();
        assertThat(KytteUpstream.allowed("/v2/agent-keys")).isFalse();
        assertThat(KytteUpstream.allowed("/v2/agent-keys/0b6f0c1e-0000-4000-8000-000000000000")).isFalse();
        assertThat(KytteUpstream.allowed("/v1/events")).isFalse();
        assertThat(KytteUpstream.allowed("/v1/alerting/config")).isFalse();
        assertThat(KytteUpstream.allowed("/v2/issues/../agent-keys")).isFalse();
        assertThat(KytteUpstream.allowed("/v1/workflows/definitions/x/generate-name")).isFalse();
        assertThat(KytteUpstream.allowed(null)).isFalse();
    }

    @Test
    void passesOnlyListedPlainParameters() {
        Map<String, String[]> params = new LinkedHashMap<>();
        params.put("hours", new String[]{"720"});
        params.put("accountIds", new String[]{"605134457560"});
        params.put("start_date", new String[]{"2026-12-22T07:48:59.257Z"});
        assertThat(KytteUpstream.query(params)).isEqualTo("?hours=720&start_date=2026-12-22T07:48:59.257Z");
        assertThat(KytteUpstream.query(Map.of())).isEmpty();
        assertThat(KytteUpstream.query(Map.of("limit", new String[]{"1&x=2"}))).isNull();
    }
}
