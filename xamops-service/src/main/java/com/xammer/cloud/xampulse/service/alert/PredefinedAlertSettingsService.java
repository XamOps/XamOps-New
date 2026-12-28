package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.dto.XpEmailRecipients;
import com.xammer.cloud.xampulse.dto.XpPredefinedAlert;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The predefined alerts as each account runs them, and the changes an account makes to them: on or off, the
 * threshold (where the alert has one, within its range) and email on or off. An alert the account never changed runs
 * with the catalog's defaults; resetting one deletes its setting.
 */
@Service("xpPredefinedAlertSettingsService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class PredefinedAlertSettingsService {

    /** What is in force for one predefined alert in one account. */
    public record Effective(boolean enabled, Double threshold, boolean email, XpEmailRecipients recipients) {
        static final Effective DEFAULT = new Effective(true, null, true, null);
        /** An alert that is off until the account switches it on (PredefinedAlertCatalog.DEFAULT_OFF). */
        static final Effective DEFAULT_OFF = new Effective(false, null, true, null);

        public Effective(boolean enabled, Double threshold, boolean email) {
            this(enabled, threshold, email, null);
        }
    }

    /** Checks and reads each alert's own email recipients; absent in some tests, where no alert has any. */
    private AlertRecipientService recipients;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecipients(AlertRecipientService recipients) {
        this.recipients = recipients;
    }

    private final XpPredefinedAlertSettingRepository settings;
    private final PredefinedAlertCatalog catalog;
    private final XamPulseAccessGuard guard;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public PredefinedAlertSettingsService(XpPredefinedAlertSettingRepository settings, PredefinedAlertCatalog catalog, XamPulseAccessGuard guard) {
        this(settings, catalog, guard, Clock.systemUTC());
    }

    PredefinedAlertSettingsService(XpPredefinedAlertSettingRepository settings, PredefinedAlertCatalog catalog, XamPulseAccessGuard guard, Clock clock) {
        this.settings = settings;
        this.catalog = catalog;
        this.guard = guard;
        this.clock = clock;
    }

    /** Every predefined alert of each account, as the account runs it, in the catalog's order. */
    public List<XpPredefinedAlert> list(ClientUserDetails user, List<Long> accountIds) {
        List<XpPredefinedAlert> out = new ArrayList<>();
        for (Long accountId : guard.requireAll(user, accountIds)) {
            Map<String, XpPredefinedAlertSetting> mine = byKey(accountId);
            for (PredefinedAlertCatalog.Definition d : catalog.definitions()) {
                out.add(view(accountId, d, mine.get(d.key())));
            }
        }
        return out;
    }

    /** The application alerts (port, service, requests, logs) of each account, as the account runs them. */
    public List<XpPredefinedAlert> listApplication(ClientUserDetails user, List<Long> accountIds) {
        List<XpPredefinedAlert> out = new ArrayList<>();
        for (Long accountId : guard.requireAll(user, accountIds)) {
            Map<String, XpPredefinedAlertSetting> mine = byKey(accountId);
            for (PredefinedAlertCatalog.Definition d : catalog.applicationDefinitions()) {
                out.add(view(accountId, d, mine.get(d.key())));
            }
        }
        return out;
    }
    /** The security alerts (crypto mining) of each account, as the account runs them. */
    public List<XpPredefinedAlert> listSecurity(ClientUserDetails user, List<Long> accountIds) {
        List<XpPredefinedAlert> out = new ArrayList<>();
        for (Long accountId : guard.requireAll(user, accountIds)) {
            Map<String, XpPredefinedAlertSetting> mine = byKey(accountId);
            for (PredefinedAlertCatalog.Definition d : catalog.securityDefinitions()) {
                out.add(view(accountId, d, mine.get(d.key())));
            }
        }
        return out;
    }
    /** Changes one predefined alert of one account; a null field is left as it is. */
    @Transactional
    public XpPredefinedAlert update(ClientUserDetails user, Long accountId, String key, XpPredefinedAlert.Update change) {
        guard.require(user, accountId);
        PredefinedAlertCatalog.Definition d = definition(key);
        if (change == null) {
            throw XamPulseException.invalid("Nothing to change.");
        }
        if (change.threshold() != null) {
            PredefinedAlertCatalog.Threshold t = catalog.threshold(key)
                    .orElseThrow(() -> XamPulseException.invalid(d.title() + " has no threshold to set."));
            double v = change.threshold();
            if (!Double.isFinite(v) || v < t.min() || v > t.max()) {
                throw XamPulseException.invalid(d.title() + ": the threshold must be between " + fmt(t.min()) + " and " + fmt(t.max()) + " " + t.unit() + ".");
            }
        }
        // An empty list (nobody picked) puts the alert back on its default, the account's primary user.
        XpEmailRecipients own = null;
        if (change.emailRecipients() != null) {
            if (recipients == null) {
                throw XamPulseException.invalid("Choosing email recipients is not available.");
            }
            own = recipients.normalize(accountId, change.emailRecipients());
        }
        XpPredefinedAlertSetting s = settings.findByCloudAccountIdAndConditionKey(accountId, key).orElseGet(() -> {
            XpPredefinedAlertSetting fresh = new XpPredefinedAlertSetting();
            fresh.setCloudAccountId(accountId);
            fresh.setConditionKey(key);
            // A change that does not set enabled leaves the alert on its default (some are off until switched on).
            fresh.setEnabled(PredefinedAlertCatalog.defaultEnabled(key));
            return fresh;
        });
        if (change.enabled() != null) {
            s.setEnabled(change.enabled());
        }
        if (change.email() != null) {
            s.setEmail(change.email());
        }
        if (change.threshold() != null) {
            double dflt = catalog.threshold(key).map(PredefinedAlertCatalog.Threshold::defaultValue).orElse(Double.NaN);
            s.setThreshold(change.threshold() == dflt ? null : change.threshold());
        }
        if (change.emailRecipients() != null) {
            s.setEmailRecipientsEnc(own == null ? null : recipients.write(own));
        }
        s.setUpdatedBy(user == null ? null : user.getId());
        s.setUpdatedAt(clock.instant());
        return view(accountId, d, settings.save(s));
    }

    /** Puts one predefined alert of one account back to the catalog's defaults. */
    @Transactional
    public XpPredefinedAlert reset(ClientUserDetails user, Long accountId, String key) {
        guard.require(user, accountId);
        PredefinedAlertCatalog.Definition d = definition(key);
        settings.findByCloudAccountIdAndConditionKey(accountId, key).ifPresent(settings::delete);
        return view(accountId, d, null);
    }

    /** What is in force for each predefined alert of one account (the evaluator's reading); defaults when unreadable. */
    public Map<String, Effective> effective(Long accountId) {
        Map<String, Effective> out = new HashMap<>();
        try {
            for (XpPredefinedAlertSetting s : settings.findByCloudAccountId(accountId)) {
                out.put(s.getConditionKey(), new Effective(s.isEnabled(), s.getThreshold(), s.isEmail(), ownRecipients(s)));
            }
        } catch (RuntimeException e) {
            return Map.of();
        }
        return out;
    }

    public static Effective of(Map<String, Effective> effective, String key) {
        return effective.getOrDefault(key, PredefinedAlertCatalog.defaultEnabled(key) ? Effective.DEFAULT : Effective.DEFAULT_OFF);
    }

    private XpPredefinedAlert view(long accountId, PredefinedAlertCatalog.Definition d, XpPredefinedAlertSetting s) {
        PredefinedAlertCatalog.Threshold t = catalog.threshold(d.key()).orElse(null);
        Double threshold = t == null ? null : s != null && s.getThreshold() != null ? s.getThreshold() : t.defaultValue();
        XpEmailRecipients own = ownRecipients(s);
        boolean defaultEnabled = PredefinedAlertCatalog.defaultEnabled(d.key());
        boolean customized = s != null && (s.isEnabled() != defaultEnabled || !s.isEmail() || s.getThreshold() != null || own != null);
        return new XpPredefinedAlert(accountId, d.key(), d.title(), catalog.description(d, threshold), d.severity(),
                s == null ? defaultEnabled : s.isEnabled(), s == null || s.isEmail(), threshold, t == null ? null : t.defaultValue(),
                t == null ? null : t.unit(), t == null ? null : t.min(), t == null ? null : t.max(), customized, own, defaultEnabled);
    }

    private XpEmailRecipients ownRecipients(XpPredefinedAlertSetting s) {
        return s == null || recipients == null ? null : recipients.read(s.getEmailRecipientsEnc());
    }

    private PredefinedAlertCatalog.Definition definition(String key) {
        return catalog.everyDefinition().stream().filter(x -> x.key().equals(key)).findFirst()
                .orElseThrow(XamPulseException::notFound);
    }

    private Map<String, XpPredefinedAlertSetting> byKey(Long accountId) {
        Map<String, XpPredefinedAlertSetting> out = new HashMap<>();
        settings.findByCloudAccountId(accountId).forEach(s -> out.put(s.getConditionKey(), s));
        return out;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
