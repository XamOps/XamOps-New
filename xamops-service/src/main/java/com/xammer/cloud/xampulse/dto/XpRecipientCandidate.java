package com.xammer.cloud.xampulse.dto;

/**
 * A person who can be picked to receive an account's alert email: a user of the account's client who can see the
 * account and has an address. you: the signed-in user. primary: the client's primary user (not a sub-user), who gets
 * an alert's email while nobody is chosen for it.
 */
public record XpRecipientCandidate(Long userId, String name, String email, boolean you, boolean primary) {}
