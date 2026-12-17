package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;

import java.util.Map;
import java.util.Optional;

/** The Azure VMs a connected subscription's Reader access can see. */
public interface AzureVmDirectory {

    /**
     * One VM, as Azure Resource Manager describes it. {@code vmId} is lower-cased; {@code location} is Azure's region
     * name, lower-cased ({@code centralindia}).
     */
    record AzureVm(String vmId, String name, String resourceGroup, String location, String size, String osType,
                   String resourceId, Map<String, String> tags) {}

    /** Azure could not be asked (sign-in, permission or network). Not a "no": the caller says try again later. */
    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    /**
     * The VM with this vmId in the account's subscription, or empty when Azure does not list it.
     *
     * @throws Unavailable when Azure could not be asked
     */
    Optional<AzureVm> find(CloudAccount account, String vmId);
}
