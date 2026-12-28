package com.xammer.cloud.xamai.spi;

import java.util.List;

/**
 * One finished XamAI answer or agent task, handed to a {@link TraceSink} so it can be tracked outside XamOps.
 *
 * <p>{@code question}, {@code answer} and a step's {@code result} are the user's and the account's own text and data.
 * A sink decides whether to forward them.
 *
 * @param kind      what ran: "chat" (a user question), "sre" (an incident investigation) or "task"
 * @param reference what the task was about, e.g. "incident 16557"; null for chat
 * @param failed    the model or a provider failed and no answer was produced
 */
public record AnswerRecord(String kind, String reference, Long clientId, String accountId, String question,
                           String answer, boolean blocked, boolean stoppedEarly, boolean failed, String protection,
                           String runtime, int modelCalls, int inputTokens, int outputTokens, long latencyMs,
                           List<String> responseIds, List<Step> steps) {

    public AnswerRecord {
        responseIds = responseIds == null ? List.of() : List.copyOf(responseIds);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    /** One tool call: its name, the raw JSON arguments, a clipped preview of the result, and the safety screen's call. */
    public record Step(String tool, String arguments, String result, boolean withheld) {}
}
