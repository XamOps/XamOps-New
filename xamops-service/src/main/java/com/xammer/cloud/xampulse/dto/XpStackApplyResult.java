package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * XamOps applying a region's saved target to its AWS stack itself, instead of the customer retyping parameters in
 * the AWS console.
 * <ul>
 *   <li>{@code PREPARING}: AWS is still preparing the change set named {@code changeSet}. Ask again with it (POST
 *       stack/apply?changeSet=) every few seconds: each call answers well inside a browser request timeout, where
 *       preparing alone can take a minute.</li>
 *   <li>{@code APPLYING}: AWS accepted the change; {@code changes} is what it is doing. Follow it with
 *       GET stack-status?region=.</li>
 *   <li>{@code ALREADY_APPLIED}: the stack already runs this target; nothing was changed.</li>
 *   <li>{@code APPROVE_IN_AWS}: XamOps may not, or should not, apply this one itself. {@code reason} says why and
 *       {@code stackLink} is the console path (for a home stack its parameters include the one-time grant that lets
 *       later target changes apply in one click).</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpStackApplyResult(String status, String region, String stackName, List<Change> changes, String reason,
                                 XpStackLink stackLink, String changeSet) {

    /** One resource AWS changes: {@code action} is Add, Modify or Remove; {@code what} is in plain words. */
    public record Change(String logicalId, String action, String what) {}

    public static final String PREPARING = "PREPARING";
    public static final String APPLYING = "APPLYING";
    public static final String ALREADY_APPLIED = "ALREADY_APPLIED";
    public static final String APPROVE_IN_AWS = "APPROVE_IN_AWS";
}
