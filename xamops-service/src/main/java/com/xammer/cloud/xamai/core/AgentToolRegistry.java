package com.xammer.cloud.xamai.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.dto.azure.AzureDashboardData;
import com.xammer.cloud.dto.azure.AzureWasteItem;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.DashboardDataService;
import com.xammer.cloud.service.FinOpsService;
import com.xammer.cloud.service.azure.AzureCostAnomalyService;
import com.xammer.cloud.service.azure.AzureDashboardService;
import com.xammer.cloud.service.azure.AzureWasteService;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import com.xammer.cloud.xamai.spi.GroundingProvider;
import com.xammer.cloud.xamai.spi.ToolSpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Read-only tools XamAI may call. Every tool sees only the accounts the signed-in user may open in
 * XamOps: the user's client, narrowed by {@link CloudAccountAccessService} (explicit grants, primary
 * user, platform admin), the same rules as the account dropdown. Account-scoped tools check this
 * before reading any data.
 *
 * <p>An account is addressed by its provider id: the AWS account id or the Azure subscription id.
 * Each tool picks the matching XamOps service for the account's provider. GCP accounts are listed
 * but the cost tools do not support them yet.
 *
 * <p>Cost, waste, playbook and log tools live here; the other XamOps tabs come from {@link TabTools}. Existing
 * AI-developed services (OpenSRE investigations, AnythingLLM, the LiteLLM gateway, the advisor) are deliberately
 * not used.
 */
@Component
public class AgentToolRegistry implements ToolBox {

    private static final int MAX_ITEMS = 15;
    private static final long FINOPS_TIMEOUT_SECONDS = 30;

    private final CloudAccountRepository accountRepository;
    private final CloudAccountAccessService accessService;
    private final FinOpsService finOpsService;
    private final DashboardDataService dashboardDataService;
    private final AzureDashboardService azureDashboardService;
    private final AzureCostAnomalyService azureCostAnomalyService;
    private final AzureWasteService azureWasteService;
    private final ObjectProvider<GroundingProvider> groundingProvider;
    private final LogTools logTools;
    private final ObjectMapper objectMapper;
    private final TabTools tabTools;
    private final List<AgentTool> tools;

    public AgentToolRegistry(CloudAccountRepository accountRepository,
                             CloudAccountAccessService accessService,
                             FinOpsService finOpsService,
                             DashboardDataService dashboardDataService,
                             AzureDashboardService azureDashboardService,
                             AzureCostAnomalyService azureCostAnomalyService,
                             AzureWasteService azureWasteService,
                             ObjectProvider<GroundingProvider> groundingProvider,
                             LogTools logTools,
                             TabTools tabTools,
                             ObjectMapper objectMapper) {
        this.accountRepository = accountRepository;
        this.accessService = accessService;
        this.finOpsService = finOpsService;
        this.dashboardDataService = dashboardDataService;
        this.azureDashboardService = azureDashboardService;
        this.azureCostAnomalyService = azureCostAnomalyService;
        this.azureWasteService = azureWasteService;
        this.groundingProvider = groundingProvider;
        this.logTools = logTools;
        this.objectMapper = objectMapper;
        this.tabTools = tabTools;
        this.tools = buildTools();
    }

    public List<AgentTool> tools() {
        return tools;
    }

    @Override
    public Optional<AgentTool> find(String name) {
        return tools.stream().filter(t -> t.name().equals(name)).findFirst();
    }

    /** Vendor-neutral tool specs, as offered to the model. Providers translate them to their own format. */
    @Override
    public List<ToolSpec> specs() {
        List<ToolSpec> specs = new ArrayList<>();
        for (AgentTool tool : tools) {
            specs.add(new ToolSpec(tool.name(), tool.description(), tool.parameters()));
        }
        return specs;
    }

