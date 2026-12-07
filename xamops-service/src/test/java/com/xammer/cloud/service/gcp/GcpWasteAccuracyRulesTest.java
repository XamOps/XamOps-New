package com.xammer.cloud.service.gcp;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GcpWasteAccuracyRulesTest {

    private static final String HTTPS_PROXY =
            "https://www.googleapis.com/compute/v1/projects/p/global/targetHttpsProxies/web";
    private static final String REGIONAL_HTTP_PROXY =
            "https://www.googleapis.com/compute/v1/projects/p/regions/us-central1/targetHttpProxies/web";
    private static final String TCP_PROXY =
            "https://www.googleapis.com/compute/v1/projects/p/global/targetTcpProxies/db";
    private static final String REGION = "https://www.googleapis.com/compute/v1/projects/p/regions/us-central1";

    @Test
    void eachApplicationLoadBalancerKindIsReadFromItsOwnMetric() {
        assertThat(GcpOptimizationService.applicationLbRequestMetric("EXTERNAL_MANAGED", "", HTTPS_PROXY))
                .isEqualTo("loadbalancing.googleapis.com/https/request_count");
        assertThat(GcpOptimizationService.applicationLbRequestMetric("EXTERNAL", null, HTTPS_PROXY))
                .isEqualTo("loadbalancing.googleapis.com/https/request_count");
        assertThat(GcpOptimizationService.applicationLbRequestMetric("EXTERNAL_MANAGED", REGION, REGIONAL_HTTP_PROXY))
                .isEqualTo("loadbalancing.googleapis.com/https/external/regional/request_count");
        assertThat(GcpOptimizationService.applicationLbRequestMetric("INTERNAL_MANAGED", REGION, REGIONAL_HTTP_PROXY))
                .isEqualTo("loadbalancing.googleapis.com/https/internal/request_count");
    }

    @Test
    void proxyNetworkLoadBalancersAreNotJudgedOnHttpRequests() {
        assertThat(GcpOptimizationService.applicationLbRequestMetric("EXTERNAL_MANAGED", "", TCP_PROXY)).isNull();
        assertThat(GcpOptimizationService.applicationLbRequestMetric("INTERNAL", REGION, null)).isNull();
    }

    @Test
    void zoneMapsToItsRegion() {
        assertThat(GcpOptimizationService.regionOfZone("us-central1-a")).isEqualTo("us-central1");
        assertThat(GcpOptimizationService.regionOfZone("asia-south1-c")).isEqualTo("asia-south1");
    }

    @Test
    void selfLinksCompareByPath() {
        assertThat(GcpOptimizationService.normaliseSelfLink(
                "https://www.googleapis.com/compute/v1/projects/p/zones/us-central1-a/disks/d1"))
                .isEqualTo(GcpOptimizationService.normaliseSelfLink(
                        "https://compute.googleapis.com/compute/v1/projects/p/zones/us-central1-a/disks/d1"));
    }
}
