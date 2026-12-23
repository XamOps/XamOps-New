package com.xammer.cloud.service.autospotting.aws.stateful;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptInState;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Records a customer's declaration for a group (stateful design 7.3, PD-02, PD-17): "this group is stateful, with
 * these acknowledgements" or "this group is stateless". A named user confirms it; the row is the opt-in the
 * ENABLE program looks for. It writes the database only, never the cloud: the hooks and the tag are installed by
 * the ENABLE steps, after the plan's eligibility has passed. Conversion stays blocked until pre-checks pass
 * (PD-01), which the eligibility rules enforce at plan and confirm.
 */
@Service
public class StatefulOptInService {

    static final Set<String> KNOWN_ACKS = Set.of("ACK_ROOT_NOT_PRESERVED", "ACK_AZ_BOUND", "ACK_APP_FLUSH", "ACK_WRITE_PAUSE",
            "ACK_XAMOPS_OUTAGE", "ACK_PERMISSIONS", "ACK_APP_NOT_AUTOSTART", "ACK_SLOTS_INTERCHANGEABLE",
            AwsStatefulEligibility.ACK_HEALTH, AwsStatefulEligibility.ACK_INSTANCE_STORE);
    private static final Pattern SLOT_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern VOLUME_ID = Pattern.compile("^vol-[0-9a-f]{8,17}$");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The declaration of the request body. */
    public record Declaration(boolean declared, boolean statelessAcknowledged, boolean dataOnInstanceStore,
                              List<String> acknowledgements, List<Slot> slots) {
        public record Slot(String name, List<String> volumeIds) {
        }
    }

    private final StatefulStore store;
    private final StatefulProperties props;
    private final StatefulAudit audit;
    private final TransactionTemplate tx;
    private final Clock clock = Clock.systemUTC();

