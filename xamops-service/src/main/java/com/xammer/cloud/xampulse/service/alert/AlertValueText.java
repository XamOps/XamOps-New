package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.dto.XpCondition;
import com.xammer.cloud.xampulse.dto.XpMetricFilter;
import com.xammer.cloud.xampulse.service.aws.Ec2HostContext;

import java.util.List;
import java.util.Locale;

/**
 * An alert's observed value in words, in the unit a person reads, with the threshold beside it: "CPU 99% busy
 * (threshold 90%)", "No data for 7 min (threshold 5 min)". Display only: nothing here decides whether an alert fires.
 *
 * <p>Utilisations arrive as fractions (0..1). CPU is read as its idle series (busy = 1 - idle), so an idle value and an
 * idle threshold are both shown as busy, with the comparison turned round.
 */
public final class AlertValueText {

    private AlertValueText() {}

    /** The value of an observation of the condition, or null when there is no value to show. */
    public static String of(XpCondition c, Double value) {
        if (c == null || value == null || value.isNaN() || value.isInfinite()) {
            return null;
        }
        String type = c.type() == null ? "" : c.type();
        return switch (type) {
            case "HEARTBEAT_MISSING" -> "No data for " + minutes(value) + threshold(minutesOf(c.window()));
            case "FORECAST" -> label(c.metric(), c.filters(), "full") + " in " + num(value) + " " + (value == 1 ? "day" : "days")
                    + threshold(c.forecastDays() == null ? null : c.forecastDays() + " days");
            case "METRIC_ANOMALY" -> measured(c, value, true) + " (outside its normal range)";
            case "METRIC_THRESHOLD" -> measured(c, value, false) + thresholdOf(c);
            default -> "value " + num(value) + thresholdOf(c);
        };
    }

    /**
     * The sentence added to a host-down alert once EC2 has answered: " EC2 says: running, instance status check
     * failed since 10:41 UTC. ..." or " EC2 status could not be read: AWS throttled the request."
     */
    public static String ec2Sentence(Ec2HostContext c) {
        if (c == null) {
            return null;
        }
        if (Ec2HostContext.UNREADABLE.equals(c.outcome())) {
            return " EC2 status could not be read: " + c.error() + ".";
        }
        return " EC2 says: " + ec2Status(c);
    }

    /** What EC2 says about a silent host and what to try, in words (no "EC2 says:" prefix). Display only. */
    public static String ec2Status(Ec2HostContext c) {
        if (Ec2HostContext.UNREADABLE.equals(c.outcome())) {
            return "could not be read: " + c.error() + ".";
        }
        String since = c.impairedSince() == null ? "" : " since " + AppSignals.hhmm(c.impairedSince());
        String reason = c.stateReason() == null ? "" : " (" + c.stateReason() + ")";
        String out = switch (c.outcome()) {
            case Ec2HostContext.STOPPED -> c.state() + reason
                    + ". It was most likely stopped on purpose; start it again if it should be running.";
            case Ec2HostContext.GONE -> ("not found".equals(c.state()) ? "the instance no longer exists" : c.state() + reason)
                    + ". The host is gone; this incident is resolved automatically once the inventory confirms it.";
            case Ec2HostContext.SYSTEM_IMPAIRED -> "running, system status check failed" + since
                    + ". This is an AWS hardware or host problem. Stop and start the instance to move it to new hardware (a reboot does not).";
            case Ec2HostContext.INSTANCE_IMPAIRED -> "running, instance status check failed" + since
                    + ". The OS is not responding (hung or crashed) or its network config is broken. Try a reboot and check the system log.";
            case Ec2HostContext.CHECKS_OK -> "running, both status checks ok. The server is up but the agent cannot report:"
                    + " the agent may be stopped, a network, security group or NAT change may block it, or the host is overloaded."
                    + " Check the agent service and outbound network.";
            case Ec2HostContext.CHECKS_PENDING -> "running, status checks not conclusive yet (system "
                    + orUnknown(c.systemStatus()) + ", instance " + orUnknown(c.instanceStatus()) + ").";
            case Ec2HostContext.STARTING -> "pending (starting up).";
            default -> orUnknown(c.state()) + reason + ".";
        };
        if (!c.events().isEmpty()) {
            List<String> parts = new java.util.ArrayList<>();
            for (com.xammer.cloud.xampulse.dto.XpEc2Facts.ScheduledEvent e : c.events()) {
                parts.add(com.xammer.cloud.xampulse.service.aws.Ec2FactsService.humanEvent(e.code())
                        + (e.notBefore() == null ? "" : " from " + EVENT_TIME.format(e.notBefore()))
                        + (e.description() == null || e.description().isBlank() ? "" : " (" + e.description() + ")"));
            }
            out = out + " Scheduled: " + String.join("; ", parts) + ".";
        }
        return out;
    }

