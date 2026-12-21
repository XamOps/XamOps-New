package com.xammer.cloud.xampulse.dto;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
/**
 * Where a rule's notifications go. emailRecipients: the people and addresses the rule's email goes to instead of its
 * default, the account's primary user; it is kept encrypted in its own column, never in the rule's definition JSON.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpRouting(List<Long> channelIds, boolean createTicket, String runbookUrl, XpEmailRecipients emailRecipients) {
    public XpRouting(List<Long> channelIds, boolean createTicket, String runbookUrl) {
        this(channelIds, createTicket, runbookUrl, null);
    }
}
