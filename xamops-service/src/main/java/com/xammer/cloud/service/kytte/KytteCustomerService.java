package com.xammer.cloud.service.kytte;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import com.xammer.cloud.domain.KytteCustomer;
import com.xammer.cloud.domain.KytteCustomerKey;
import com.xammer.cloud.repository.KytteCustomerKeyRepository;
import com.xammer.cloud.repository.KytteCustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Kytte Agent Observability customer onboarding for BillOps admin: customers, their agent keys, their Kytte
 * group and the SDK setup. Customers live in XamOps; keys are issued and revoked in Kytte through
 * {@link KytteAgentKeyClient}; group steps go through {@link KytteGroupGateway}, which waits on Kytte today.
 */
@Service
public class KytteCustomerService {

    private static final Logger log = LoggerFactory.getLogger(KytteCustomerService.class);
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._&()-]{0,119}$");
    private static final Pattern KEY_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,47}$");
    private static final Pattern AGENT_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$");
    private static final Pattern AWS_ACCOUNT = Pattern.compile("^\\d{12}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,189}\\.[^@\\s]{1,40}$");
    private static final Pattern GROUP_ID = Pattern.compile("^[A-Za-z0-9-]{1,80}$");
    private static final int MAX_AGENT_LIMIT = 500;

    public record CustomerInput(String name, String awsAccountId, String contactEmail, String plan, String status,
                                Integer agentLimit) {
    }

    private final KytteCustomerRepository customers;
    private final KytteCustomerKeyRepository keys;
    private final KytteAgentKeyClient kytteKeys;
    private final KytteGroupGateway groups;
    private final String ingestUrl;
    /**
     * Kytte keys that belong to Xammer itself (for example XamAI's own key). They are never offered to a customer,
     * cannot be linked to one, and cannot be revoked from this screen, so onboarding can never cut off Xammer's
     * own agent data.
     */
    private final Set<String> protectedKeyIds;

    public KytteCustomerService(KytteCustomerRepository customers, KytteCustomerKeyRepository keys,
                                KytteAgentKeyClient kytteKeys, KytteGroupGateway groups,
                                @Value("${kytte.sdk.ingest-url:https://connect.kytte.ai}") String ingestUrl,
                                @Value("${kytte.protected-key-ids:}") String protectedKeyIds) {
        this.protectedKeyIds = java.util.Arrays.stream((protectedKeyIds == null ? "" : protectedKeyIds).split(","))
                .map(String::trim).filter(id -> !id.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.customers = customers;
        this.keys = keys;
        this.kytteKeys = kytteKeys;
        this.groups = groups;
        this.ingestUrl = ingestUrl;
    }

    // ---------------------------------------------------------------- reads

    /** Every customer with its key counts, plus Kytte keys no customer holds yet. */
    public Map<String, Object> overview() {
        KytteRead read = readKytte();
        Set<String> linked = new HashSet<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (KytteCustomer c : customers.findAllByOrderByNameAsc()) {
            List<KytteCustomerKey> ks = keys.findByCustomerIdOrderByCreatedAtDesc(c.getId());
            ks.forEach(k -> linked.add(k.getKytteKeyId()));
            rows.add(customerView(c, ks, read));
        }
        List<Map<String, Object>> unlinked = new ArrayList<>();
        if (read.keys != null) {
            for (KytteAgentKeyClient.KeyInfo k : read.keys.values()) {
                if (!linked.contains(k.id()) && !protectedKeyIds.contains(k.id())) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("kytteKeyId", k.id());
                    m.put("name", k.name());
                    m.put("prefix", k.prefix());
                    m.put("createdAt", k.createdAt());
                    m.put("lastUsedAt", k.lastUsedAt());
                    unlinked.add(m);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kytteConfigured", kytteKeys.configured());
        out.put("kytteError", read.error);
        out.put("ingestUrl", ingestUrl);
        out.put("capabilities", capabilitiesView());
        out.put("customers", rows);
        out.put("unlinkedKeys", unlinked);
        return out;
    }

    public Map<String, Object> customer(long id) {
        KytteCustomer c = find(id);
        KytteRead read = readKytte();
        List<KytteCustomerKey> ks = keys.findByCustomerIdOrderByCreatedAtDesc(c.getId());
        Map<String, Object> out = customerView(c, ks, read);
        out.put("keys", ks.stream().map(k -> keyView(k, read)).toList());
        out.put("kytteError", read.error);
        out.put("capabilities", capabilitiesView());
        out.put("setup", KytteSdkSetup.build(ingestUrl, defaultAgentName(c, ks), null));
        return out;
    }

    // ---------------------------------------------------------------- customer writes (XamOps only)

    @Transactional
    public Map<String, Object> create(CustomerInput in, Long userId) {
        String name = requireName(in.name());
        if (customers.existsByNameIgnoreCase(name)) {
            throw bad(HttpStatus.CONFLICT, "A customer with that name already exists.");
        }
        KytteCustomer c = new KytteCustomer();
        c.setName(name);
        KytteCustomer.Plan plan = parsePlan(in.plan() == null ? "STARTER" : in.plan());
        c.setPlan(plan);
        c.setStatus(in.status() == null ? KytteCustomer.Status.TRIAL : parseStatus(in.status()));
        c.setAgentLimit(in.agentLimit() == null ? plan.defaultAgentLimit : requireLimit(in.agentLimit()));
        c.setAwsAccountId(optionalAws(in.awsAccountId()));
        c.setContactEmail(optionalEmail(in.contactEmail()));
        c.setCreatedByUserId(userId);
        saveCustomer(c);
        log.info("Kytte customer {} created by user {}", c.getId(), userId);
        return customer(c.getId());
    }

    @Transactional
    public Map<String, Object> update(long id, CustomerInput in, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        if (in.name() != null) {
            String name = requireName(in.name());
            if (!name.equalsIgnoreCase(c.getName()) && customers.existsByNameIgnoreCase(name)) {
                throw bad(HttpStatus.CONFLICT, "A customer with that name already exists.");
            }
            c.setName(name);
        }
        if (in.plan() != null) {
            c.setPlan(parsePlan(in.plan()));
        }
        if (in.status() != null) {
            c.setStatus(parseStatus(in.status()));
        }
        if (in.agentLimit() != null) {
            c.setAgentLimit(requireLimit(in.agentLimit()));
        }
        if (in.awsAccountId() != null) {
            c.setAwsAccountId(optionalAws(in.awsAccountId()));
        }
        if (in.contactEmail() != null) {
            c.setContactEmail(optionalEmail(in.contactEmail()));
        }
        saveCustomer(c);
        log.info("Kytte customer {} updated by user {}", id, userId);
        return customer(id);
    }

    /** Removes a customer from XamOps. Refused while it holds an active key, so no key is left untracked. */
    @Transactional
    public void delete(long id, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        if (keys.countByCustomerIdAndRevokedAtIsNull(c.getId()) > 0) {
            throw bad(HttpStatus.CONFLICT, "Revoke this customer's agent keys first.");
        }
        keys.deleteAll(keys.findByCustomerIdOrderByCreatedAtDesc(c.getId()));
        customers.delete(c);
        log.info("Kytte customer {} deleted by user {}", id, userId);
    }

    // ---------------------------------------------------------------- keys (write to Kytte)

    /**
     * Issues an agent key in Kytte for this customer. The response carries the key and its setup once; only the
     * key's id, name and prefix are kept.
     */
    @Transactional
    public Map<String, Object> createKey(long id, String keyName, String agentName, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        if (c.getStatus() == KytteCustomer.Status.SUSPENDED) {
            throw bad(HttpStatus.CONFLICT, "This customer is suspended. Set it to Active or Trial to issue keys.");
        }
        String name = keyName == null ? "" : keyName.trim();
        if (!KEY_NAME.matcher(name).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Key name: 1 to 48 letters, digits, dots, dashes or underscores.");
        }
        String agent = agentName == null || agentName.isBlank() ? name : agentName.trim();
        if (!AGENT_NAME.matcher(agent).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Agent name: 1 to 80 letters, digits, dots, dashes or underscores.");
        }
        long active = keys.countByCustomerIdAndRevokedAtIsNull(c.getId());
        if (active >= c.getAgentLimit()) {
            throw bad(HttpStatus.CONFLICT, "This customer is at its limit of " + c.getAgentLimit() + " agent keys.");
        }
        // Kytte's key list is one list for all of Xammer's customers, so the Kytte name carries the customer.
        String kytteName = truncate(slug(c.getName()) + "-" + name, 80);
        KytteAgentKeyClient.CreatedKey created = callKytte(() -> kytteKeys.create(kytteName));
        KytteCustomerKey k = new KytteCustomerKey();
        k.setCustomerId(c.getId());
        k.setKytteKeyId(created.id());
        k.setName(name);
        k.setPrefix(created.prefix());
        k.setAgentName(agent);
        k.setCreatedByUserId(userId);
        try {
            // Flushed here, not at commit, so a failed write lands in this catch while the key can still be revoked.
            keys.saveAndFlush(k);
        } catch (RuntimeException e) {
            // Never leave a working key in Kytte that XamOps cannot show or revoke.
            log.error("Saving Kytte key {} failed; revoking it in Kytte", created.id());
            try {
                kytteKeys.revoke(created.id());
            } catch (RuntimeException revokeFailed) {
                log.error("Revoking orphan Kytte key {} failed: {}", created.id(), revokeFailed.getClass().getSimpleName());
            }
            throw bad(HttpStatus.INTERNAL_SERVER_ERROR, "The key could not be saved, so it was revoked in Kytte.");
        }
        log.info("Kytte key {} issued to customer {} by user {}", created.id(), c.getId(), userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", keyView(k, KytteRead.empty()));
        out.put("secret", created.key());
        out.put("setup", KytteSdkSetup.build(ingestUrl, agent, created.key()));
        out.put("groupAssigned", tryAssignToGroup(c, created.id()));
        return out;
    }

    @Transactional
    public void revokeKey(long id, long keyId, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        KytteCustomerKey k = keys.findByIdAndCustomerId(keyId, c.getId())
                .orElseThrow(() -> bad(HttpStatus.NOT_FOUND, "No such key for this customer."));
        if (k.getRevokedAt() != null) {
            return;
        }
        if (protectedKeyIds.contains(k.getKytteKeyId())) {
            throw bad(HttpStatus.CONFLICT, "That key is one of Xammer's own and cannot be revoked from here.");
        }
        callKytte(() -> {
            kytteKeys.revoke(k.getKytteKeyId());
            return null;
        });
        k.setRevokedAt(Instant.now());
        k.setRevokedByUserId(userId);
        keys.save(k);
        log.info("Kytte key {} of customer {} revoked by user {}", k.getKytteKeyId(), c.getId(), userId);
    }

    /** Records that an existing Kytte key, made in Kytte's console, belongs to this customer. Reads Kytte only. */
    @Transactional
    public Map<String, Object> linkKey(long id, String kytteKeyId, String agentName, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        if (kytteKeyId == null || !GROUP_ID.matcher(kytteKeyId).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Unknown key.");
        }
        if (protectedKeyIds.contains(kytteKeyId)) {
            throw bad(HttpStatus.CONFLICT, "That key is one of Xammer's own and cannot be given to a customer.");
        }
        if (keys.countByCustomerIdAndRevokedAtIsNull(c.getId()) >= c.getAgentLimit()) {
            throw bad(HttpStatus.CONFLICT, "This customer is at its limit of " + c.getAgentLimit() + " agent keys.");
        }
        KytteRead read = readKytte();
        if (read.keys == null) {
            throw bad(HttpStatus.BAD_GATEWAY, "Could not read Kytte's keys: " + read.error);
        }
        KytteAgentKeyClient.KeyInfo info = read.keys.get(kytteKeyId);
        if (info == null) {
            throw bad(HttpStatus.NOT_FOUND, "Kytte has no active key with that id.");
        }
        if (keys.findAll().stream().anyMatch(k -> k.getKytteKeyId().equals(kytteKeyId))) {
            throw bad(HttpStatus.CONFLICT, "That key already belongs to a customer.");
        }
        String agent = agentName == null || agentName.isBlank() ? slugAgent(info.name()) : agentName.trim();
        if (!AGENT_NAME.matcher(agent).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Agent name: 1 to 80 letters, digits, dots, dashes or underscores.");
        }
        KytteCustomerKey k = new KytteCustomerKey();
        k.setCustomerId(c.getId());
        k.setKytteKeyId(info.id());
        k.setName(truncate(info.name() == null ? "key" : info.name(), 80));
        k.setPrefix(info.prefix());
        k.setAgentName(agent);
        k.setCreatedByUserId(userId);
        try {
            keys.saveAndFlush(k);
        } catch (DataIntegrityViolationException e) {
            // Another request linked the same key a moment ago (kytte_key_id is unique).
            throw bad(HttpStatus.CONFLICT, "That key already belongs to a customer.");
        }
        log.info("Kytte key {} linked to customer {} by user {}", info.id(), c.getId(), userId);
        return customer(id);
    }

    // ---------------------------------------------------------------- group

    /** Creates the customer's Kytte group. Waits on Kytte today; the answer names the missing endpoint. */
    public Map<String, Object> createGroup(long id, Long userId) {
        KytteCustomer c = find(id);
        if (c.getGroupState() == KytteCustomer.GroupState.LINKED) {
            throw bad(HttpStatus.CONFLICT, "This customer already has a Kytte group.");
        }
        KytteGroupGateway.CreatedGroup g = groups.createGroup(c.getName(), "XamOps customer " + c.getId());
        c.setKytteGroupId(g.id());
        c.setGroupState(KytteCustomer.GroupState.LINKED);
        customers.save(c);
        log.info("Kytte group {} created for customer {} by user {}", g.id(), id, userId);
        return customer(id);
    }

    /**
     * Records the id of a group made in Kytte's console (Settings, Auth, Groups), or clears it with a blank id.
     * XamOps-only: nothing is sent to Kytte.
     */
    @Transactional
    public Map<String, Object> setGroupId(long id, String groupId, Long userId) {
        KytteCustomer c = lockedCustomer(id);
        if (groupId == null || groupId.isBlank()) {
            c.setKytteGroupId(null);
            c.setGroupState(KytteCustomer.GroupState.NOT_CREATED);
        } else {
            String g = groupId.trim();
            if (!GROUP_ID.matcher(g).matches()) {
                throw bad(HttpStatus.BAD_REQUEST, "A Kytte group id is letters, digits and dashes.");
            }
            c.setKytteGroupId(g);
            c.setGroupState(KytteCustomer.GroupState.LINKED);
        }
        customers.save(c);
        log.info("Kytte group of customer {} set by user {}", id, userId);
        return customer(id);
    }

    public void inviteMember(long id, String email, Long userId) {
        KytteCustomer c = find(id);
        if (c.getKytteGroupId() == null) {
            throw bad(HttpStatus.CONFLICT, "Link a Kytte group first.");
        }
        String e = optionalEmail(email);
        if (e == null) {
            throw bad(HttpStatus.BAD_REQUEST, "Enter an email address.");
        }
        groups.inviteMember(c.getKytteGroupId(), e);
        log.info("Kytte member invited to customer {} by user {}", id, userId);
    }

    // ---------------------------------------------------------------- helpers

    private boolean tryAssignToGroup(KytteCustomer c, String kytteKeyId) {
        if (c.getKytteGroupId() == null || !groups.capabilities().assignKeyToGroup()) {
            return false;
        }
        try {
            groups.assignKey(c.getKytteGroupId(), kytteKeyId);
            return true;
        } catch (RuntimeException e) {
            log.warn("Putting Kytte key {} in group of customer {} failed: {}", kytteKeyId, c.getId(),
                    e.getClass().getSimpleName());
            return false;
        }
    }

    private Map<String, Object> capabilitiesView() {
        KytteGroupGateway.Capabilities caps = groups.capabilities();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("createKey", true);
        m.put("revokeKey", true);
        m.put("createGroup", caps.createGroup());
        m.put("assignKeyToGroup", caps.assignKeyToGroup());
        m.put("inviteMember", caps.inviteMember());
        Map<String, String> waiting = new LinkedHashMap<>();
        if (!caps.createGroup()) {
            waiting.put("createGroup", PendingKytteGroupGateway.CREATE_GROUP);
        }
        if (!caps.assignKeyToGroup()) {
            waiting.put("assignKeyToGroup", PendingKytteGroupGateway.ASSIGN_KEY);
        }
        if (!caps.inviteMember()) {
            waiting.put("inviteMember", PendingKytteGroupGateway.INVITE_MEMBER);
        }
        m.put("waitingOn", waiting);
        return m;
    }

    private Map<String, Object> customerView(KytteCustomer c, List<KytteCustomerKey> ks, KytteRead read) {
        long active = ks.stream().filter(k -> k.getRevokedAt() == null).count();
        String lastUsed = ks.stream().filter(k -> k.getRevokedAt() == null)
                .map(k -> read.keys == null ? null : read.keys.get(k.getKytteKeyId()))
                .filter(Objects::nonNull).map(KytteAgentKeyClient.KeyInfo::lastUsedAt).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("awsAccountId", c.getAwsAccountId());
        m.put("contactEmail", c.getContactEmail());
        m.put("plan", c.getPlan().name());
        m.put("status", c.getStatus().name());
        m.put("agentLimit", c.getAgentLimit());
        m.put("activeKeys", active);
        m.put("groupState", c.getGroupState().name());
        m.put("kytteGroupId", c.getKytteGroupId());
        m.put("lastUsedAt", lastUsed);
        m.put("createdAt", c.getCreatedAt() == null ? null : c.getCreatedAt().toString());
        Map<String, Boolean> steps = new LinkedHashMap<>();
        steps.put("customer", true);
        steps.put("group", c.getGroupState() == KytteCustomer.GroupState.LINKED);
        steps.put("key", active > 0);
        steps.put("sending", lastUsed != null);
        m.put("onboarding", steps);
        return m;
    }

    private Map<String, Object> keyView(KytteCustomerKey k, KytteRead read) {
        KytteAgentKeyClient.KeyInfo info = read.keys == null ? null : read.keys.get(k.getKytteKeyId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", k.getId());
        m.put("name", k.getName());
        m.put("prefix", k.getPrefix());
        m.put("agentName", k.getAgentName());
        m.put("createdAt", k.getCreatedAt() == null ? null : k.getCreatedAt().toString());
        m.put("revokedAt", k.getRevokedAt() == null ? null : k.getRevokedAt().toString());
        m.put("lastUsedAt", info == null ? null : info.lastUsedAt());
        // null when Kytte could not be read; false when an active key here is no longer in Kytte's list.
        m.put("inKytte", read.keys == null ? null : (k.getRevokedAt() == null ? info != null : null));
        return m;
    }

    private record KytteRead(Map<String, KytteAgentKeyClient.KeyInfo> keys, String error) {
        static KytteRead empty() {
            return new KytteRead(null, null);
        }
    }

    private KytteRead readKytte() {
        if (!kytteKeys.configured()) {
            return new KytteRead(null, "kytte_not_configured");
        }
        try {
            Map<String, KytteAgentKeyClient.KeyInfo> byId = new HashMap<>();
            for (KytteAgentKeyClient.KeyInfo k : kytteKeys.list()) {
                if (k.id() != null) {
                    byId.put(k.id(), k);
                }
            }
            return new KytteRead(byId, null);
        } catch (KytteCallException e) {
            return new KytteRead(null, e.code());
        }
    }

    private <T> T callKytte(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (KytteCallException e) {
            HttpStatus status = "kytte_not_configured".equals(e.code()) ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            throw bad(status, "Kytte did not accept the request (" + e.code() + ").");
        }
    }

    private String defaultAgentName(KytteCustomer c, List<KytteCustomerKey> ks) {
        return ks.stream().filter(k -> k.getRevokedAt() == null).map(KytteCustomerKey::getAgentName).findFirst()
                .orElse(truncate(slug(c.getName()) + "-agent", 80));
    }

    /** Saves now (not at commit) so a name another request took a moment ago is a clean 409, not a 500. */
    private void saveCustomer(KytteCustomer c) {
        try {
            customers.saveAndFlush(c);
        } catch (DataIntegrityViolationException e) {
            throw bad(HttpStatus.CONFLICT, "A customer with that name already exists.");
        }
    }

    /** The customer for a write, its row locked for the rest of the transaction (see findByIdForUpdate). */
    private KytteCustomer lockedCustomer(long id) {
        return customers.findByIdForUpdate(id).orElseThrow(() -> bad(HttpStatus.NOT_FOUND, "No such customer."));
    }

    private KytteCustomer find(long id) {
        return customers.findById(id).orElseThrow(() -> bad(HttpStatus.NOT_FOUND, "No such customer."));
    }

    private static String requireName(String name) {
        String n = name == null ? "" : name.trim();
        if (!NAME.matcher(n).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Customer name: 1 to 120 characters, starting with a letter or digit.");
        }
        return n;
    }

    private static int requireLimit(Integer limit) {
        if (limit == null || limit < 1 || limit > MAX_AGENT_LIMIT) {
            throw bad(HttpStatus.BAD_REQUEST, "Agent key limit: 1 to " + MAX_AGENT_LIMIT + ".");
        }
        return limit;
    }

    private static KytteCustomer.Plan parsePlan(String plan) {
        try {
            return KytteCustomer.Plan.valueOf(plan.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw bad(HttpStatus.BAD_REQUEST, "Plan: Starter, Growth or Enterprise.");
        }
    }

    private static KytteCustomer.Status parseStatus(String status) {
        try {
            return KytteCustomer.Status.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw bad(HttpStatus.BAD_REQUEST, "Status: Trial, Active or Suspended.");
        }
    }

    private static String optionalAws(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String t = id.trim();
        if (!AWS_ACCOUNT.matcher(t).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "AWS account id: 12 digits.");
        }
        return t;
    }

    private static String optionalEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String t = email.trim();
        if (t.length() > 254 || !EMAIL.matcher(t).matches()) {
            throw bad(HttpStatus.BAD_REQUEST, "Enter a valid email address.");
        }
        return t;
    }

    static String slug(String s) {
        String out = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        return out.isEmpty() ? "customer" : truncate(out, 40);
    }

    private static String slugAgent(String s) {
        String out = s == null ? "" : s.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("(^[-._]+|-+$)", "");
        return out.isEmpty() ? "agent" : truncate(out, 80);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static ResponseStatusException bad(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
