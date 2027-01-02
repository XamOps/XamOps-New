package com.xammer.cloud.xamai.sre;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.dto.XpIncident;
import com.xammer.cloud.xampulse.dto.XpPage;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.HostNames;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.alert.SecurityIncidentFindings;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The SRE area's API: XamPulse incidents with XamAI's view-only investigations.
 *
 * <p>Access: incidents are read through XamPulse's {@link IncidentService} as the signed-in user, which
 * authorises every account. An investigation is returned only for an incident the user can read.
 */
@RestController("xamaiSreController")
@RequestMapping("/api/xamai/sre")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class SreController {

    static final int PAGE_SIZE = 25;
    static final int BACKFILL_PER_REQUEST = 5;

    private final IncidentService incidentService;
    private final SreInvestigationService investigations;
    private final CloudAccountRepository accounts;
    private final CloudAccountAccessService access;
    private final ObjectMapper mapper;

    public SreController(IncidentService incidentService, SreInvestigationService investigations,
                         CloudAccountRepository accounts, CloudAccountAccessService access, @Qualifier("objectMapper") ObjectMapper mapper) {
        this.incidentService = incidentService;
        this.investigations = investigations;
        this.accounts = accounts;
        this.access = access;
        this.mapper = mapper;
    }

    /** Optional: the hosts' Name tags, so incident rows lead with the name; absent, only the instance ids are shown. */
    private HostNames hostNames;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostNames(HostNames hostNames) {
        this.hostNames = hostNames;
    }

    /**
     * Incidents for the account selected in the UI, newest first, each with its investigation's status and
     * probable cause. Unresolved incidents without an investigation get one queued (a few per request).
     *
     * @param accountId the provider id from the account dropdown (AWS account id or Azure subscription id)
     */
    public ResponseEntity<?> incidents(ClientUserDetails user, String accountId, String state, int page) {
        return incidents(user, accountId, state, page, null);
    }

    /**
     * As {@link #incidents(ClientUserDetails, String, String, int)}, optionally of one incident type.
     *
     * @param origin RULE, PREDEFINED or SECURITY (any case); absent or blank lists every type. Anything else is 400.
     */
    @GetMapping("/incidents")
    public ResponseEntity<?> incidents(@AuthenticationPrincipal ClientUserDetails user,
                                       @RequestParam String accountId,
                                       @RequestParam(required = false) String state,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(required = false) String origin) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        Optional<CloudAccount> account = accessibleAccount(user, accountId);
        if (account.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Account not found"));
        }
        XpPage<XpIncident> incidents;
        if (origin == null || origin.isBlank()) {
            incidents = incidentService.list(user, List.of(account.get().getId()), state, page, PAGE_SIZE);
        } else {
            try {
                incidents = incidentService.list(user, List.of(account.get().getId()), state, origin, page, PAGE_SIZE);
            } catch (XamPulseException e) {
                if (e.getHttpStatus() != 400) throw e;
                return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
            }
        }

        List<Long> unresolved = incidents.items().stream()
                .filter(i -> !"RESOLVED".equals(i.state())).map(XpIncident::id).toList();
        investigations.backfill(unresolved, BACKFILL_PER_REQUEST);

        Map<Long, XamaiInvestigation> byIncident = new java.util.HashMap<>();
        investigations.findAll(incidents.items().stream().map(XpIncident::id).toList())
                .forEach(i -> byIncident.put(i.getIncidentId(), i));

        List<Map<String, Object>> items = new ArrayList<>();
        for (XpIncident i : incidents.items()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("incident", i);
            row.put("investigation", summary(byIncident.get(i.id())));
            row.put("hostNames", namesOf(i));
            items.add(row);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("page", incidents.page());
        body.put("size", incidents.size());
        body.put("total", incidents.total());
        return ResponseEntity.ok(body);
    }

    /** One incident, with its timeline and full investigation. */
    @GetMapping("/incidents/{id}")
    public ResponseEntity<?> incident(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        XpIncident incident = readable(user, id);
        if (incident == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Incident not found"));
        }
        if (!"RESOLVED".equals(incident.state())) {
            investigations.backfill(List.of(id), 1);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("incident", incident);
        body.put("investigation", full(investigations.find(id).orElse(null)));
        body.put("hostNames", namesOf(incident));
        body.put("playbook", playbookOf(incident));
        Map<String, Object> security = securityOf(incident);
        if (security != null) {
            body.put("security", security);
        }
        return ResponseEntity.ok(body);
    }

    /** XamOps' standard guidance for the incident's kinds (XamOps' own text); empty for security incidents. */
    private List<com.xammer.cloud.xampulse.service.alert.IncidentPlaybook.Playbook> playbookOf(XpIncident incident) {
        try {
            return com.xammer.cloud.xampulse.service.alert.IncidentPlaybook.forIncident(incident.origin(),
                    incidentService.conditionKeysOf(incident.accountId(), incident.id()));
        } catch (RuntimeException e) {
            return List.of(); // guidance is optional: the page still shows the incident
        }
    }
    /** Most linked findings shown on a SECURITY incident's page. */
    static final int MAX_SECURITY_FINDINGS = 50;

    /** Optional: the findings behind SECURITY incidents; absent, the incident page has no findings block. */
    private SecurityIncidentFindings securityFindings;
    private XpIncidentRepository incidentRows;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSecurityFindings(SecurityIncidentFindings securityFindings) {
        this.securityFindings = securityFindings;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIncidentRows(XpIncidentRepository incidentRows) {
        this.incidentRows = incidentRows;
    }

    /**
     * {@code {findings: [...]}} for a SECURITY incident the user may read (already checked by XamPulse), from the
     * incident's own account only; null otherwise.
     */
    private Map<String, Object> securityOf(XpIncident incident) {
        if (!"SECURITY".equals(incident.origin()) || securityFindings == null || incidentRows == null) {
            return null;
        }
        com.xammer.cloud.xampulse.domain.XpIncident row = incidentRows.findById(incident.id())
                .filter(r -> r.getCloudAccountId() != null && r.getCloudAccountId().equals(incident.accountId()))
                .orElse(null);
        if (row == null) {
            return null;
        }
        return Map.of("findings", securityFindings.linked(row, MAX_SECURITY_FINDINGS));
    }

    /** Runs a fresh investigation. View only: it reads data and writes a report, nothing else. */
    @PostMapping("/incidents/{id}/investigate")
    public ResponseEntity<?> investigate(@AuthenticationPrincipal ClientUserDetails user, @PathVariable Long id) {
        if (user == null || user.getClientId() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not signed in"));
        }
        if (readable(user, id) == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Incident not found"));
        }
        return ResponseEntity.accepted().body(Map.of("investigation", summary(investigations.rerun(id))));
    }

    // ─── Helpers ──────────────────────────────────────────────────

    /** The incident if XamPulse lets this user read it; null otherwise (not found and forbidden look the same). */
    private XpIncident readable(ClientUserDetails user, Long id) {
        try {
            return incidentService.get(user, id);
        } catch (XamPulseException | org.springframework.security.access.AccessDeniedException e) {
            return null;
        }
    }

    /** Instance id to host name for the incident's hosts that have one (display only). */
    private Map<String, String> namesOf(XpIncident incident) {
        Map<String, String> out = new LinkedHashMap<>();
        if (hostNames == null || incident.instanceIds() == null) return out;
        for (String instanceId : incident.instanceIds()) {
            String name = hostNames.nameOf(incident.accountId(), instanceId);
            if (name != null && !name.isBlank()) out.put(instanceId, name);
        }
        return out;
    }

    private Optional<CloudAccount> accessibleAccount(ClientUserDetails user, String providerId) {
        if (providerId == null || providerId.isBlank()) return Optional.empty();
        String wanted = providerId.trim();
        return accounts.findByClientId(user.getClientId()).stream()
                .filter(a -> wanted.equals(a.getAwsAccountId()) || wanted.equalsIgnoreCase(a.getAzureSubscriptionId())
                        || wanted.equals(a.getGcpProjectId()))
                .filter(a -> access.canAccess(user, a))
                .findFirst();
    }

    static Map<String, Object> summary(XamaiInvestigation inv) {
        if (inv == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", inv.getStatus());
        m.put("probableCause", inv.getProbableCause());
        m.put("confidence", inv.getConfidence());
        m.put("error", inv.getError());
        m.put("finishedAt", inv.getFinishedAt());
        return m;
    }

    private Map<String, Object> full(XamaiInvestigation inv) {
        Map<String, Object> m = summary(inv);
        if (m == null) return null;
        m.put("report", inv.getReport());
        m.put("steps", read(inv.getStepsJson()));
        m.put("sources", read(inv.getSourcesJson()));
        m.put("protection", inv.getProtection());
        m.put("trace", readObject(inv.getTraceJson()));
        m.put("trigger", inv.getTriggerReason());
        m.put("startedAt", inv.getStartedAt());
        return m;
    }

    private Map<String, Object> readObject(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private List<Map<String, Object>> read(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
