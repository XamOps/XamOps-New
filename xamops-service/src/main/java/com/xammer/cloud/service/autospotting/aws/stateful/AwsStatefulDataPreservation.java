package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.service.autospotting.spi.StatefulDataPreservation;
import org.springframework.stereotype.Component;

/** AWS: slot volumes moved by lifecycle hooks and a Systems Manager document. Supported while the flag is on. */
@Component
public class AwsStatefulDataPreservation implements StatefulDataPreservation {

    private final StatefulProperties props;

    public AwsStatefulDataPreservation(StatefulProperties props) {
        this.props = props;
    }

    @Override
    public Provider provider() {
        return Provider.AWS;
    }

    @Override
    public boolean supported() {
        return props.enabled();
    }
}
