package com.xammer.cloud.controller;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The URL the Kytte proxy calls is always the configured Kytte host plus a plain API path: nothing a
 * caller sends can change the host, the scheme or the port, so the API key only ever goes to Kytte.
 */
class KytteControllerUrlTest {

    private static final URI BASE = KytteController.parseBase("https://api-xammer.kytte.ai");

    @Test
    void buildsTheKytteUrlForAPlainApiPath() {
        assertThat(KytteController.kytteUrl(BASE, "/v2/issues/rule_runtime_failure"))
                .isEqualTo(URI.create("https://api-xammer.kytte.ai/v2/issues/rule_runtime_failure"));
        assertThat(KytteController.kytteUrl(BASE, "/v1/traces?page=1&page_size=50"))
                .isEqualTo(URI.create("https://api-xammer.kytte.ai/v1/traces?page=1&page_size=50"));
        URI dated = KytteController.kytteUrl(BASE, "/v1/analytics/time-series?start_date=2026-12-22T07:48:59.257Z&group_by=a|b");
        assertThat(dated.getHost()).isEqualTo("api-xammer.kytte.ai");
        assertThat(dated.getRawQuery()).isEqualTo("start_date=2026-12-22T07:48:59.257Z&group_by=a%7Cb");
    }

    @Test
    void refusesAnythingThatCouldReachAnotherHost() {
        for (String target : new String[]{
                "//evil.example/v1/traces", "@evil.example/v1/traces", "http://evil.example/v1/traces",
                ".evil.example/v1/traces", ":8080/v1/traces", "/v1/../../x", "/v1//evil.example",
                "/v1/traces#frag", "/v1/traces?x=%2F%2Fevil", "/v1/traces\\evil", "/admin", "/v3/traces", "", null}) {
            assertThat(KytteController.kytteUrl(BASE, target)).as(String.valueOf(target)).isNull();
        }
    }

    @Test
    void keepsAPathPrefixAndPortFromTheConfiguredBase() {
        URI base = KytteController.parseBase("https://kytte.internal:8443/api");
        assertThat(KytteController.kytteUrl(base, "/v2/judges")).isEqualTo(URI.create("https://kytte.internal:8443/api/v2/judges"));
    }

    @Test
    void acceptsOnlyAnAbsoluteHttpBaseUrl() {
        assertThat(KytteController.parseBase("https://api-xammer.kytte.ai")).isNotNull();
        assertThat(KytteController.parseBase("http://localhost:4000")).isNotNull();
        for (String bad : new String[]{"api-xammer.kytte.ai", "ftp://x.example", "https://user:pw@x.example",
                "https://x.example?a=1", "https://x.example#f", "not a url", ""}) {
            assertThat(KytteController.parseBase(bad)).as(bad).isNull();
        }
        assertThat(KytteController.kytteUrl(null, "/v1/traces")).isNull();
    }
}
