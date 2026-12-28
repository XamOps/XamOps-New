package com.xammer.cloud.xampulse.dto;

/** Restores a region's deployed target over a pending Manage replacement; the revision guards against a newer change. */
public record XpTargetRestoreRequest(String expectedTargetRevision) {}
