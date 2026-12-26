package com.xammer.cloud.dto.autospotting.v2;

import java.util.List;

/** The guided console update (OQ-24): the update-stack page, the template to choose and the values to keep. */
public record AsUpdateGuideDto(String consoleUrl, String templateUrl, String currentVersion, String latestVersion,
                               List<String> parametersToKeep) {
}
