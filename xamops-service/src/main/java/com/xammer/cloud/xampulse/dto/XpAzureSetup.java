package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * Setup for an Azure connection: the subscription's VMs as XamOps last listed them, which of them the plan covers, and
 * the commands that install the agent.
 *
 * @param listedAt     when the VM list was read; null while there is none yet
 * @param listComplete false when the subscription has more VMs than XamOps lists
 * @param problem      why the last read of the VM list failed; null when it worked
 * @param agentRelease the agent release Azure VMs install; null when this XamOps server names none yet (nothing is
 *                     installed until it does)
 * @param commands     null until the plan names at least one VM
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpAzureSetup(XpAccountState state, String subscriptionId, Instant listedAt, boolean listComplete,
                           Problem problem, String agentRelease, List<Vm> vms, Commands commands) {

    /** {@code code}: SIGN_IN, ACCESS, THROTTLED or UNAVAILABLE. */
    public record Problem(String code, String message) {}

    /**
     * One VM. {@code powerState} is Azure's ({@code running}, {@code deallocated}, ...) or null; {@code planned} is
     * whether the plan covers it; {@code portalUrl} opens it in the Azure portal.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Vm(String hostId, String vmId, String name, String resourceGroup, String location, String size,
                     String osType, String powerState, boolean planned, String collectionLevel, XpAgentInfo agent,
                     String portalUrl) {}

    /**
     * {@code cloudShell} installs on the plan's VMs from Azure Cloud Shell (Bash); null when none of them can be named in
     * it. {@code notInCommand} names the planned VMs it leaves out: ones Azure's list does not show (yet), and ones whose
     * names the command cannot quote; they take {@code onVm}, which installs on the VM it is run on. {@code uninstall}
     * removes the agent and its re-check from the VM it is run on.
     */
    public record Commands(String scriptUrl, String cloudShell, String onVm, String uninstall, List<String> notInCommand) {}
}
