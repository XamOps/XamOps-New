package com.xammer.cloud.service.kytte;

import org.springframework.stereotype.Component;

/** Kytte has no public group endpoints yet: every call names the endpoint it is waiting for. */
@Component
public class PendingKytteGroupGateway implements KytteGroupGateway {

    public static final String CREATE_GROUP = "POST /v2/groups";
    public static final String ASSIGN_KEY = "POST /v2/agent-keys with group_id (or PUT /v2/groups/{id}/keys)";
    public static final String INVITE_MEMBER = "POST /v2/groups/{id}/members (or a user invite endpoint)";

    @Override
    public Capabilities capabilities() {
        return new Capabilities(false, false, false);
    }

    @Override
    public CreatedGroup createGroup(String name, String description) {
        throw new KytteEndpointMissingException(CREATE_GROUP, "Kytte has no API to create a group yet");
    }

    @Override
    public void assignKey(String groupId, String kytteKeyId) {
        throw new KytteEndpointMissingException(ASSIGN_KEY, "Kytte has no API to put an agent key in a group yet");
    }

    @Override
    public void inviteMember(String groupId, String email) {
        throw new KytteEndpointMissingException(INVITE_MEMBER, "Kytte has no API to add a user to a group yet");
    }
}
