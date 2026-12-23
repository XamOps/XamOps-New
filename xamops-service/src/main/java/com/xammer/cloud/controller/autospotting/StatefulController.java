package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.AwsGroupFacts;
import com.xammer.cloud.service.autospotting.aws.AwsGroupStatusReader;
import com.xammer.cloud.service.autospotting.aws.AwsViewSource;
import com.xammer.cloud.service.autospotting.aws.stateful.AwsStatefulEligibility;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulEligibilityService;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulOptInService;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization;
import com.xammer.cloud.service.autospotting.spi.EligibilityResult.Check;
import com.xammer.cloud.service.autospotting.spi.EvalMode;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The stateful data preservation API of one AWS group (stateful design 7.3, PD-17): read the status and the
 * checklist findings, record the customer's declaration with its acknowledgements (or "this group is stateless"),
 * clear a declaration that installed nothing, and ask for {@code STATEFUL_DISABLE}. The declaration is the only
 * place the opt-in lives (no account-level setting). Every call resolves the account through
 * {@link CloudAccountAccessService#requireAccess} first, then authorizes the write like an ENABLE confirm.
 * Nothing here calls a cloud mutation: the hooks and the tag are installed by the ENABLE program.
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class StatefulController {

    private final CloudAccountAccessService accountAccess;
    private final AutoSpottingAuthorization authorization;
    private final SpotGroupRepository groups;
    private final StatefulStore store;
    private final StatefulProperties props;
    private final StatefulOptInService optIn;
    private final StatefulEligibilityService eligibility;
    private final AwsViewSource views;
    private final AwsGroupStatusReader statusReader;

    public StatefulController(CloudAccountAccessService accountAccess, AutoSpottingAuthorization authorization,
                              SpotGroupRepository groups, StatefulStore store, StatefulProperties props,
                              StatefulOptInService optIn, StatefulEligibilityService eligibility, AwsViewSource views,
                              AwsGroupStatusReader statusReader) {
        this.accountAccess = accountAccess;
        this.authorization = authorization;
        this.groups = groups;
        this.store = store;
        this.props = props;
        this.optIn = optIn;
        this.eligibility = eligibility;
        this.views = views;
        this.statusReader = statusReader;
    }

    /** The declaration body. */
    public record DeclarationBody(boolean declared, boolean statelessAcknowledged, boolean dataOnInstanceStore,
                                  List<String> acknowledgements, List<SlotBody> slots) {
        public record SlotBody(String name, List<String> volumeIds) {
        }
    }

    public record CheckDto(String id, String code, String text) {
    }

    public record SlotDto(String name, String az, String state, String owner, List<String> volumeIds, String mountPath,
                          long generation, Instant availableSince) {
    }

    public record HandoffDto(UUID id, String trigger, String status, String decision, String decisionRow,
                             String donor, String recipient, String errorCode, Instant createdAt, Instant finishedAt) {
    }

    public record StatefulDto(boolean featureEnabled, boolean accountAllowed, String state, List<String> acknowledgements,
                              List<String> requiredAcknowledgements, List<String> missingAcknowledgements,
                              List<CheckDto> blockers, List<CheckDto> warnings, List<SlotDto> slots,
                              List<HandoffDto> handoffs, int maxSlots, int maxVolumesPerSlot, String documentName,
                              double heldHours30d) {
    }

    @GetMapping("/accounts/{accountId}/groups/{groupId}/stateful")
    public ResponseEntity<StatefulDto> status(@PathVariable Long accountId, @PathVariable UUID groupId,
                                              @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccess.requireAccess(user, accountId);
        SpotGroup group = load(account, groupId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(describe(account, group));
    }

    @PutMapping("/accounts/{accountId}/groups/{groupId}/stateful")
    public ResponseEntity<StatefulDto> declare(@PathVariable Long accountId, @PathVariable UUID groupId,
                                               @RequestBody DeclarationBody body,
                                               @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccess.requireAccess(user, accountId);
        SpotGroup group = load(account, groupId);
        var decision = authorization.authorizeConfirm(user, account, OperationKind.ENABLE, "stateful declaration");
        if (!decision.allowed()) {
            throw new AutoSpottingApiException(decision.denyStatus(), decision.denyCode(), decision.denyDetail());
        }
        optIn.declare(account, group, new StatefulOptInService.Declaration(body.declared(), body.statelessAcknowledged(),
                body.dataOnInstanceStore(), body.acknowledgements(),
                body.slots() == null ? null : body.slots().stream()
                        .map(s -> new StatefulOptInService.Declaration.Slot(s.name(), s.volumeIds())).toList()),
                decision.actor(), actorName(user));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(describe(account, group));
    }

    @DeleteMapping("/accounts/{accountId}/groups/{groupId}/stateful")
    public ResponseEntity<StatefulDto> clear(@PathVariable Long accountId, @PathVariable UUID groupId,
                                             @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccess.requireAccess(user, accountId);
        SpotGroup group = load(account, groupId);
        var decision = authorization.authorizeConfirm(user, account, OperationKind.ENABLE, "stateful declaration cleared");
        if (!decision.allowed()) {
            throw new AutoSpottingApiException(decision.denyStatus(), decision.denyCode(), decision.denyDetail());
        }
        optIn.clear(account, group, decision.actor());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(describe(account, group));
    }

    @PostMapping("/accounts/{accountId}/groups/{groupId}/stateful/disable")
    public ResponseEntity<StatefulDto> disable(@PathVariable Long accountId, @PathVariable UUID groupId,
                                               @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = accountAccess.requireAccess(user, accountId);
        SpotGroup group = load(account, groupId);
        var decision = authorization.authorizeConfirm(user, account, OperationKind.REVERT, "stateful disable");
        if (!decision.allowed()) {
            throw new AutoSpottingApiException(decision.denyStatus(), decision.denyCode(), decision.denyDetail());
        }
        optIn.requestDisable(account, group, decision.actor());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(describe(account, group));
    }

    private SpotGroup load(CloudAccount account, UUID groupId) {
        if (account.getProvider() != null && !"AWS".equalsIgnoreCase(account.getProvider())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_PROVIDER_NOT_READY",
                    "Stateful data preservation applies to AWS accounts only.");
        }
        if (!props.enabled()) {
            throw new AutoSpottingApiException(HttpStatus.NOT_FOUND, "AS_STATEFUL_NOT_ENABLED", "Not available.");
        }
        return groups.findById(groupId)
                .filter(g -> account.getId() != null && account.getId().equals(g.getCloudAccountId()))
                .orElseThrow(() -> new AutoSpottingApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Group not found."));
    }

    private StatefulDto describe(CloudAccount account, SpotGroup group) {
        OptIn row = store.optIn(group.getId()).orElse(null);
        AwsStatefulEligibility.Findings findings = AwsStatefulEligibility.Findings.none();
        try {
            String[] parts = group.getGroupKey().split("/", 2);
            var view = views.view(account, parts[0]);
            var raw = statusReader.describeGroup(view, parts[1]);
            if (raw.isPresent()) {
                findings = eligibility.evaluate(account, AwsGroupFacts.from(parts[0], raw.get()), EvalMode.PLAN);
            }
        } catch (RuntimeException e) {
            findings = AwsStatefulEligibility.Findings.none();
        }
        List<String> acks = List.of();
        if (row != null) {
            try {
                var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(row.ackJson());
                List<String> tmp = new java.util.ArrayList<>();
                node.path("acknowledgements").forEach(n -> tmp.add(n.asText()));
                acks = tmp;
            } catch (Exception ignored) {
                acks = List.of();
            }
        }
        List<SlotDto> slots = store.slots(group.getId()).stream().map(StatefulController::dto).toList();
        List<HandoffDto> handoffs = store.recentHandoffs(group.getId(), 20).stream().map(StatefulController::dto).toList();
        return new StatefulDto(props.enabled(), props.accountAllowed(account.getId()), row == null ? "NONE" : row.state().name(),
                acks, findings.requiredAcks(), findings.missingAcks(), findings.blockers().stream().map(StatefulController::dto).toList(),
                findings.warnings().stream().map(StatefulController::dto).toList(), slots, handoffs, props.maxSlotsPerGroup(),
                props.maxVolumesPerSlot(), account.getAsStatefulDocumentName(), heldHours(group));
    }

    /** The hours new instances were held for a data move in the last 30 days: part of the cost view (PD-09). */
    private double heldHours(SpotGroup group) {
        try {
            Instant now = Instant.now();
            return Math.round(store.heldSeconds(group.getId(), now.minus(java.time.Duration.ofDays(30)), now) / 36.0) / 100.0;
        } catch (RuntimeException e) {
            return 0.0;
        }
    }

    private static CheckDto dto(Check c) {
        return new CheckDto(c.id(), c.code(), c.text());
    }

    private static SlotDto dto(SlotRow s) {
        return new SlotDto(s.name(), s.az(), s.state().name(), s.ownerInstanceId(), s.volumeIds(), s.mountPath(),
                s.generation(), s.availableSince());
    }

    private static HandoffDto dto(HandoffRow h) {
        return new HandoffDto(h.id(), h.trigger().name(), h.status().name(), h.decision(), h.decisionRow(),
                h.donorInstanceId(), h.recipientInstanceId(), h.errorCode(), h.createdAt(), h.finishedAt());
    }

    private static String actorName(ClientUserDetails user) {
        if (user == null) {
            return "system";
        }
        return user.getUsername() != null ? user.getUsername() : String.valueOf(user.getId());
    }
}
