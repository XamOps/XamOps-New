package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Who one alert emails: people of the account's team (app_user ids, resolved to their current address when the alert
 * fires) and other addresses typed in. Stored encrypted, like a channel's addresses. Absent on an alert: the account's
 * alert email (its first email channel) is used, as before.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpEmailRecipients(List<Long> userIds, List<String> emails) {}