    private static final java.time.format.DateTimeFormatter EVENT_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(java.time.ZoneOffset.UTC);

    private static String orUnknown(String s) {
        return s == null || s.isBlank() ? "unknown" : s;
    }

    /** "CPU 99% busy", "Memory 93% used", "Disk 91% full", or the plain number for a metric without a unit. */
    private static String measured(XpCondition c, double value, boolean hostLevel) {
        if (!isUtilisation(c.metric())) {
            return "value " + num(value);
        }
        if (hostLevel) {
            // Anomalies are judged on the host-level value (BaselineSignal): CPU is already busy time.
            boolean cpu = "system.cpu.utilization".equals(c.metric());
            return label(c.metric(), cpu ? List.of(new XpMetricFilter("state", "=", "idle")) : c.filters(), null, pct(value));
        }
        return label(c.metric(), c.filters(), null, pct(readsIdle(c) ? 1 - value : value));
    }

    private static String thresholdOf(XpCondition c) {
        if (c.value() == null) {
            return "";
        }
        String op = c.op() == null ? ">" : c.op();
        if (!isUtilisation(c.metric())) {
            return " (threshold " + op + " " + num(c.value()) + ")";
        }
        double v = c.value();
        if (readsIdle(c)) {
            v = 1 - v;
            op = flip(op);
        }
        boolean below = op.startsWith("<");
        return " (threshold " + (below ? "below " : "") + pct(v) + ")";
    }

    private static String threshold(String t) {
        return t == null ? "" : " (threshold " + t + ")";
    }

    private static String label(String metric, List<XpMetricFilter> filters, String word) {
        return label(metric, filters, word, null);
    }

    /** Names the measured thing, with the value placed where it reads naturally ("CPU 99% busy", "CPU steal 15%"). */
    private static String label(String metric, List<XpMetricFilter> filters, String word, String value) {
        String state = state(filters);
        String m = metric == null ? "" : metric;
        String v = value == null ? "" : " " + value;
        if (m.equals("system.cpu.utilization")) {
            if (state == null) {
                return "CPU" + v + (word != null ? " " + word : "");
            }
            if (state.equals("idle")) {
                return "CPU" + v + (word != null ? " " + word : " busy");
            }
            return "CPU " + (state.equals("wait") ? "I/O wait" : state) + v;
        }
        if (m.equals("system.memory.utilization")) {
            return "Memory" + v + " " + (word != null ? word : state == null ? "used" : state);
        }
        if (m.equals("system.filesystem.utilization")) {
            return "Disk" + v + " " + (word != null ? word : "full");
        }
        if (m.equals("system.paging.utilization")) {
            return "Swap" + v + " " + (word != null ? word : "used");
        }
        return (m.isEmpty() ? "Value" : m) + v + (word != null ? " " + word : "");
    }

    private static boolean isUtilisation(String metric) {
        return metric != null && metric.endsWith(".utilization");
    }

    /** CPU read from its idle series: the value is idle time, the reader wants busy time. */
    private static boolean readsIdle(XpCondition c) {
        return "system.cpu.utilization".equals(c.metric()) && "idle".equals(state(c.filters()));
    }

    private static String state(List<XpMetricFilter> filters) {
        if (filters == null) {
            return null;
        }
        for (XpMetricFilter f : filters) {
            if (f != null && "state".equals(f.k()) && "=".equals(f.op())) {
                return f.v();
            }
        }
        return null;
    }

    private static String flip(String op) {
        return switch (op) {
            case "<" -> ">";
            case "<=" -> ">=";
            case ">" -> "<";
            case ">=" -> "<=";
            default -> op;
        };
    }

    /** A fraction as a percentage: whole numbers from 10%, one decimal below (0.4% stays visible). */
    static String pct(double fraction) {
        double p = Math.max(0, fraction * 100.0);
        return (p >= 10 ? String.valueOf(Math.round(p)) : num1(p)) + "%";
    }

    /** Seconds as whole minutes ("7 min"), or seconds under a minute. */
    private static String minutes(double seconds) {
        if (seconds < 60) {
            return Math.round(seconds) + " s";
        }
        return Math.round(seconds / 60.0) + " min";
    }

    private static String minutesOf(String window) {
        if (window == null || window.isBlank()) {
            return null;
        }
        try {
            return Math.round(DurationSpec.parse(window, "window").toSeconds() / 60.0) + " min";
        } catch (RuntimeException e) {
            return window;
        }
    }

    /** A plain number: whole from 100, else up to two decimals without trailing zeros. */
    private static String num(double v) {
        return Math.abs(v) >= 100 ? String.valueOf(Math.round(v)) : trim(String.format(Locale.ROOT, "%.2f", v));
    }

    private static String num1(double v) {
        return trim(String.format(Locale.ROOT, "%.1f", v));
    }

    private static String trim(String s) {
        return s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
    }
}
