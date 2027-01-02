package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.controller.AlertsApiController;
import com.xammer.cloud.controller.AutoSpottingController;
import com.xammer.cloud.controller.CloudK8sController;
import com.xammer.cloud.controller.CloudlistController;
import com.xammer.cloud.controller.CloudsitterController;
import com.xammer.cloud.controller.ComplianceOpsController;
import com.xammer.cloud.controller.CostController;
import com.xammer.cloud.controller.EbsDiskRightsizingController;
import com.xammer.cloud.controller.PerformanceInsightsController;
import com.xammer.cloud.controller.ReservationController;
import com.xammer.cloud.controller.SecurityController;
import com.xammer.cloud.controller.aws.AwsRightsizingController;
import com.xammer.cloud.controller.azure.AzureCloudGuardAlertsController;
import com.xammer.cloud.controller.azure.AzureCloudListController;
import com.xammer.cloud.controller.azure.AzureCloudsitterController;
import com.xammer.cloud.controller.azure.AzureCostInsightsController;
import com.xammer.cloud.controller.azure.AzureDiskRightsizingController;
import com.xammer.cloud.controller.azure.AzurePerformanceController;
import com.xammer.cloud.controller.azure.AzureReservationController;
import com.xammer.cloud.controller.azure.AzureRightsizingController;
import com.xammer.cloud.controller.azure.AzureSecurityController;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.TicketDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.TicketService;
import com.xammer.cloud.xamai.sre.XamaiInvestigation;
import com.xammer.cloud.xamai.sre.XamaiInvestigationRepository;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Read-only tools for the XamOps tabs beyond cost: rightsizing, reservations, security, inventory, performance,
 * alerts, Autospotting, CloudSitter schedules, Kubernetes, compliance, XamPulse incidents and support tickets.
 *
 * <p>Each tool calls the same endpoint method the tab's page calls, so the assistant sees what the tab shows,
 * including the page's snapshot, merge and currency rules that live in those controllers. Only GET handlers are
 * used. The account is checked by {@link AgentToolRegistry} before any of them runs (the user's client, narrowed by
 * account grants), and the controllers' own access checks still apply on top.
 *
 * <p>Every result is shrunk to a bounded JSON tree (lists capped, long text clipped) so one tab cannot flood the
 * model's context. Controllers are reached through {@link ObjectProvider}, so a tab that is switched off on an
 * environment makes its tool answer "not available" instead of stopping XamOps from starting.
 */