    /**
     * Describes an account the user may open, for the prompt ("AWS account 111 (prod)"), or empty if the id
     * is blank or not accessible. Used to tell the model which account the user has selected.
     */
    public Optional<String> describeOwnedAccount(ClientUserDetails user, String accountId) {
        return findOwned(user, accountId).map(a ->
                a.getProvider() + " account " + providerAccountId(a)
                        + (a.getAccountName() == null || a.getAccountName().isBlank() ? "" : " (" + a.getAccountName() + ")"));
    }

    /** Provider account id to display name, for the accounts this user may open; used for step labels only. */
    public Map<String, String> accountNames(ClientUserDetails user) {
        Map<String, String> names = new LinkedHashMap<>();
        for (CloudAccount a : accessibleAccounts(user)) {
            String id = providerAccountId(a);
            if (id != null) {
                names.put(id, a.getAccountName() == null || a.getAccountName().isBlank() ? id : a.getAccountName());
            }
        }
        return names;
    }

    // ─── Tool definitions ─────────────────────────────────────────

    private List<AgentTool> buildTools() {
        List<AgentTool> list = new ArrayList<>();

        list.add(new AgentTool(
                "list_cloud_accounts",
                "List the cloud accounts connected to this client, with provider and account id "
                        + "(AWS account id or Azure subscription id). Call this first to find the accountId "
                        + "values the cost tools need.",
                schema(Map.of()),
                (user, args) -> {
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (CloudAccount a : accessibleAccounts(user)) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("provider", a.getProvider());
                        row.put("accountName", a.getAccountName());
                        row.put("accountId", providerAccountId(a));
                        rows.add(row);
                    }
                    return json(rows);
                }));

