package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;

import java.util.Map;

/** The Azure VMs a connected subscription's Reader access can see. */
public interface AzureVmDirectory {

    /**
     * One VM, as Azure Resource Manager describes it. {@code vmId} is lower-cased; {@code location} is Azure's region
     * name, lower-cased ({@code centralindia}).
     */
    record AzureVm(String vmId, String name, String resourceGroup, String location, String size, String osType,
                   String resourceId, Map<String, String> tags) {}

    /** What is known about one VM right now. */
    sealed interface Lookup permits Found, Missing, NotYet {}

    /** Azure lists the VM. */
    record Found(AzureVm vm) implements Lookup {}

    /** A complete list, read well after the VM was first asked about, does not have it. */
    record Missing() implements Lookup {}

    /**
     * Not known yet: the list is still being read, could not be read (sign-in, permission, throttling, network), or is
     * too long to be sure. Never a "no": the caller says try again later.
     */
    record NotYet() implements Lookup {}

    /**
     * The VM with this vmId in the account's subscription. Never calls Azure on the caller's thread: enrolment holds a
     * request thread and a database connection while it asks.
     */
    Lookup lookup(CloudAccount account, String vmId);
}
