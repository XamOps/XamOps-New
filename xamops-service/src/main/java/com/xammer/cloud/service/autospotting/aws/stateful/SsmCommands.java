package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import software.amazon.awssdk.services.ssm.model.CancelCommandRequest;
import software.amazon.awssdk.services.ssm.model.Command;
import software.amazon.awssdk.services.ssm.model.CommandInvocationStatus;
import software.amazon.awssdk.services.ssm.model.GetCommandInvocationRequest;
import software.amazon.awssdk.services.ssm.model.GetCommandInvocationResponse;
import software.amazon.awssdk.services.ssm.model.InvocationDoesNotExistException;
import software.amazon.awssdk.services.ssm.model.ListCommandsRequest;
import software.amazon.awssdk.services.ssm.model.SendCommandRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runs the shipped Systems Manager document and finds a command again after a crash (design.md 9.2, "SSM
 * probe"). {@code SendCommand} has no client token, so the step token travels as the document parameter
 * {@code Token}; the probe lists commands for the instance and the document and picks the one whose
 * {@code Token} (and {@code SlotId}) match. A command still pending when its budget ends is cancelled, and
 * the caller waits for a terminal status before it does anything else, so a stale {@code fence} cannot run
 * after an {@code unfence}.
 */
public final class SsmCommands {

    /** Sleeps between polls; a fake in tests. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration d);
    }

    /** How a command ended. {@code exitCode} is the document's exit code when AWS reported one. */
    public record Result(Kind kind, Integer exitCode, String commandId) {
        public enum Kind { SUCCESS, FAILED, TIMED_OUT_CANCELLED, NOT_FOUND, IN_PROGRESS }

        public boolean success() {
            return kind == Kind.SUCCESS;
        }
    }

    private final AwsStatefulClient aws;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Duration pollInterval;
    private final String documentName;

    public SsmCommands(AwsStatefulClient aws, Clock clock, Sleeper sleeper, Duration pollInterval, String documentName) {
        this.aws = aws;
        this.clock = clock;
        this.sleeper = sleeper;
        this.pollInterval = pollInterval;
        this.documentName = documentName;
    }

    /** The parameters of one invocation. */
    public record Invocation(String action, String token, String instanceId, String slotId, long generation,
                             String mountPath, List<String> volumeIds, List<String> devices, boolean formatIfBlank,
                             int scriptTimeoutSeconds) {
    }

    /**
     * Send (or adopt an already sent command with the same token), wait up to {@code budget}, and cancel when
     * the budget ends. {@code SendCommand} is called with {@code TimeoutSeconds = max(30, budget)} (the AWS
     * minimum is 30); the cancel at the budget makes a shorter budget real.
     */
    public Result run(Invocation in, Duration budget) {
        Instant deadline = clock.instant().plus(budget);
        Optional<Command> existing = find(in);
        String commandId;
        if (existing.isPresent()) {
            commandId = existing.get().commandId();
        } else {
            commandId = aws.sendCommand(SendCommandRequest.builder()
                    .documentName(documentName)
                    .instanceIds(in.instanceId())
                    .timeoutSeconds((int) Math.max(30, budget.toSeconds()))
                    .parameters(parameters(in))
                    .build()).command().commandId();
        }
        while (true) {
            Result r = status(commandId, in.instanceId());
            if (r.kind() != Result.Kind.IN_PROGRESS) {
                return r;
            }
            if (!clock.instant().isBefore(deadline)) {
                return cancelAndSettle(commandId, in.instanceId());
            }
            sleeper.sleep(pollInterval);
        }
    }

    /**
     * Read-only probe used on resume: the status of the command that carries this token, or NOT_FOUND. A
     * command found on the list but not finished is IN_PROGRESS.
     */
    public Result probe(Invocation in) {
        return find(in).map(c -> status(c.commandId(), in.instanceId()))
                .orElse(new Result(Result.Kind.NOT_FOUND, null, null));
    }

    private Optional<Command> find(Invocation in) {
        List<Command> cmds = aws.listCommands(ListCommandsRequest.builder()
                .instanceId(in.instanceId()).filters(f -> f.key("DocumentName").value(documentName)).build()).commands();
        return cmds.stream()
                .filter(c -> in.token().equals(first(c.parameters(), "Token")) && in.slotId().equals(first(c.parameters(), "SlotId")))
                .max(Comparator.comparing(Command::requestedDateTime, Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    private Result status(String commandId, String instanceId) {
        GetCommandInvocationResponse inv;
        try {
            inv = aws.getCommandInvocation(GetCommandInvocationRequest.builder()
                    .commandId(commandId).instanceId(instanceId).build());
        } catch (InvocationDoesNotExistException e) {
            // Right after SendCommand the invocation is not registered yet (AWS answers InvocationDoesNotExist for
            // a few seconds). It is still pending: the caller keeps polling until its budget ends.
            return new Result(Result.Kind.IN_PROGRESS, null, commandId);
        }
        CommandInvocationStatus st = inv.status();
        return switch (st == null ? CommandInvocationStatus.UNKNOWN_TO_SDK_VERSION : st) {
            case SUCCESS -> new Result(Result.Kind.SUCCESS, 0, commandId);
            case PENDING, IN_PROGRESS, CANCELLING, DELAYED -> new Result(Result.Kind.IN_PROGRESS, null, commandId);
            case CANCELLED, TIMED_OUT -> new Result(Result.Kind.TIMED_OUT_CANCELLED, exit(inv.responseCode()), commandId);
            default -> new Result(Result.Kind.FAILED, exit(inv.responseCode()), commandId);
        };
    }

    private Result cancelAndSettle(String commandId, String instanceId) {
        try {
            aws.cancelCommand(CancelCommandRequest.builder().commandId(commandId).instanceIds(instanceId).build());
        } catch (RuntimeException e) {
            // The wait below decides; a failed cancel must not hide the real status.
        }
        for (int i = 0; i < 30; i++) {
            Result r = status(commandId, instanceId);
            if (r.kind() != Result.Kind.IN_PROGRESS) {
                return r.success() ? r : new Result(Result.Kind.TIMED_OUT_CANCELLED, r.exitCode(), commandId);
            }
            sleeper.sleep(pollInterval);
        }
        return new Result(Result.Kind.TIMED_OUT_CANCELLED, null, commandId);
    }

    private static Integer exit(Integer code) {
        return code == null || code < 0 ? null : code;
    }

    private static String first(Map<String, List<String>> p, String key) {
        List<String> v = p == null ? null : p.get(key);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    static Map<String, List<String>> parameters(Invocation in) {
        return Map.of(
                "Action", List.of(in.action()),
                "Token", List.of(in.token()),
                "SlotOwner", List.of(in.instanceId()),
                "SlotId", List.of(in.slotId()),
                "Generation", List.of(Long.toString(in.generation())),
                "MountPath", List.of(in.mountPath()),
                "VolumeIds", List.of(String.join(",", in.volumeIds())),
                "Devices", List.of(String.join(",", in.devices())),
                "FormatIfBlank", List.of(Boolean.toString(in.formatIfBlank())),
                "ScriptTimeout", List.of(Integer.toString(in.scriptTimeoutSeconds())));
    }
}
