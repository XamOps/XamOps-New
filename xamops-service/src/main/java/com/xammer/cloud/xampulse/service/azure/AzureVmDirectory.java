package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The Azure VMs a connected subscription's Reader access can see. */
public interface AzureVmDirectory {

    /**
     * One VM, as Azure Resource Manager describes it. {@code vmId} is lower-cased; {@code location} is Azure's region
     * name, lower-cased ({@code centralindia}). {@code powerState} is Azure's, lower-cased ({@code running},
     * {@code stopped}, {@code deallocated}, {@code starting}, ...), or null when Azure did not say.
     */
    record AzureVm(String vmId, String name, String resourceGroup, String location, String size, String osType,
                   String resourceId, Map<String, String> tags, String powerState) {}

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
     * Why the last read of the subscription failed, in words for Setup. {@code code} is one of {@code SIGN_IN} (the
     * service principal could not sign in: wrong or expired secret), {@code ACCESS} (Azure refused the list: no Reader
     * role), {@code THROTTLED} or {@code UNAVAILABLE}.
     */
    record ReadProblem(String code, String message, Instant at) {}

    /**
     * The subscription's VMs as last read. {@code readAt} is null while there is no list yet (the first read is running,
     * or every read failed); {@code complete} is false when the list was cut off. {@code problem} is set when the most
     * recent read failed, even if an older list is still shown.
     */
    record VmList(List<AzureVm> vms, Instant readAt, boolean complete, ReadProblem problem) {}

    /**
     * The VM with this vmId in the account's subscription. Never calls Azure on the caller's thread: enrolment holds a
     * request thread and a database connection while it asks.
     */
    Lookup lookup(CloudAccount account, String vmId);

    /** Every VM of the account's subscription, as last read; starts a new read when the list is old. Never blocks. */
    VmList list(CloudAccount account);
}