@Component("xamaiTabTools")
public class TabTools {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TabTools.class);

    static final int MAX_LIST = 15;
    static final int MAX_TEXT = 300;
    static final int MAX_DEPTH = 6;
    static final long TIMEOUT_SECONDS = 45;
    static final int MAX_RESULT_CHARS = 12_000;

    /** Resolves the accountId argument to an account the user may open, or throws. */
    @FunctionalInterface
    interface AccountGate {
        CloudAccount owned(ClientUserDetails user, Map<String, Object> args);
    }

    private final ObjectMapper mapper;
    private final ObjectProvider<CostController> cost;
    private final ObjectProvider<AzureCostInsightsController> azureCost;
    private final ObjectProvider<AwsRightsizingController> rightsizing;
    private final ObjectProvider<EbsDiskRightsizingController> ebs;
    private final ObjectProvider<AzureRightsizingController> azureRightsizing;
    private final ObjectProvider<AzureDiskRightsizingController> azureDisks;
    private final ObjectProvider<ReservationController> reservations;
    private final ObjectProvider<AzureReservationController> azureReservations;
    private final ObjectProvider<SecurityController> security;
    private final ObjectProvider<AzureSecurityController> azureSecurity;
    private final ObjectProvider<CloudlistController> cloudlist;
    private final ObjectProvider<AzureCloudListController> azureCloudlist;
    private final ObjectProvider<PerformanceInsightsController> performance;
    private final ObjectProvider<AzurePerformanceController> azurePerformance;
    private final ObjectProvider<AlertsApiController> alerts;
    private final ObjectProvider<AzureCloudGuardAlertsController> azureAlerts;
    private final ObjectProvider<AutoSpottingController> autospotting;
    private final ObjectProvider<CloudsitterController> cloudsitter;
    private final ObjectProvider<AzureCloudsitterController> azureCloudsitter;
    private final ObjectProvider<CloudK8sController> k8s;
    private final ObjectProvider<ComplianceOpsController> compliance;
    private final ObjectProvider<IncidentService> incidents;
    private final ObjectProvider<XamaiInvestigationRepository> investigations;
    private final ObjectProvider<TicketService> tickets;

    @SuppressWarnings("java:S107") // one provider per tab, by design
    public TabTools(ObjectMapper objectMapper,
                    ObjectProvider<CostController> cost,
                    ObjectProvider<AzureCostInsightsController> azureCost,
                    ObjectProvider<AwsRightsizingController> rightsizing,
                    ObjectProvider<EbsDiskRightsizingController> ebs,
                    ObjectProvider<AzureRightsizingController> azureRightsizing,
                    ObjectProvider<AzureDiskRightsizingController> azureDisks,
                    ObjectProvider<ReservationController> reservations,
                    ObjectProvider<AzureReservationController> azureReservations,
                    ObjectProvider<SecurityController> security,
                    ObjectProvider<AzureSecurityController> azureSecurity,
                    ObjectProvider<CloudlistController> cloudlist,
                    ObjectProvider<AzureCloudListController> azureCloudlist,
                    ObjectProvider<PerformanceInsightsController> performance,
                    ObjectProvider<AzurePerformanceController> azurePerformance,
                    ObjectProvider<AlertsApiController> alerts,
                    ObjectProvider<AzureCloudGuardAlertsController> azureAlerts,
                    ObjectProvider<AutoSpottingController> autospotting,
                    ObjectProvider<CloudsitterController> cloudsitter,
                    ObjectProvider<AzureCloudsitterController> azureCloudsitter,
                    ObjectProvider<CloudK8sController> k8s,
                    ObjectProvider<ComplianceOpsController> compliance,
                    ObjectProvider<IncidentService> incidents,
                    ObjectProvider<XamaiInvestigationRepository> investigations,
                    ObjectProvider<TicketService> tickets) {
        this.mapper = objectMapper;
        this.cost = cost;
        this.azureCost = azureCost;
        this.rightsizing = rightsizing;
        this.ebs = ebs;
        this.azureRightsizing = azureRightsizing;
        this.azureDisks = azureDisks;
        this.reservations = reservations;
        this.azureReservations = azureReservations;
        this.security = security;
        this.azureSecurity = azureSecurity;
        this.cloudlist = cloudlist;
        this.azureCloudlist = azureCloudlist;
        this.performance = performance;
        this.azurePerformance = azurePerformance;
        this.alerts = alerts;
        this.azureAlerts = azureAlerts;
        this.autospotting = autospotting;
        this.cloudsitter = cloudsitter;
        this.azureCloudsitter = azureCloudsitter;
        this.k8s = k8s;
        this.compliance = compliance;
        this.incidents = incidents;
        this.investigations = investigations;
        this.tickets = tickets;
    }

    /** The tab tools, each guarded by {@code gate}. */
    List<AgentTool> tools(AccountGate gate) {
        List<AgentTool> list = new ArrayList<>();

        list.add(new AgentTool("get_cost_breakdown",
                "Cost for one month split by service (AWS or Azure) or by region (AWS only), largest first, as on the "
                        + "Cost tab. Use it for 'top cost drivers', 'what costs the most', or spend by service or region.",
                AgentToolRegistry.schemaWithOptional(Map.of(
                        "accountId", AgentToolRegistry.accountIdProp(),
                        "groupBy", Map.of("type", "string", "enum", List.of("SERVICE", "REGION"),
                                "description", "SERVICE (default) or REGION"),
                        "month", Map.of("type", "string", "description", "YYYY-MM; default the current month")),
                        List.of("accountId")),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    YearMonth month = month(args.get("month"), XamAiTime.thisMonth(args));
                    String groupBy = "REGION".equalsIgnoreCase(str(args.get("groupBy"))) ? "REGION" : "SERVICE";
                    Map<String, Object> out = header(a, id);
                    out.put("month", month.toString());
                    out.put("groupBy", groupBy);
                    if (AgentToolRegistry.isAzure(a)) {
                        if (!"SERVICE".equals(groupBy)) {
                            throw new IllegalArgumentException("Azure cost by region is not available; use groupBy SERVICE");
                        }
                        out.put("costs", body(need(azureCost, "Azure cost insights")
                                .chargesByService(id, month.toString(), false)));
                    } else {
                        requireAws(a);
                        LocalDate end = month.equals(XamAiTime.thisMonth(args)) ? XamAiTime.today(args) : month.atEndOfMonth();
                        out.put("costs", await(need(cost, "Cost").getCostBreakdown(id, groupBy, null, false,
                                month.atDay(1).toString(), end.toString())));
                    }
                    return json(out);
                }));

        list.add(new AgentTool("get_rightsizing",
                "Rightsizing recommendations for one account, as on the Rightsizing and disk rightsizing tabs: "
                        + "over-provisioned instances or VMs and disks, with the suggested size and estimated monthly saving. "
                        + "Recommendations only; XamAI never applies them.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    if (AgentToolRegistry.isAzure(a)) {
                        out.put("compute", body(need(azureRightsizing, "Azure rightsizing").getRecommendations(id, false)));
                        out.put("disks", optional(() -> body(need(azureDisks, "Azure disk rightsizing")
                                .getRecommendations(id, false, user))));
                    } else {
                        requireAws(a);
                        out.put("compute", body(need(rightsizing, "Rightsizing").getRecommendations(id, false)));
                        out.put("disks", optional(() -> body(need(ebs, "EBS rightsizing").getRecommendations(id, false))));
                    }
                    return json(out);
                }));

        list.add(new AgentTool("get_reservations",
                "Reserved instances and savings plans for one account, as on the Reservations tab: utilisation, "
                        + "coverage, expiring commitments and purchase recommendations.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    if (AgentToolRegistry.isAzure(a)) {
                        out.put("reservations", body(need(azureReservations, "Azure reservations").getReservations(id, false)));
                    } else {
                        requireAws(a);
                        out.put("reservations", await(need(reservations, "Reservations").getReservationData(id, false)));
                    }
                    return json(out);
                }));

        list.add(new AgentTool("get_security_findings",
                "Open security findings for one account, as on the Security tab: title, severity, resource and how to "
                        + "fix it. Most severe first is not guaranteed; check the severity field.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    Object findings = AgentToolRegistry.isAzure(a)
                            ? body(need(azureSecurity, "Azure security").getSecurityFindings(id, false, user))
                            : awaitAws(a, () -> need(security, "Security").getSecurityFindings(id, false));
                    out.put("findings", findings);
                    return json(out);
                }));

        list.add(new AgentTool("list_resources",
                "The resource inventory of one account, as on the CloudList tab: services with their resource counts "
                        + "and the first resources of each (id, name, type, region, state). Use it for 'what do we run', "
                        + "'how many VMs or buckets', or to find a resource by name.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    out.put("inventory", AgentToolRegistry.isAzure(a)
                            ? body(need(azureCloudlist, "Azure CloudList").getResources(id, false))
                            : awaitAws(a, () -> need(cloudlist, "CloudList").getServicesPaginated(id, 0, 50, false)));
                    return json(out);
                }));

        list.add(new AgentTool("get_performance_insights",
                "Performance insights for one account, as on the Performance tab: resources running hot or idle on CPU, "
                        + "memory or disk, with severity and what to change.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    if (AgentToolRegistry.isAzure(a)) {
                        out.put("insights", body(need(azurePerformance, "Azure performance").getPerformanceInsights(id, false, user)));
                    } else {
                        requireAws(a);
                        PerformanceInsightsController p = need(performance, "Performance");
                        out.put("summary", body(p.getInsightsSummary(id, false, user)));
                        out.put("insights", body(p.getInsights(id, null, false, user)));
                    }
                    return json(out);
                }));

        list.add(new AgentTool("get_alerts",
                "Cloud alerts for one account, as on the Alerts tab: budget, quota, cost anomaly and security alerts with "
                        + "severity. For XamPulse host incidents (Host down, disk pressure) use list_incidents instead.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    out.put("alerts", AgentToolRegistry.isAzure(a)
                            ? body(need(azureAlerts, "Azure alerts").getAlerts(id, false, user))
                            : awaitAws(a, () -> need(alerts, "Alerts").getAlerts(id, false)));
                    return json(out);
                }));

        list.add(new AgentTool("get_autospotting",
                "Autospotting for one AWS account, as on the Autospotting tab: Spot savings so far and each Auto Scaling "
                        + "group with its Spot and On-Demand mix and cost. AWS only.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    if (AgentToolRegistry.isAzure(a)) {
                        throw new IllegalArgumentException("Autospotting data for Azure is not available to XamAI yet");
                    }
                    String id = AgentToolRegistry.providerAccountId(a);
                    AutoSpottingController c = need(autospotting, "Autospotting");
                    Map<String, Object> out = header(a, id);
                    out.put("savings", body(c.getSavings(id, user)));
                    out.put("groups", optional(() -> body(c.listAsgsAllRegions(id, user))));
                    return json(out);
                }));

        list.add(new AgentTool("get_schedules",
                "CloudSitter schedules for one account, as on the CloudSitter tab: which instances or VMs are on a "
                        + "start/stop schedule and which policy each follows.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    out.put("assignments", AgentToolRegistry.isAzure(a)
                            ? body(need(azureCloudsitter, "Azure CloudSitter").getAssignments(id))
                            : body(need(cloudsitter, "CloudSitter").getAssignments(id)));
                    return json(out);
                }));

        list.add(new AgentTool("list_kubernetes_clusters",
                "Kubernetes (EKS) clusters of one AWS account, as on the CloudK8s tab: name, version, status, region "
                        + "and node counts. AWS only.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    if (AgentToolRegistry.isAzure(a)) {
                        throw new IllegalArgumentException("AKS clusters are not available to XamAI yet");
                    }
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    out.put("clusters", await(need(k8s, "CloudK8s").getClusters(id, false)));
                    return json(out);
                }));

        list.add(new AgentTool("get_compliance_report",
                "The compliance report for one account, as on the ComplianceOps tab: score, frameworks, failing "
                        + "controls and the trend over the last 30 days.",
                AgentToolRegistry.schema(Map.of("accountId", AgentToolRegistry.accountIdProp())),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    String id = AgentToolRegistry.providerAccountId(a);
                    Map<String, Object> out = header(a, id);
                    out.put("report", body(need(compliance, "ComplianceOps").getReport(id, 30, user)));
                    return json(out);
                }));

        list.add(new AgentTool("list_incidents",
                "XamPulse incidents for one account, newest first, as on the XamPulse alerts and SRE tabs: title, "
                        + "severity, state, affected hosts, and XamAI SRE's probable cause when an investigation finished.",
                AgentToolRegistry.schemaWithOptional(Map.of(
                        "accountId", AgentToolRegistry.accountIdProp(),
                        "state", Map.of("type", "string", "enum", List.of("OPEN", "ACKED", "RESOLVED"),
                                "description", "Only incidents in this state; default all")),
                        List.of("accountId")),
                (user, args) -> {
                    CloudAccount a = gate.owned(user, args);
                    IncidentService service = need(incidents, "XamPulse incidents");
                    String state = str(args.get("state"));
                    XpPage<XpIncident> page;
                    try {
                        page = service.list(user, List.of(a.getId()), state == null || state.isBlank() ? null
                                : state.trim().toUpperCase(), 0, MAX_LIST);
                    } catch (XamPulseException e) {
                        throw new IllegalArgumentException(e.getMessage());
                    }
                    Map<Long, XamaiInvestigation> byIncident = new LinkedHashMap<>();
                    XamaiInvestigationRepository repo = investigations.getIfAvailable();
                    if (repo != null && !page.items().isEmpty()) {
                        for (XamaiInvestigation inv : repo.findByIncidentIdIn(page.items().stream().map(XpIncident::id).toList())) {
                            // Only investigations of this account; the incident list is already scoped to it.
                            if (Objects.equals(inv.getCloudAccountId(), a.getId())) byIncident.put(inv.getIncidentId(), inv);
                        }
                    }
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (XpIncident i : page.items()) {
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("id", i.id());
                        r.put("title", i.title());
                        r.put("severity", i.severity());
                        r.put("state", i.state());
                        r.put("openedAt", i.openedAt() == null ? null : i.openedAt().toString());
                        r.put("resolvedAt", i.resolvedAt() == null ? null : i.resolvedAt().toString());
                        r.put("hosts", i.instanceIds());
                        r.put("summary", clip(i.summary()));
                        XamaiInvestigation inv = byIncident.get(i.id());
                        if (inv != null) {
                            r.put("investigation", inv.getStatus());
                            r.put("probableCause", clip(inv.getProbableCause()));
                            r.put("confidence", inv.getConfidence());
                        }
                        r.put("link", "/sre/incidents/" + i.id());
                        rows.add(r);
                    }
                    Map<String, Object> out = header(a, AgentToolRegistry.providerAccountId(a));
                    out.put("incidents", rows);
                    out.put("total", page.total());
                    return json(out);
                }));

        list.add(new AgentTool("list_tickets",
                "Support tickets this user can see, as on the Tickets tab, newest first: subject, status, severity, "
                        + "category and account.",
                AgentToolRegistry.schemaWithOptional(Map.of(
                        "status", Map.of("type", "string", "description", "Only tickets with this status, e.g. OPEN or CLOSED")),
                        List.of()),
                (user, args) -> {
                    TicketService service = need(tickets, "Tickets");
                    String status = str(args.get("status"));
                    // TicketService narrows by the signed-in user's role; the client filter is a second, explicit
                    // guard so another client's ticket can never reach the model.
                    List<Map<String, Object>> rows = service.getTicketsForClient(user == null ? null : user.getClientId()).stream()
                            .filter(t -> user != null && Objects.equals(t.getClientId(), user.getClientId()))
                            .filter(t -> status == null || status.isBlank() || status.trim().equalsIgnoreCase(t.getStatus()))
                            .sorted((x, y) -> y.getCreatedAt() == null || x.getCreatedAt() == null ? 0
                                    : y.getCreatedAt().compareTo(x.getCreatedAt()))
                            .limit(MAX_LIST)
                            .map(TabTools::ticketRow)
                            .collect(Collectors.toList());
                    return json(Map.of("tickets", rows));
                }));

        return list;
    }

    // ─── Helpers ──────────────────────────────────────────────────

    private static Map<String, Object> ticketRow(TicketDto t) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", t.getId());
        r.put("subject", t.getSubject());
        r.put("status", t.getStatus());
        r.put("severity", t.getSeverity());
        r.put("category", t.getCategory());
        r.put("service", t.getService());
        r.put("accountId", t.getAccountId());
        r.put("createdAt", t.getCreatedAt() == null ? null : t.getCreatedAt().toString());
        r.put("assignedTo", t.getAssignedToUsername());
        return r;
    }

    private static Map<String, Object> header(CloudAccount a, String id) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accountId", id);
        out.put("provider", a.getProvider());
        return out;
    }

    private static void requireAws(CloudAccount a) {
        if (!AgentToolRegistry.isAws(a)) {
            throw new IllegalArgumentException("this view is not available for " + a.getProvider() + " accounts yet");
        }
    }

    private Object awaitAws(CloudAccount a, Supplier<CompletableFuture<? extends ResponseEntity<?>>> call) {
        requireAws(a);
        return await(call.get());
    }

    private static <T> T need(ObjectProvider<T> provider, String tab) {
        T t = provider.getIfAvailable();
        if (t == null) {
            throw new IllegalArgumentException("the " + tab + " tab is not available on this environment");
        }
        return t;
    }

    /** A secondary section: its failure is reported in place instead of failing the whole answer. */
    private static Object optional(Supplier<Object> section) {
        try {
            return section.get();
        } catch (RuntimeException e) {
            return Map.of("unavailable", e.getMessage() == null ? "could not be loaded" : e.getMessage());
        }
    }

    /** Waits for an async page handler, within the tool's time budget. */
    static Object await(CompletableFuture<? extends ResponseEntity<?>> future) {
        try {
            return body(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (TimeoutException e) {
            throw new ToolMessageException("the tab's data did not load within " + TIMEOUT_SECONDS
                    + " seconds; it may still be building, try again shortly");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolMessageException("stopped before the tab's data loaded");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            // The cause's text can be SDK or database detail; it goes to the log, not to the model or the user.
            log.warn("XamAI tab tool failed: {}", cause.toString());
            throw new ToolMessageException("the tab's data could not be loaded");
        }
    }

    /** The body of a successful response; an error status becomes a message the model can relay. */
    static Object body(ResponseEntity<?> response) {
        if (response == null) {
            throw new ToolMessageException("the tab returned nothing");
        }
        if (!response.getStatusCode().is2xxSuccessful()) {
            Object b = response.getBody();
            String why = b instanceof Map<?, ?> m && m.get("error") != null ? String.valueOf(m.get("error"))
                    : b instanceof Map<?, ?> m2 && m2.get("message") != null ? String.valueOf(m2.get("message"))
                    : "status " + response.getStatusCode().value();
            // The page's own error text is written for the user; clipped so it cannot carry a long payload.
            throw new ToolMessageException("the tab could not load this data: " + clip(why));
        }
        return response.getBody();
    }

    private static YearMonth month(Object raw, YearMonth now) {
        String s = str(raw);
        if (s == null || s.isBlank()) return now;
        try {
            YearMonth m = YearMonth.parse(s.trim());
            if (m.isAfter(now)) throw new IllegalArgumentException("month " + s + " is in the future");
            return m;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("month must be YYYY-MM, e.g. " + now);
        }
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static String clip(String s) {
        if (s == null) return null;
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT) + "...";
    }

    /** Serialises a bounded copy: lists capped (with the full count noted), long text clipped, nulls dropped. */
    String json(Object value) {
        JsonNode tree = mapper.valueToTree(value);
        // Tighter list caps until it fits, so the result stays valid JSON instead of being cut mid-way.
        String text = "";
        for (int cap : new int[] {MAX_LIST, 8, 4, 2}) {
            text = shrink(tree, 0, cap).toString();
            if (text.length() <= MAX_RESULT_CHARS) return text;
        }
        return text.substring(0, MAX_RESULT_CHARS) + "...(truncated)";
    }

    JsonNode shrink(JsonNode node, int depth) {
        return shrink(node, depth, MAX_LIST);
    }

    private JsonNode shrink(JsonNode node, int depth, int listCap) {
        if (node == null) return null;
        if (node.isTextual()) {
            String t = node.asText();
            return t.length() <= MAX_TEXT ? node : mapper.getNodeFactory().textNode(t.substring(0, MAX_TEXT) + "...");
        }
        if (depth >= MAX_DEPTH && node.isContainerNode()) {
            return mapper.getNodeFactory().textNode("(" + (node.isArray() ? node.size() + " items" : "details") + " omitted)");
        }
        if (node.isArray()) {
            ArrayNode out = mapper.createArrayNode();
            for (int i = 0; i < node.size() && i < listCap; i++) out.add(shrink(node.get(i), depth + 1, listCap));
            if (node.size() > listCap) {
                out.add(mapper.getNodeFactory().textNode("... " + (node.size() - listCap) + " more of " + node.size()));
            }
            return out;
        }
        if (node.isObject()) {
            ObjectNode out = mapper.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (e.getValue() == null || e.getValue().isNull()) continue;
                out.set(e.getKey(), shrink(e.getValue(), depth + 1, listCap));
            }
            return out;
        }
        return node;
    }

    /** For tests: the names of every tool, in order. */
    List<String> names(AccountGate gate) {
        return tools(gate).stream().map(AgentTool::name).toList();
    }
}
