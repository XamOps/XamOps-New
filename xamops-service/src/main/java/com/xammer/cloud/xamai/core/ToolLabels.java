package com.xammer.cloud.xamai.core;

import java.util.Map;

/**
 * Plain-words description of one tool call, for the answer's "How I got this" list and the live progress line, plus
 * the XamOps page that shows the same data. Built from the tool name and its arguments only, never from its result,
 * so nothing a tool returned can change the label.
 */
public final class ToolLabels {

    /** {@code link} is an in-app path or null. */
    public record Label(String text, String link) {}

    private ToolLabels() {}

    /**
     * @param accountNames provider account id to account name, for the accounts the user may open; may be empty
     */
    public static Label describe(String tool, Map<String, Object> args, Map<String, String> accountNames) {
        String accountId = str(args.get("accountId"));
        String name = accountId == null ? null : accountNames.getOrDefault(accountId, accountId);
        boolean azure = accountId != null && accountId.contains("-");
        String on = name == null ? "" : " for " + name;
        String month = str(args.get("month"));
        String period = month == null ? "" : ", " + month;
        return switch (tool == null ? "" : tool) {
            case "list_cloud_accounts" -> new Label("Listed your cloud accounts", null);
            case "get_last_month_spend" -> new Label("Read last month's spend" + on, azure ? "/azure-cost" : "/cost");
            case "get_spend_summary" -> new Label("Read month-to-date spend and forecast" + on, azure ? "/azure-cost" : "/cost");
            case "get_last_month_spend_all_accounts" -> new Label("Read last month's spend for all your accounts", "/cost");
            case "get_cost_anomalies" -> new Label("Checked cost anomalies" + on, "/finops");
            case "get_wasted_resources" -> new Label("Read the Waste tab" + on, azure ? "/azure-waste" : "/waste");
            case "search_playbooks" -> new Label("Searched the XamOps playbooks for \"" + clip(str(args.get("query"))) + "\"", null);
            case "list_hosts" -> new Label("Listed XamPulse hosts" + on, "/xampulse");
            case "search_logs" -> new Label("Searched logs" + on + ": " + clip(str(args.get("query")))
                    + minutes(args.get("minutes")), "/xampulse/logs");
            case "get_log_patterns" -> new Label("Grouped log patterns" + on + minutes(args.get("minutes")), "/xampulse/logs");
            case "get_cost_breakdown" -> new Label("Read the Cost tab by "
                    + ("REGION".equalsIgnoreCase(str(args.get("groupBy"))) ? "region" : "service") + on + period,
                    azure ? "/azure-cost" : "/cost");
            case "get_rightsizing" -> new Label("Read the Rightsizing tab" + on, azure ? "/azure-rightsizing" : "/rightsizing");
            case "get_reservations" -> new Label("Read the Reservations tab" + on, azure ? "/azure-reservations" : "/reservation");
            case "get_security_findings" -> new Label("Read the Security tab" + on, azure ? "/azure-security" : "/security");
            case "list_resources" -> new Label("Read the CloudList inventory" + on, azure ? "/azure-cloudlist" : "/cloudlist");
            case "get_performance_insights" -> new Label("Read the Performance tab" + on, azure ? "/azure-performance" : "/performance");
            case "get_alerts" -> new Label("Read cloud alerts" + on, azure ? "/azure-alerts" : "/alerts");
            case "get_autospotting" -> new Label("Read Autospotting" + on, "/autospotting");
            case "get_schedules" -> new Label("Read CloudSitter schedules" + on, azure ? "/azure-cloudsitter" : "/cloudsitter");
            case "list_kubernetes_clusters" -> new Label("Read CloudK8s clusters" + on, "/cloudk8s");
            case "get_compliance_report" -> new Label("Read the Compliance report" + on, "/complianceops");
            case "list_incidents" -> new Label("Listed XamPulse incidents" + on, "/sre");
            case "list_tickets" -> new Label("Listed your support tickets", "/tickets");
            default -> new Label("Used " + (tool == null ? "a tool" : tool.replace('_', ' ')) + on, null);
        };
    }

    private static String minutes(Object raw) {
        if (!(raw instanceof Number n)) return "";
        int m = n.intValue();
        return m >= 60 && m % 60 == 0 ? ", last " + (m / 60) + " h" : ", last " + m + " min";
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = o.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static String clip(String s) {
        if (s == null) return "all lines";
        String clean = s.replaceAll("\\p{Cntrl}", " ");
        return clean.length() <= 80 ? clean : clean.substring(0, 80) + "...";
    }
}
