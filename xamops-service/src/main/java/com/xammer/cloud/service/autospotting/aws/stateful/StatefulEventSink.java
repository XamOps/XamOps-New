package com.xammer.cloud.service.autospotting.aws.stateful;

/** Where {@code AwsEventProcessor} hands the events the stateful mechanism handles. */
public interface StatefulEventSink {
    /** The hook names of the two lifecycle hooks XamOps installs (design.md 4.2). */
    String LAUNCH_HOOK_NAME = "xamops-as-sf-launch";
    String TERMINATE_HOOK_NAME = "xamops-as-sf-term";

    /**
     * Handle an event of an opted-in group. Never throws into the event path: an unknown or non-opted-in group is
     * ignored. Returns true when the event was taken (a handoff was created or an engaged rule applied).
     */
    boolean handle(StatefulEvent event);
}
