package com.xammer.cloud.service.kytte;

/**
 * The Kytte group steps of customer onboarding. In Kytte a customer is a group: members of the group see only
 * the runs that the group's agent keys send. Kytte's public API (v0.4.44) has no group endpoints, and its key
 * create takes only a name, so every step here is waiting on Kytte. {@link PendingKytteGroupGateway} is the
 * implementation until then; swap it for a real one when Kytte ships the endpoints listed there.
 */
public interface KytteGroupGateway {

    /** What Kytte supports today. The admin screen turns each false into "waiting on Kytte". */
    record Capabilities(boolean createGroup, boolean assignKeyToGroup, boolean inviteMember) {
    }

    record CreatedGroup(String id, String name) {
    }

    Capabilities capabilities();

    /** Creates a group whose members see only its agent keys' data. */
    CreatedGroup createGroup(String name, String description);

    /** Puts an agent key in a group, so its runs show only to that group. */
    void assignKey(String groupId, String kytteKeyId);

    /** Adds a customer user to a group, as a viewer, so they can sign in to see their data. */
    void inviteMember(String groupId, String email);
}
