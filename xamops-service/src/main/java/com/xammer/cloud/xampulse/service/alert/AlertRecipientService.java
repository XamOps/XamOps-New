package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpEmailRecipients;
import com.xammer.cloud.xampulse.dto.XpRecipientCandidate;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 * Who an alert emails, when it has its own list: people of the account's team, picked by user id, and other addresses.
 * Without one, its email goes to the account's primary user ({@link #primaryAddresses}).
 *
 * <p>A person can be picked when they are a user of the account's client who can see the account (the same rule as
 * {@code CloudAccountAccessService.canAccess}: an explicit grant list is exhaustive, otherwise only the primary user
 * holds every account) and has an address. The check is made again each time an alert fires, so someone who lost the
 * account, changed their address or was deleted is followed without anyone editing the alert.
 */
@Service("xpAlertRecipientService")
public class AlertRecipientService {
    private static final Logger log = LoggerFactory.getLogger(AlertRecipientService.class);
    /** Same limit and address check as an email channel (ChannelService). */
    static final int MAX_EMAILS = 10;
    static final int MAX_USERS = 50;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s,;]{1,64}@[^@\\s,;]{1,255}$");

    private final UserRepository users;
    private final UserCloudAccountAccessRepository grants;
    private final CloudAccountRepository accounts;
    private final XamPulseAccessGuard guard;
    private final ObjectMapper mapper;

    public AlertRecipientService(UserRepository users, UserCloudAccountAccessRepository grants, CloudAccountRepository accounts,
                                 XamPulseAccessGuard guard, ObjectMapper objectMapper) {
        this.users = users;
        this.grants = grants;
        this.accounts = accounts;
        this.guard = guard;
        this.mapper = objectMapper;
    }

    /** The people who can be picked for this account's alerts: the signed-in user first, then the primary user, then by name. */
    @Transactional(readOnly = true)
    public List<XpRecipientCandidate> candidates(ClientUserDetails user, Long accountId) {
        CloudAccount account = guard.require(user, accountId);
        Long me = user == null ? null : user.getId();
        return eligible(account).stream()
                .map(u -> new XpRecipientCandidate(u.getId(), u.getUsername(), addressOf(u), Objects.equals(u.getId(), me), u.getCreatedBy() == null))
                .sorted(Comparator.comparing((XpRecipientCandidate c) -> !c.you())
                        .thenComparing(c -> !c.primary())
                        .thenComparing(c -> c.name() == null ? "" : c.name().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /**
     * Checks a list for one account before it is saved, and tidies it: no repeats, addresses trimmed. Returns null when
     * nobody is on it, which puts the alert back on its default, the account's primary user.
     */
    @Transactional(readOnly = true)
    public XpEmailRecipients normalize(Long accountId, XpEmailRecipients in) {
        if (in == null) {
            return null;
        }
        List<Long> ids = in.userIds() == null ? List.of() : in.userIds().stream().filter(Objects::nonNull).distinct().toList();
        Map<String, String> unique = new LinkedHashMap<>();
        if (in.emails() != null) {
            for (String e : in.emails()) {
                String a = e == null ? "" : e.trim();
                if (!a.isEmpty()) {
                    unique.putIfAbsent(a.toLowerCase(Locale.ROOT), a);
                }
            }
        }
        List<String> emails = new ArrayList<>(unique.values());
        if (ids.isEmpty() && emails.isEmpty()) {
            return null;
        }
        if (emails.size() > MAX_EMAILS) {
            throw XamPulseException.invalid("Add at most " + MAX_EMAILS + " other email addresses.");
        }
        if (ids.size() > MAX_USERS) {
            throw XamPulseException.invalid("Pick at most " + MAX_USERS + " people.");
        }
        for (String a : emails) {
            if (!EMAIL.matcher(a).matches()) {
                throw XamPulseException.invalid("One of the email addresses is not valid.");
            }
        }
        if (!ids.isEmpty()) {
            CloudAccount account = accounts.findById(accountId).orElseThrow(XamPulseException::notFound);
            Set<Long> allowed = new HashSet<>();
            eligible(account).forEach(u -> allowed.add(u.getId()));
            if (!allowed.containsAll(ids)) {
                throw XamPulseException.invalid("One of the people picked cannot receive alerts for this account.");
            }
        }
        return new XpEmailRecipients(ids, emails);
    }

    /**
     * The addresses to email now: the picked people who can still see the account and have an address, then the other
     * addresses, without repeats. Never throws; an alert must not fail because a lookup did.
     */
    @Transactional(readOnly = true)
    public List<String> addresses(Long accountId, XpEmailRecipients r) {
        if (r == null) {
            return List.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        try {
            if (r.userIds() != null && !r.userIds().isEmpty()) {
                CloudAccount account = accounts.findById(accountId).orElse(null);
                if (account != null) {
                    Map<Long, User> byId = new HashMap<>();
                    eligible(account).forEach(u -> byId.put(u.getId(), u));
                    for (Long id : r.userIds()) {
                        User u = byId.get(id);
                        String a = u == null ? null : addressOf(u);
                        if (a != null) {
                            out.putIfAbsent(a.toLowerCase(Locale.ROOT), a);
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse alert recipients could not be resolved for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        if (r.emails() != null) {
            for (String a : r.emails()) {
                if (a != null && !a.isBlank()) {
                    out.putIfAbsent(a.trim().toLowerCase(Locale.ROOT), a.trim());
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    /**
     * Who an alert with no list of its own emails: the account's primary user (the client's user who is not a sub-user,
     * the one marked primary among the candidates) when they can see the account and have an address. Empty when there
     * is nobody like that, and the alert then uses the account's alert email. Never throws, as {@link #addresses}.
     */
    @Transactional(readOnly = true)
    public List<String> primaryAddresses(Long accountId) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            CloudAccount account = accountId == null ? null : accounts.findById(accountId).orElse(null);
            if (account != null) {
                eligible(account).stream()
                        .filter(u -> u.getCreatedBy() == null)
                        .sorted(Comparator.comparing(User::getId))
                        .map(AlertRecipientService::addressOf)
                        .filter(Objects::nonNull)
                        .forEach(a -> out.putIfAbsent(a.toLowerCase(Locale.ROOT), a));
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse primary user could not be resolved for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        return new ArrayList<>(out.values());
    }

    public String write(XpEmailRecipients r) {
        return write(mapper, r);
    }

    public XpEmailRecipients read(String json) {
        return read(mapper, json);
    }

    /** The JSON kept (encrypted) in an alert's email_recipients_enc column; null for no list. */
    static String write(ObjectMapper mapper, XpEmailRecipients r) {
        if (r == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(r);
        } catch (JsonProcessingException e) {
            throw XamPulseException.invalid("The email recipients could not be saved.");
        }
    }

    /** Reads email_recipients_enc back; null when empty or unreadable (the alert then emails the account's primary user). */
    static XpEmailRecipients read(ObjectMapper mapper, String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            XpEmailRecipients r = mapper.readValue(json, XpEmailRecipients.class);
            return new XpEmailRecipients(r.userIds() == null ? List.of() : r.userIds(), r.emails() == null ? List.of() : r.emails());
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("XamPulse stored email recipients could not be read: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Users of the account's client who can see the account and have an address. */
    private List<User> eligible(CloudAccount account) {
        Long clientId = account.getClient() == null ? null : account.getClient().getId();
        if (clientId == null) {
            return List.of();
        }
        List<User> team = users.findByClientId(clientId).stream().filter(u -> u.getId() != null && addressOf(u) != null).toList();
        if (team.isEmpty()) {
            return List.of();
        }
        Map<Long, Set<Long>> granted = new HashMap<>();
        for (Object[] row : grants.findUserIdAndAccountIdsByUserIdIn(team.stream().map(User::getId).toList())) {
            granted.computeIfAbsent((Long) row[0], k -> new HashSet<>()).add((Long) row[1]);
        }
        return team.stream().filter(u -> {
            Set<Long> mine = granted.get(u.getId());
            return mine != null && !mine.isEmpty() ? mine.contains(account.getId()) : u.getCreatedBy() == null;
        }).toList();
    }

    /** As NotificationRecipientResolver: the email column, else a username that is an address. */
    private static String addressOf(User u) {
        if (u.getEmail() != null && !u.getEmail().isBlank()) {
            return u.getEmail().trim();
        }
        if (u.getUsername() != null && u.getUsername().contains("@")) {
            return u.getUsername().trim();
        }
        return null;
    }
}
