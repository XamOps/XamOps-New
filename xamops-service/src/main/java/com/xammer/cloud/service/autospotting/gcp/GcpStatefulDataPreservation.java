package com.xammer.cloud.service.autospotting.gcp;

import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.service.autospotting.spi.StatefulDataPreservation;
import org.springframework.stereotype.Component;

/**
 * GCP does not offer stateful data preservation in v1 (PD-05, PD-06: AWS only). The extension points for a later GCP
 * design are listed on {@link StatefulDataPreservation}.
 */
@Component
public class GcpStatefulDataPreservation implements StatefulDataPreservation {
    @Override
    public Provider provider() {
        return Provider.GCP;
    }

    @Override
    public boolean supported() {
        return false;
    }
}
