package com.xammer.cloud.service.autospotting.spi;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
/** The remembered instance-type choice in desired_config.options.instanceTypes. */
class PlanOptionsTest {
    private static final String STORED = "{\"options\":{\"instanceTypes\":[\"m5.large\",\"m6i.large\"]}}";
    @Test
    void theStoredTypesAreReadWhileTheGroupIsUnderManagement() {
        assertThat(new PlanOptions(null, STORED, true).storedInstanceTypes()).containsExactly("m5.large", "m6i.large");
    }
    @Test
    void theStoredTypesAreEmptyWhenTheGroupIsNotUnderManagement() {
        assertThat(new PlanOptions(null, STORED, false).storedInstanceTypes()).isEmpty();
    }
    @Test
    void noStoredConfigOrNoKeyOrBrokenJsonGivesNoTypes() {
        assertThat(new PlanOptions(null, null, true).storedInstanceTypes()).isEmpty();
        assertThat(new PlanOptions(null, "{\"options\":{}}", true).storedInstanceTypes()).isEmpty();
        assertThat(new PlanOptions(null, "{broken", true).storedInstanceTypes()).isEmpty();
    }
}
