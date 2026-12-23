package com.xammer.cloud.service.autospotting.spi;

import com.xammer.cloud.domain.autospotting.Provider;

/**
 * The provider seam of stateful data preservation (stateful design 11, carryover finding 11). The core never calls a
 * cloud: it asks a provider whether the capability exists. AWS implements it; GCP does not in v1, and its extension
 * points are named here so that a later GCP design plugs in without changing the core.
 *
 * <h2>GCP extension points (not built in v1)</h2>
 * <ul>
 *   <li><b>Eligibility reads</b>: {@code GcpEligibilityEvaluator} and {@code GcpMigFacts}. They would read persistent
 *       disks attached to the managed instance group's instances ({@code compute.disks.list}, disk labels as the slot
 *       tags) and the group's stateful policy ({@code statefulPolicy.preservedState.disks}).</li>
 *   <li><b>Program steps</b>: {@code GcpMigSpotProvider} builds the {@code StepProgram}; the stateful steps (tag, register
 *       slots, remove) would join its ENABLE and REVERT programs the way {@code AwsStepLibrary} and
 *       {@code AwsRestoreProgram} do. Alternatively a managed instance group's own stateful policy keeps a disk across
 *       a recreate, which would replace the handoff for disks.</li>
 *   <li><b>Handoff transport</b>: {@code compute.instances.attachDisk} and {@code detachDisk}, with the fence through
 *       OS Config or a startup/shutdown script instead of Systems Manager Run Command.</li>
 *   <li><b>Event entry</b>: the preemption notice (30 seconds, not 120) from {@code GcpEventRecorder}; a MIG has no
 *       lifecycle hook, so there is no held launch, only a replace-after-detach order.</li>
 *   <li><b>Least privilege</b>: custom role plus IAM conditions on disk labels, the counterpart of the AWS session
 *       policies.</li>
 * </ul>
 * The core's handoff tables and decision tables are provider-neutral; only the clients, the document and the events are
 * AWS-specific.
 */
public interface StatefulDataPreservation {

    /** The cloud this implementation serves. */
    Provider provider();

    /** True when the capability is built for this provider. When false the UI and the plan show nothing about it. */
    boolean supported();
}