    public StatefulOptInService(StatefulStore store, StatefulProperties props, StatefulAudit audit,
                                PlatformTransactionManager transactionManager) {
        this.store = store;
        this.props = props;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Record the declaration. Validation is at the trust boundary (design 9.4): booleans, slot names and volume ids by
     * pattern, counts by the configured limits, acknowledgements from the known set.
     */
    public OptIn declare(CloudAccount account, SpotGroup group, Declaration d, Actor actor, String actorName) {
        if (!props.accountAllowed(account.getId())) {
            throw new AutoSpottingApiException(HttpStatus.FORBIDDEN, "AS_STATEFUL_NOT_AVAILABLE",
                    "Stateful data preservation is not available for this account yet.");
        }
        if (d.declared() == d.statelessAcknowledged()) {
            throw invalid("declared", "Choose exactly one: declare the group stateful, or confirm it is stateless.");
        }
        Optional<OptIn> existing = store.optIn(group.getId());
        if (existing.isPresent() && (existing.get().state() == OptInState.DISABLING)) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_STATEFUL_DISABLING",
                    "The stateful setting of this group is being removed. Try again when it has finished.");
        }
        if (d.statelessAcknowledged() && existing.isPresent() && (existing.get().tagged() || existing.get().hooksInstalled()
                || existing.get().state() == OptInState.ACTIVE)) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_STATEFUL_ACTIVE",
                    "This group is protected now. Revert the group or disable data preservation first.");
        }
        Set<String> acks = new LinkedHashSet<>();
        for (String a : d.acknowledgements() == null ? List.<String>of() : d.acknowledgements()) {
            if (!KNOWN_ACKS.contains(a)) {
                throw invalid("acknowledgements", "Unknown acknowledgement " + a + ".");
            }
            acks.add(a);
        }
        ObjectNode node = JSON.createObjectNode();
        ArrayNode ackArray = node.putArray("acknowledgements");
        acks.forEach(ackArray::add);
        node.put("statelessAcknowledged", d.statelessAcknowledged());
        node.put("dataOnInstanceStore", d.dataOnInstanceStore());
        String doc = account.getAsStatefulDocumentName();
        node.put("documentName", doc == null || doc.isBlank() ? props.documentNamePrefix() : doc);
        ArrayNode slots = node.putArray("declaredSlots");
        if (d.slots() != null) {
            if (d.slots().size() > props.maxSlotsPerGroup()) {
                throw invalid("slots", "A group can have at most " + props.maxSlotsPerGroup() + " slots.");
            }
            for (Declaration.Slot s : d.slots()) {
                if (s.name() == null || !SLOT_NAME.matcher(s.name()).matches()) {
                    throw invalid("slots.name", "A slot name must match " + SLOT_NAME.pattern() + ".");
                }
                if (s.volumeIds() == null || s.volumeIds().isEmpty() || s.volumeIds().size() > props.maxVolumesPerSlot()) {
                    throw invalid("slots.volumeIds", "A slot has 1 to " + props.maxVolumesPerSlot() + " volume(s).");
                }
                ObjectNode sn = slots.addObject();
                sn.put("name", s.name());
                ArrayNode ids = sn.putArray("volumeIds");
                for (String v : s.volumeIds()) {
                    if (v == null || !VOLUME_ID.matcher(v).matches()) {
                        throw invalid("slots.volumeIds", "Invalid volume id.");
                    }
                    ids.add(v);
                }
            }
        }
        OptInState state = d.statelessAcknowledged() ? OptInState.STATELESS
                : existing.map(OptIn::state).filter(s -> s == OptInState.ACTIVE).orElse(OptInState.DECLARED);
        Instant now = clock.instant();
        tx.executeWithoutResult(st -> {
            store.upsertOptIn(group.getId(), account.getId(), actorName, node.toString(), state, now);
            audit.write("STATEFUL_OPTIN", "OK", null, null, account.getId(), group.getId(), group.getGroupKey(), actor, null,
                    "{\"declared\":" + d.declared() + ",\"stateless\":" + d.statelessAcknowledged() + "}");
        });
        return store.optIn(group.getId()).orElseThrow();
    }

    /** Remove a declaration that has installed nothing. A protected group is reverted or disabled instead. */
    public void clear(CloudAccount account, SpotGroup group, Actor actor) {
        OptIn row = store.optIn(group.getId()).orElse(null);
        if (row == null) {
            return;
        }
        if (row.tagged() || row.hooksInstalled() || row.state() == OptInState.ACTIVE) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_STATEFUL_ACTIVE",
                    "This group is protected now. Revert the group or disable data preservation first.");
        }
        tx.executeWithoutResult(st -> {
            store.deleteOptIn(group.getId());
            audit.write("STATEFUL_OPTOUT", "OK", null, null, account.getId(), group.getId(), group.getGroupKey(), actor, null, null);
        });
    }

    /**
     * Ask for the removal of data preservation on a group that stays on Spot (PD-47, {@code STATEFUL_DISABLE}):
     * the opt-in becomes DISABLING, which is the recorded intent; the reconciler's {@link StatefulDisabler} then
     * removes the hooks and the tag in the defined order and deletes the rows.
     */
    public void requestDisable(CloudAccount account, SpotGroup group, Actor actor) {
        OptIn row = store.optIn(group.getId()).orElseThrow(() -> new AutoSpottingApiException(HttpStatus.NOT_FOUND,
                "NOT_FOUND", "This group has no stateful setting."));
        if (row.state() == OptInState.DISABLING) {
            return;
        }
        tx.executeWithoutResult(st -> {
            store.setOptInState(group.getId(), OptInState.DISABLING);
            audit.write("STATEFUL_OPTOUT", "OK", null, null, account.getId(), group.getId(), group.getGroupKey(), actor, null,
                    "{\"mode\":\"STATEFUL_DISABLE\"}");
        });
    }

    private static AutoSpottingApiException invalid(String field, String message) {
        return new AutoSpottingApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", message + " (" + field + ")");
    }
}
