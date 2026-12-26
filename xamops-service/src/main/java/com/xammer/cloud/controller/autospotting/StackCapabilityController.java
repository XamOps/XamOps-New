package com.xammer.cloud.controller.autospotting;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.StackCapabilityDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.aws.StackCapabilities;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.stack.StackDiagnosisService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
/**
 * {@code GET /accounts/{accountId}/stack-capabilities}: which AutoSpotting capabilities the account's
 * connection stack lacks, for the "Update stack" banner (plan-phase-21.md 21.5, AC-ONB-01). Reads the
 * stored {@code stack_template_version}. A read-write account with none recorded (the manual connect never
 * recorded it) is refreshed from the stack's {@code TemplateVersion} output through the stack diagnosis, at most
 * once per {@link #REFRESH_INTERVAL}; until the stack has been read the answer is "not verified", never "update"
 * (D-23d-03). The account is resolved through {@link CloudAccountAccessService#requireAccess} first.
 */
@RestController
@RequestMapping("/api/autospotting/v2")
public class StackCapabilityController {
    private static final Logger log = LoggerFactory.getLogger(StackCapabilityController.class);
    /** How soon a null version is looked up again, so a stack that can't be read isn't hit on every page load. */
    static final Duration REFRESH_INTERVAL = Duration.ofMinutes(2);
    private final CloudAccountAccessService accountAccessService;
    /** Set by Spring when the stateful feature is present; null in a build or test without it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.xammer.cloud.service.autospotting.aws.stateful.StatefulUsage statefulUsage;
    private final StackDiagnosisService stackDiagnosis;
    public StackCapabilityController(CloudAccountAccessService accountAccessService,
                                     StackDiagnosisService stackDiagnosis) {
        this.accountAccessService = accountAccessService;
        this.stackDiagnosis = stackDiagnosis;
    }
    private com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver identityResolver;
    private com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService connectionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIdentityResolver(
            com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver identityResolver) {
        this.identityResolver = identityResolver;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConnectionService(
            com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService connectionService) {
        this.connectionService = connectionService;
    }

    @GetMapping("/accounts/{accountId}/stack-capabilities")
    public ResponseEntity<StackCapabilityDto> capabilities(@PathVariable Long accountId,
                                                           @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accountAccessService.requireAccess(userDetails, accountId);
        if (account.getProvider() != null && !"AWS".equalsIgnoreCase(account.getProvider())) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_PROVIDER_NOT_READY",
                    "AutoSpotting stack capabilities apply to AWS accounts only.");
        }
        if (identityResolver != null && identityResolver.resolve(account).autoSpottingOnly()) {
            // The AutoSpotting-only stack has its own capability table (family "as"); its version is refreshed by
            // the connection service under the same REFRESH_INTERVAL rule.
            if (connectionService != null) {
                connectionService.refreshVersion(account);
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(describeAs(identityResolver.resolve(account).templateVersion()));
        }
        refreshVersionIfUnrecorded(account);
        boolean stateful = statefulUsage != null && statefulUsage.inUse(account.getId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(describe(account, stateful));
    }
    /** Best effort: a failed lookup leaves the version null and the answer "not verified". */
    private void refreshVersionIfUnrecorded(CloudAccount account) {
        if (!isReadWrite(account) || account.getStackTemplateVersion() != null) {
            return;
        }
        Instant checked = account.getStackCheckedAt();
        if (checked != null && checked.isAfter(Instant.now().minus(REFRESH_INTERVAL))) {
            return;
        }
        try {
            stackDiagnosis.diagnose(account);
        } catch (RuntimeException e) {
            log.warn("[stack] version lookup for account {} failed: {}", account.getAwsAccountId(), e.toString());
        }
    }
    private static boolean isReadWrite(CloudAccount account) {
        return account.getAccessType() != null && "read-write".equalsIgnoreCase(account.getAccessType().trim());
    }
    /** The AutoSpotting-only table: a null version is "not verified", never "update" (design 5.10). */
    static StackCapabilityDto describeAs(String version) {
        String latest = com.xammer.cloud.service.autospotting.aws.AsOnlyCapabilities.latestVersion();
        if (version == null) {
            return new StackCapabilityDto(true, null, latest, false, List.of(), StackCapabilityDto.UNVERIFIED);
        }
        List<StackCapabilityDto.Missing> missing =
                com.xammer.cloud.service.autospotting.aws.AsOnlyCapabilities.missingForUpdate(version).stream()
                        .map(c -> new StackCapabilityDto.Missing(c.name(), c.label(), c.requiredForConversion()))
                        .toList();
        return new StackCapabilityDto(true, version, latest, !missing.isEmpty(), missing,
                StackCapabilityDto.RECORDED);
    }

    static StackCapabilityDto describe(CloudAccount account) {
        return describe(account, false);
    }

    /** {@code statefulInUse}: the account has a stateful group, so the optional capability is offered (PD-48). */
    static StackCapabilityDto describe(CloudAccount account, boolean statefulInUse) {
        boolean readWrite = isReadWrite(account);
        String version = account.getStackTemplateVersion();
        String latest = StackCapabilities.latestVersion(statefulInUse);
        if (!readWrite) {
            return new StackCapabilityDto(false, version, latest, false, List.of(), StackCapabilityDto.RECORDED);
        }
        if (version == null && !settledStackWithoutVersion(account)) {
            // The stack hasn't been read (yet): that says nothing about its age, so don't tell the customer to update.
            return new StackCapabilityDto(true, null, latest, false, List.of(), StackCapabilityDto.UNVERIFIED);
        }
        List<StackCapabilityDto.Missing> missing = StackCapabilities.missingForUpdate(version, statefulInUse).stream()
                .map(c -> new StackCapabilityDto.Missing(c.name(), c.label(), c.requiredForConversion())).toList();
        return new StackCapabilityDto(true, version, latest, !missing.isEmpty(), missing,
                version == null ? StackCapabilityDto.LEGACY : StackCapabilityDto.RECORDED);
    }
    /** True when the diagnosis read a settled stack (CREATE/UPDATE_COMPLETE) and found no TemplateVersion output. */
    private static boolean settledStackWithoutVersion(CloudAccount account) {
        String status = account.getStackStatus();
        return status != null && account.getStackCheckedAt() != null
                && (status.equals("CREATE_COMPLETE") || status.equals("UPDATE_COMPLETE"));
    }
}
