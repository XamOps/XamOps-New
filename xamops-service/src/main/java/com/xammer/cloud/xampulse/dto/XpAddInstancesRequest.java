package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Instances to add to the monitoring scope. {@code byInstanceId} names the selected instances in a tag-targeted region
 * that are added by instance id next to the tag rule instead of by adding the tag; it is ignored for other regions,
 * which add by id (explicit targets) or need nothing (all managed).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpAddInstancesRequest(List<String> instanceIds, List<String> byInstanceId) {

    public XpAddInstancesRequest(List<String> instanceIds) {
        this(instanceIds, null);
    }
}