        list.add(new AgentTool(
                "get_last_month_spend",
                "Get the total cloud spend for the PREVIOUS calendar month only, for one AWS account or Azure "
                        + "subscription, with its currency. For this month or month to date, use get_spend_summary.",
                schema(Map.of("accountId", accountIdProp())),
                (user, args) -> {
                    CloudAccount account = ownedAccount(user, args);
                    String id = providerAccountId(account);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("accountId", id);
                    out.put("provider", account.getProvider());
                    if (isAzure(account)) {
                        AzureDashboardData data = azureDashboardService.getDashboardData(id, false);
                        out.put("lastMonthSpend", data.getLastMonthSpend());
                        out.put("currency", data.getCurrency() == null ? "unknown" : data.getCurrency());
                        if (!data.isDataComplete()) {
                            out.put("warnings", data.getDataWarnings());
                        }
                    } else {
                        Double spend = finOpsService.getLastMonthSpendById(id, false)
                                .get(FINOPS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        out.put("lastMonthSpend", spend == null ? 0 : spend);
                        out.put("currency", "USD");
                    }
                    return json(out);
                }));

        list.add(new AgentTool(
                "get_spend_summary",
                "Get spend for one AWS account or Azure subscription for the current month so far (month to date), "
                        + "the forecast for the whole current month, and the previous month, with currency. These are "
                        + "the same figures as the account dashboard cards. Use it for any question about this month, "
                        + "the current month, month to date, forecast, or comparing this month with last month.",
                schema(Map.of("accountId", accountIdProp())),
                (user, args) -> {
                    CloudAccount account = ownedAccount(user, args);
                    String id = providerAccountId(account);
                    YearMonth now = XamAiTime.thisMonth(args);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("accountId", id);
                    out.put("provider", account.getProvider());
                    out.put("asOf", XamAiTime.today(args).toString());
                    out.put("currentMonth", now.toString());
                    out.put("lastMonth", now.minusMonths(1).toString());
                    if (isAzure(account)) {
                        AzureDashboardData data = azureDashboardService.getDashboardData(id, false);
                        out.put("monthToDateSpend", data.getMonthToDateSpend());
                        out.put("forecastedSpendForCurrentMonth", data.getForecastedSpend());
                        out.put("lastMonthSpend", data.getLastMonthSpend());
                        out.put("currency", data.getCurrency() == null ? "unknown" : data.getCurrency());
                        if (!data.isDataComplete()) {
                            out.put("warnings", data.getDataWarnings());
                        }
                    } else {
                        DashboardData kpi = dashboardDataService.getGranularKpi(id, false, user);
                        DashboardData.Account a = kpi == null ? null : kpi.getSelectedAccount();
                        if (a == null) {
                            throw new ToolMessageException("spend summary is not available for this account yet");
                        }
                        out.put("monthToDateSpend", a.getMonthToDateSpend());
                        out.put("forecastedSpendForCurrentMonth", a.getForecastedSpend());
                        out.put("forecastMethod", "month to date projected linearly to the end of the month");
                        out.put("lastMonthSpend", a.getLastMonthSpend());
                        out.put("currency", "USD");
                    }
                    return json(out);
                }));

        list.add(new AgentTool(
                "get_cost_anomalies",
                "List recent cost anomalies for one AWS account or Azure subscription: services whose spend "
                        + "rose above their baseline. If the result has an unavailableReason, detection could "
                        + "not run, which is not the same as no anomalies.",
                schema(Map.of("accountId", accountIdProp())),
                (user, args) -> {
                    CloudAccount account = ownedAccount(user, args);
                    String id = providerAccountId(account);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("accountId", id);
                    out.put("provider", account.getProvider());
                    List<DashboardData.CostAnomaly> all;
                    if (isAzure(account)) {
                        AzureCostAnomalyService.AnomalyOutcome outcome = azureCostAnomalyService
                                .getCostAnomalies(id, false).get(FINOPS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        all = largestFirst(outcome.anomalies());
                        out.put("unavailableReason", outcome.unavailableReason());
                    } else {
                        List<DashboardData.CostAnomaly> anomalies = finOpsService.getCostAnomaliesById(id, false)
                                .get(FINOPS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        all = largestFirst(anomalies);
                        out.put("unavailableReason", null);
                    }
                    // Totals cover every anomaly, not only the listed ones, so a sum is never taken from a capped list.
                    out.put("totalCount", all.size());
                    out.put("totalUnexpectedSpend", round2(all.stream()
                            .mapToDouble(DashboardData.CostAnomaly::getUnexpectedSpend).sum()));
                    out.put("anomalies", limit(all));
                    out.put("shown", Math.min(all.size(), MAX_ITEMS));
                    if (all.size() > MAX_ITEMS) {
                        out.put("note", "anomalies lists the " + MAX_ITEMS + " largest of " + all.size()
                                + "; use totalCount and totalUnexpectedSpend for totals");
                    }
                    return json(out);
                }));

        list.add(new AgentTool(
                "get_wasted_resources",
                "List idle or wasted resources for one AWS account or Azure subscription with estimated "
                        + "monthly savings, largest first. Findings are recommendations only.",
                schema(Map.of("accountId", accountIdProp())),
                (user, args) -> {
                    CloudAccount account = ownedAccount(user, args);
                    String id = providerAccountId(account);
                    List<?> sortedItems;
                    double totalSavings;
                    if (isAzure(account)) {
                        List<AzureWasteItem> items = new ArrayList<>(azureWasteService.getWasteItems(id, false));
                        items.sort(Comparator.comparingDouble(AzureWasteItem::getMonthlySavings).reversed());
                        totalSavings = items.stream().mapToDouble(AzureWasteItem::getMonthlySavings).sum();
                        sortedItems = items;
                    } else {
                        List<DashboardData.WastedResource> wasted = finOpsService.getWastedResourcesById(id, false)
                                .get(FINOPS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        List<DashboardData.WastedResource> sorted = new ArrayList<>(wasted == null ? List.of() : wasted);
                        sorted.sort(Comparator.comparingDouble(DashboardData.WastedResource::getMonthlySavings).reversed());
                        totalSavings = sorted.stream().mapToDouble(DashboardData.WastedResource::getMonthlySavings).sum();
                        sortedItems = sorted;
                    }
                    // Totals cover every finding, not only the listed ones, so "how much could I save" is never a
                    // sum of the capped list.
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("accountId", id);
                    out.put("provider", account.getProvider());
                    out.put("totalCount", sortedItems.size());
                    out.put("totalMonthlySavings", round2(totalSavings));
                    out.put("shown", Math.min(sortedItems.size(), MAX_ITEMS));
                    if (sortedItems.size() > MAX_ITEMS) {
                        out.put("note", "items lists the " + MAX_ITEMS + " largest of " + sortedItems.size()
                                + "; use totalCount and totalMonthlySavings for totals");
                    }
                    out.put("items", limit(sortedItems));
                    return json(out);
                }));

        list.add(new AgentTool(
                "get_last_month_spend_all_accounts",
                "Get last calendar month's total spend for EVERY AWS account and Azure subscription this user may "
                        + "open, in one call, with currency. Use it for 'what did each account spend' or totals across "
                        + "accounts, instead of calling get_last_month_spend once per account.",
                schema(Map.of()),
                (user, args) -> json(allAccountsLastMonth(user))));

        list.add(new AgentTool(
                "search_playbooks",
                "Search XamOps cost playbooks for what causes a cost problem, how to check it, what to do about it, "
                        + "its risks, and how to read XamOps figures. Use it for any 'why', 'what should we do' or "
                        + "'how do I fix' question, then cite the playbook title and section you used.",
                schema(Map.of("query", Map.of("type", "string",
                        "description", "What to look up, e.g. 'storage spend spike causes' or 'unattached disks'"))),
                (user, args) -> {
                    GroundingProvider grounding = groundingProvider.getIfAvailable();
                    if (grounding == null) {
                        throw new IllegalArgumentException("playbook search is not configured on this environment");
                    }
                    Object raw = args.get("query");
                    String query = raw == null ? "" : raw.toString().trim();
                    if (query.isEmpty()) {
                        throw new IllegalArgumentException("query is required");
                    }
                    List<GroundingPassage> passages = grounding.search(query, 3);
                    List<Map<String, Object>> found = new ArrayList<>();
                    List<Map<String, Object>> citations = new ArrayList<>();
                    for (GroundingPassage p : passages) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("title", p.title());
                        row.put("section", p.section());
                        row.put("content", p.content());
                        found.add(row);
                        citations.add(citation(p));
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("passages", found);
                    // Read by XamAiService and shown as the answer's sources; see AgentTool.
                    out.put("citations", citations);
                    if (passages.isEmpty()) {
                        out.put("note", "no playbook matched; say so rather than guessing");
                    }
                    return json(out);
                }));

        // ─── XamPulse logs and hosts (read-only, bounded) ─────────────

        list.add(new AgentTool(
                "list_hosts",
                "List the hosts XamPulse monitors on one AWS account or Azure subscription: instance id, name, state, "
                        + "health and current CPU, memory and disk percent. Use it to turn a host name into the instance id "
                        + "that log searches need.",
                schema(Map.of("accountId", accountIdProp())),
                (user, args) -> json(logTools.listHosts(user, ownedAnyProvider(user, args)))));

        list.add(new AgentTool(
                "search_logs",
                "Search XamPulse logs on one AWS account or Azure subscription, newest first, at most " + LogTools.MAX_ROWS
                        + " lines, up to " + LogTools.MAX_MINUTES / 60 + " hours back. Write 'query' in the "
                        + LogTools.QUERY_LANGUAGE + " Always show the user the exact query you ran.",
                schemaWithOptional(Map.of(
                        "accountId", accountIdProp(),
                        "query", Map.of("type", "string", "description", "Log filter, e.g. 'severity:>=ERROR service:nginx'"),
                        "minutes", Map.of("type", "integer", "description", "How far back to search, 1-" + LogTools.MAX_MINUTES
                                + " minutes; default " + LogTools.DEFAULT_MINUTES)),
                        List.of("accountId", "query")),
                (user, args) -> json(logTools.searchLogs(user, ownedAnyProvider(user, args),
                        str(args.get("query")), args.get("minutes")))));

        list.add(new AgentTool(
                "get_log_patterns",
                "The most frequent log patterns on one AWS account or Azure subscription for an optional query, with counts "
                        + "and change against the previous window. Use it for 'what is going wrong' or 'what changed' questions.",
                schemaWithOptional(Map.of(
                        "accountId", accountIdProp(),
                        "query", Map.of("type", "string", "description", "Optional log filter, e.g. 'severity:>=WARN'"),
                        "minutes", Map.of("type", "integer", "description", "Window in minutes, 1-" + LogTools.MAX_MINUTES)),
                        List.of("accountId")),
                (user, args) -> json(logTools.logPatterns(user, ownedAnyProvider(user, args),
                        str(args.get("query")), args.get("minutes")))));

        // ─── The other XamOps tabs (read-only, same data as each page) ─

        if (tabTools != null) {
            list.addAll(tabTools.tools(this::ownedAnyProvider));
        }

        return List.copyOf(list);
    }

    // ─── Helpers ──────────────────────────────────────────────────

    /**
     * Returns the requested account after checking it belongs to the caller's client. This is the single
     * client-isolation gate: every account-scoped tool goes through it before reading anything.
     */
    private CloudAccount ownedAccount(ClientUserDetails user, Map<String, Object> args) {
        Object raw = args.get("accountId");
        String accountId = raw == null ? "" : raw.toString().trim();
        if (accountId.isEmpty()) {
            throw new IllegalArgumentException("accountId is required; call list_cloud_accounts first");
        }
        CloudAccount account = findOwned(user, accountId).orElseThrow(() ->
                new IllegalArgumentException("accountId " + accountId + " is not connected to this client "
                        + "or not available to this user"));
        if (!isAws(account) && !isAzure(account)) {
            throw new IllegalArgumentException("accounts on provider " + account.getProvider()
                    + " are not supported by the cost tools yet");
        }
        return account;
    }

    /** Like {@link #ownedAccount} but for tools that work on any provider XamPulse monitors. */
    private CloudAccount ownedAnyProvider(ClientUserDetails user, Map<String, Object> args) {
        Object raw = args.get("accountId");
        String accountId = raw == null ? "" : raw.toString().trim();
        if (accountId.isEmpty()) {
            throw new IllegalArgumentException("accountId is required; call list_cloud_accounts first");
        }
        return findOwned(user, accountId).orElseThrow(() ->
                new IllegalArgumentException("accountId " + accountId + " is not connected to this client "
                        + "or not available to this user"));
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private Optional<CloudAccount> findOwned(ClientUserDetails user, String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return Optional.empty();
        }
        String wanted = accountId.trim();
        return accessibleAccounts(user).stream()
                .filter(a -> wanted.equals(a.getAwsAccountId()) || wanted.equalsIgnoreCase(a.getAzureSubscriptionId())
                        || ("GCP".equalsIgnoreCase(a.getProvider()) && wanted.equals(a.getGcpProjectId())))
                .findFirst();
    }

    /** The user's client's accounts that this user may open, by the same rules as the account dropdown. */
    private List<CloudAccount> accessibleAccounts(ClientUserDetails user) {
        if (user == null || user.getClientId() == null) {
            return List.of();
        }
        return accountRepository.findByClientId(user.getClientId()).stream()
                .filter(a -> accessService.canAccess(user, a))
                .toList();
    }

    /** At most this many accounts are read by the all-accounts tool, in parallel, each within the FinOps timeout. */
    static final int MAX_ALL_ACCOUNTS = 50;

    /**
     * Last month's spend for every AWS and Azure account the user may open. AWS reads start together (FinOpsService is
     * already asynchronous, on the tenant-aware executor) and are then awaited; Azure reads run in turn on this thread,
     * so the request's security and tenant context always apply.
     */
    private Map<String, Object> allAccountsLastMonth(ClientUserDetails user) {
        List<CloudAccount> all = accessibleAccounts(user);
        List<CloudAccount> accounts = all.stream().filter(a -> isAws(a) || isAzure(a)).limit(MAX_ALL_ACCOUNTS).toList();
        Map<CloudAccount, java.util.concurrent.CompletableFuture<Double>> awsSpend = new LinkedHashMap<>();
        for (CloudAccount a : accounts) {
            if (!isAzure(a)) {
                try {
                    awsSpend.put(a, finOpsService.getLastMonthSpendById(providerAccountId(a), false));
                } catch (RuntimeException e) {
                    awsSpend.put(a, java.util.concurrent.CompletableFuture.failedFuture(e));
                }
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (CloudAccount a : accounts) {
            Map<String, Object> row = accountRow(a);
            try {
                if (isAzure(a)) {
                    AzureDashboardData data = azureDashboardService.getDashboardData(providerAccountId(a), false);
                    row.put("lastMonthSpend", data.getLastMonthSpend());
                    row.put("currency", data.getCurrency() == null ? "unknown" : data.getCurrency());
                } else {
                    Double spend = awsSpend.get(a).get(FINOPS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    row.put("lastMonthSpend", spend == null ? 0 : spend);
                    row.put("currency", "USD");
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                row.put("error", "spend did not load for this account");
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accounts", rows);
        out.put("accountCount", rows.size());
        long other = all.stream().filter(a -> !isAws(a) && !isAzure(a)).count();
        if (other > 0) {
            out.put("note", other + " account(s) on other providers are not covered by the cost tools yet");
        }
        if (all.size() - other > MAX_ALL_ACCOUNTS) {
            out.put("truncated", "only the first " + MAX_ALL_ACCOUNTS + " accounts were read");
        }
        return out;
    }

    private static Map<String, Object> accountRow(CloudAccount a) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("provider", a.getProvider());
        row.put("accountName", a.getAccountName());
        row.put("accountId", providerAccountId(a));
        return row;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** Largest unexpected spend first, so the cap never drops the anomaly that explains the rise. */
    private static List<DashboardData.CostAnomaly> largestFirst(List<DashboardData.CostAnomaly> anomalies) {
        if (anomalies == null) return List.of();
        List<DashboardData.CostAnomaly> sorted = new ArrayList<>(anomalies);
        sorted.sort(Comparator.comparingDouble(DashboardData.CostAnomaly::getUnexpectedSpend).reversed());
        return sorted;
    }

    private static Map<String, Object> citation(GroundingPassage p) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("title", p.title());
        c.put("section", p.section());
        c.put("source", p.source());
        return c;
    }

    static boolean isAzure(CloudAccount a) {
        return "Azure".equalsIgnoreCase(a.getProvider());
    }

    static boolean isAws(CloudAccount a) {
        return a.getProvider() == null || "AWS".equalsIgnoreCase(a.getProvider());
    }

    /** The id the cost services expect: the Azure subscription id, or the AWS account id. */
    static String providerAccountId(CloudAccount a) {
        if (isAzure(a)) {
            return a.getAzureSubscriptionId();
        }
        if ("GCP".equalsIgnoreCase(a.getProvider())) {
            return a.getGcpProjectId();
        }
        return a.getAwsAccountId();
    }

    private String json(Object value) {
        try {
            String text = objectMapper.writeValueAsString(value);
            return text.length() > 8_000 ? text.substring(0, 8_000) + "...(truncated)" : text;
        } catch (Exception e) {
            return "error: could not serialise result";
        }
    }

    private static <T> List<T> limit(List<T> items) {
        // Callers that report totals pass the full list and take the counts from it before this cap.
        if (items == null) return List.of();
        return items.size() <= MAX_ITEMS ? items : items.subList(0, MAX_ITEMS);
    }

    static Map<String, Object> accountIdProp() {
        return Map.of("type", "string",
                "description", "AWS account id or Azure subscription id, from list_cloud_accounts");
    }

    /** JSON Schema with only {@code required} properties required. */
    static Map<String, Object> schemaWithOptional(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<>(properties));
        schema.put("required", required);
        return schema;
    }

    /** JSON Schema for a tool with the given properties, all required. */
    static Map<String, Object> schema(Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.copyOf(properties.keySet()));
        return schema;
    }
}
