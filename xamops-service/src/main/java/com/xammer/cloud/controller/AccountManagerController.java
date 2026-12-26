package com.xammer.cloud.controller;

import com.xammer.cloud.config.multitenancy.ImpersonationContext;
import com.xammer.cloud.config.multitenancy.TenantContext;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.domain.UserCloudAccountAccess;
import com.xammer.cloud.dto.*;
import com.xammer.cloud.event.CloudAccountConnectedEvent;
import com.xammer.cloud.repository.ClientRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.stack.CurStackService;
import com.xammer.cloud.service.stack.StackDiagnosisService;
import com.xammer.cloud.service.stack.StackSequenceService;
import com.xammer.cloud.service.stack.StackUpdateService;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.AwsAccountService;
import com.xammer.cloud.service.MasterDatabaseService;
import com.xammer.cloud.service.gcp.GcpDataService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import com.xammer.cloud.dto.azure.AzureAccountRequestDto;
import org.springframework.http.HttpStatus;
import com.xammer.cloud.service.azure.AzureCostManagementService;

@RestController
@RequestMapping("/api/xamops/account-manager")
public class AccountManagerController {

    private static final Logger logger = LoggerFactory.getLogger(AccountManagerController.class);

    @Autowired
    private AwsAccountService awsAccountService;

    @Autowired
    private GcpDataService gcpDataService;

    @Autowired
    private CloudAccountRepository cloudAccountRepository;

    @Autowired
    private StackDiagnosisService stackDiagnosisService;

    @Autowired
    private StackUpdateService stackUpdateService;

    @Autowired
    private StackSequenceService stackSequenceService;

    @Autowired
    private CurStackService curStackService;
    /** The only way this controller learns about AutoSpotting-only connections (never the repository). */
    @Autowired(required = false)
    private com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService asConnectionService;

    /**
     * Where xamops-stack-updater.yml is published, for the one-click grant offered to an account
     * connected before onboarding carried the updater role itself.
     */
    @org.springframework.beans.factory.annotation.Value(
            "${cloudformation.template.s3.updater.url:https://xamopscftemplate.s3.ap-south-1.amazonaws.com/xamops-stack-updater.yml}")
    private String updaterTemplateUrl;

    /** Named so the updater stack falls inside the XamOps-* scope the grant itself uses. */
    private static final String UPDATER_STACK_NAME = "XamOps-StackUpdater";

    @Autowired
    private ClientRepository clientRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserCloudAccountAccessRepository userCloudAccountAccessRepository;

    @Autowired
    private AzureCostManagementService azureCostService;

    @Autowired
    private com.xammer.cloud.service.azure.AzureClientProvider azureClientProvider;

    @Autowired
    private com.xammer.cloud.security.CloudAccountAccessService cloudAccountAccessService;

    @Autowired
    private MasterDatabaseService masterDatabaseService;

    /** Announces a newly connected subscription so the onboarding WAR report can run. */
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @PostMapping("/generate-stack-url")
    public ResponseEntity<Map<String, String>> generateStackUrl(@RequestBody AccountCreationRequestDto request,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        Long clientId = userDetails.getClientId();
        try {
            Map<String, Object> result = awsAccountService.generateCloudFormationUrl(request.getAccountName(),
                    request.getAwsAccountId(), request.getAccessType(), clientId, request.getCurS3Bucket(),
                    request.getAwsBillingSource());
            Map<String, String> stackDetails = new HashMap<>();
            stackDetails.put("url", result.get("url").toString());
            stackDetails.put("externalId", result.get("externalId").toString());
            stackDetails.put("eventBridgeEnabled", result.get("eventBridgeEnabled").toString());
            stackDetails.put("roleName", result.get("roleName").toString());
            // No CUR launch URL: the CUR stack (us-east-1) is created by XamOps automatically
            // once the connection stack completes.
            return ResponseEntity.ok(stackDetails);
        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Could not generate CloudFormation URL", "message", e.getMessage()));
        }
    }

    /**
     * What it takes to bring an already-connected account onto the current template.
     *
     * <p>Returns instructions rather than a link because CloudFormation quick-create links
     * cannot update an existing stack — see
     * {@link com.xammer.cloud.service.AwsAccountService#generateStackUpdateGuide}. Nothing
     * is written and no ExternalId is re-issued.
     */
    @PostMapping("/accounts/{id}/upgrade-stack-url")
    public ResponseEntity<?> generateStackUpdateGuide(@PathVariable Long id,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        try {
            CloudAccount account = cloudAccountRepository.findById(id)
                    .orElseThrow(() -> new IllegalArgumentException("Account not found: " + id));

            // The guide names a role and a stack in a specific AWS account; handing one to
            // the wrong tenant would walk them through changing somebody else's connection.
            if (account.getClient() == null
                    || !account.getClient().getId().equals(userDetails.getClientId())) {
                return ResponseEntity.status(403).body(Map.of("error", "Account does not belong to this client"));
            }
            if (!"AWS".equalsIgnoreCase(account.getProvider())) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Only AWS accounts have a CloudFormation stack to update"));
            }

            return ResponseEntity.ok(awsAccountService.generateStackUpdateGuide(account));
        } catch (IllegalStateException e) {
            // No template configured for this environment — not the caller's fault.
            return ResponseEntity.status(503).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Could not prepare the update guide",
                            "message", String.valueOf(e.getMessage())));
        }
    }

    @PostMapping("/eventbridge-callback")
    public ResponseEntity<?> eventBridgeCallback(@RequestBody Map<String, String> payload) {
        String externalId = payload.get("externalId");
        String awsAccountId = payload.get("awsAccountId");
        String roleArn = payload.get("roleArn");
        if (externalId == null || awsAccountId == null || roleArn == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Missing required fields: externalId, awsAccountId, roleArn"));
        }
        // Optional: only templates from this release onward send it. An older stack connects
        // exactly as before and has its id discovered later from the role it created.
        String stackId = payload.get("stackId");
        try {
            CloudAccount connected = awsAccountService.connectViaCallback(externalId, awsAccountId, roleArn, stackId);
            // The endpoint is public: a templateVersion in the payload is never stored or trusted. The version is
            // only what the stack's TemplateVersion output says when read with the connected role.
            recordStackVersion(connected);
            logger.info("EventBridge callback succeeded for externalId={}", externalId);
            return ResponseEntity.ok(Map.of("message", "Account connected successfully"));
        } catch (Exception e) {
            logger.error("EventBridge callback failed for externalId={}: {}", externalId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * What updating this account's stack would change, without changing anything.
     *
     * <p>Builds a change set and describes it. A stack that already matches comes back with
     * {@code noChanges}, which is a success — not an error — because once a fleet has been
     * swept it is the commonest answer.
     */
    @PostMapping("/stack-update/{accountId}/preview")
    public ResponseEntity<?> previewStackUpdate(@PathVariable String accountId) {
        return withAwsAccount(accountId, account ->
                ResponseEntity.ok(stackUpdateService.preview(account)));
    }

    /**
     * Starts the sequenced connection→CUR stack update produced by the preview.
     *
     * <p>Takes the change set id rather than recomputing, so what executes is exactly what
     * was shown. Returns 202 immediately; the work runs on a background worker and the modal
     * follows it via {@link #stackUpdateProgress}. A stale id fails later on the worker rather
     * than silently applying something else. The CFN-permission grant flow is now driven by the
     * {@code diagnose} pre-flight inside {@link StackSequenceService#start} (which throws
     * NO_CFN_PERMISSION on the request thread), so {@link #withAwsAccount} still routes it through
     * {@link #addGrant}. The new SEQUENCE_IN_PROGRESS / SEQUENCE_CAPACITY verdicts map to 409.
     */
    @PostMapping("/stack-update/{accountId}/execute")
    public ResponseEntity<?> executeStackUpdate(@PathVariable String accountId,
                                                @RequestBody Map<String, String> body) {
        return withAwsAccount(accountId, account ->
                ResponseEntity.accepted().body(stackSequenceService.start(account, body.get("changeSetId"))));
    }

    /**
     * The sequenced two-phase progress of an update as it runs.
     *
     * <p>Keeps the connection stack's flat fields (status, inProgress, failed, events) at the top
     * level and the {@code cur} sub-object, and adds the sequenced view: {@code connectionPhase},
     * {@code connectionMessage}/{@code connectionRemedy}, the CUR phase enum in {@code cur.status}
     * with {@code cur.attempt}, and an overall {@code done} flag that gates the modal's Done
     * button. When no job is in flight (modal opened cold, or server restarted mid-run) the
     * service falls back to a legacy live read.
     */
    @GetMapping("/stack-update/{accountId}/progress")
    public ResponseEntity<?> stackUpdateProgress(@PathVariable String accountId,
                                                 @RequestParam(defaultValue = "25") int limit) {
        return withAwsAccount(accountId, account -> {
            StackSequenceService.SequenceProgress progress =
                    stackSequenceService.progress(account, Math.min(limit, 100));
            return ResponseEntity.ok(progress.toResponseMap());
        });
    }

    /**
     * Whether the one-time stack-updater grant is in place yet.
     *
     * <p>Polled by the Update modal after it shows the grant link, so the moment the customer
     * approves it in AWS the preview runs on its own — the grant becomes a step inside a single
     * press rather than a reason to come back and press Update again. Read-only; the service
     * swallows every error and answers {@code present:false}, so this never 409s on a denial.
     */
    @GetMapping("/stack-update/{accountId}/updater-status")
    public ResponseEntity<?> updaterStatus(@PathVariable String accountId) {
        return withAwsAccount(accountId, account ->
                ResponseEntity.ok(Map.of("present", stackUpdateService.updaterPresent(account))));
    }

    /**
     * Turns a missing-permission refusal into a link that fixes it in one click.
     *
     * <p>Only accounts connected before onboarding embedded the updater role reach this —
     * newer ones carry the permission from their first deploy. For those older accounts the
     * grant cannot come from XamOps: the permission to update a stack lives in the role that
     * stack defines, and no role can widen its own permissions. Someone with access to the
     * account has to approve it once. The link reduces that to reviewing and clicking Create.
     *
     * <p>The role name is filled in rather than left to the template default, because the
     * default is wrong for most environments. The template assumes {@code XamOpsReadOnlyRole};
     * UAT names it {@code XamOpsReadOnlyRole-uat}, and a stack pointed at a role that does not
     * exist fails to create. That exact mistake is what the CLI instructions invited.
     */
    private void addGrant(Map<String, String> body, CloudAccount account, String message) {
        String roleName = connectionRoleName(account, message);
        String region = account.getStackRegion() != null && !account.getStackRegion().isBlank()
                ? account.getStackRegion() : "us-east-1";

        if (roleName == null) {
            // Nothing trustworthy to prefill. Better an honest instruction than a link that
            // creates a stack aimed at the wrong role.
            body.put("remedy", "Deploy xamops-stack-updater.yml once in this account, setting "
                    + "XamOpsRoleName to the name of the XamOps role there. After that this "
                    + "button works on its own.");
            return;
        }

        String grantUrl = String.format(
                "https://console.aws.amazon.com/cloudformation/home?region=%s#/stacks/create/review"
                        + "?templateURL=%s&stackName=%s&param_XamOpsRoleName=%s",
                region,
                java.net.URLEncoder.encode(updaterTemplateUrl, java.nio.charset.StandardCharsets.UTF_8),
                UPDATER_STACK_NAME,
                java.net.URLEncoder.encode(roleName, java.nio.charset.StandardCharsets.UTF_8));

        body.put("grantUrl", grantUrl);
        body.put("grantRoleName", roleName);
        body.put("remedy", "This account was connected before updates could be applied from here, "
                + "so it needs a one-time approval in AWS. Open the link, review, and click Create "
                + "stack — it adds change-set permissions for XamOps stacks only and cannot affect "
                + "the existing connection. Once it finishes (about a minute), run Update Stack "
                + "again. You will not need to do this again for this account.");
    }

    /**
     * The XamOps role in the account, from the stored role ARN or, failing that, the denial.
     *
     * <p>The ARN is preferred because it is what the connection actually uses. The denial is a
     * reliable second source: AWS names the assumed role in every AccessDenied it returns
     * ({@code assumed-role/XamOpsReadOnlyRole-uat/xamops-session-...}).
     */
    private String connectionRoleName(CloudAccount account, String message) {
        String arn = account.getRoleArn();
        if (arn != null && arn.contains(":role/")) {
            String path = arn.substring(arn.indexOf(":role/") + ":role/".length());
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (!name.isBlank()) {
                return name;
            }
        }
        if (message != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("assumed-role/([\\w+=,.@-]+)/").matcher(message);
            if (m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    /** The innermost message — the SDK buries the useful one several wrappers down. */
    private String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
    }

    /**
     * Resolves an AWS account and turns a stack failure into a body the UI can render.
     *
     * <p>409 rather than 500 for a refusal: "this account has no CloudFormation permission"
     * is a state with a remedy, not a server fault, and the client shows the remedy instead
     * of a stack trace.
     */
    private ResponseEntity<?> withAwsAccount(String accountId,
                                             java.util.function.Function<CloudAccount, ResponseEntity<?>> action) {
        List<CloudAccount> accounts = cloudAccountRepository.findByAwsAccountId(accountId);
        if (accounts.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        CloudAccount account = accounts.get(0);
        if (!"AWS".equalsIgnoreCase(account.getProvider())) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Stack updates apply to AWS accounts only"));
        }
        try {
            return action.apply(account);
        } catch (StackUpdateService.StackUpdateException e) {
            Map<String, String> body = new HashMap<>();
            body.put("verdict", e.getVerdict());
            body.put("error", e.getMessage());
            if ("NO_CFN_PERMISSION".equals(e.getVerdict())) {
                addGrant(body, account, e.getMessage());
            } else if (e.getRemedy() != null) {
                body.put("remedy", e.getRemedy());
            }
            return ResponseEntity.status(409).body(body);
        } catch (Exception e) {
            logger.warn("[stack] Update failed for account {}: {}", accountId, e.getMessage(), e);
            String message = rootMessage(e);
            Map<String, String> body = new HashMap<>();

            // A denial is the expected answer for an account whose role predates stack
            // updates, and it has a fix. Reporting it as "could not reach CloudFormation"
            // sends the reader looking for a network problem that does not exist — and
            // hides the one line AWS gave us that names the missing action.
            if (message.contains("AccessDenied") || message.contains("not authorized")) {
                body.put("verdict", "NO_CFN_PERMISSION");
                body.put("error", message);
                addGrant(body, account, message);
                return ResponseEntity.status(409).body(body);
            }

            body.put("error", "CloudFormation rejected the request");
            body.put("detail", message);
            return ResponseEntity.status(502).body(body);
        }
    }

    /**
     * Which CloudFormation stack owns this account's connection, and — when none can be found —
     * why not.
     *
     * <p>Read-only. It answers whether an update could run, never runs one.
     */
    @GetMapping("/stack-status/{accountId}")
    public ResponseEntity<?> stackStatus(@PathVariable String accountId) {
        List<CloudAccount> accounts = cloudAccountRepository.findByAwsAccountId(accountId);
        if (accounts.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        CloudAccount account = accounts.get(0);
        if (!"AWS".equalsIgnoreCase(account.getProvider())) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Stack diagnosis applies to AWS accounts only"));
        }
        return ResponseEntity.ok(stackDiagnosisService.diagnose(account));
    }

    /**
     * D-23d-03: a connect that did not carry the stack's {@code TemplateVersion} (the manual verify-account form, or a
     * callback from a template that doesn't send it) reads it from the stack's outputs now. Best effort: a stack that
     * can't be read yet leaves the version null and the AutoSpotting page refreshes it on load.
     */
    private void recordStackVersion(CloudAccount account) {
        // A stored version is not trusted on a reconnect (the row may be an older stack's).
        if (account == null
                || account.getProvider() != null && !"AWS".equalsIgnoreCase(account.getProvider())
                || !"CONNECTED".equals(account.getStatus())) {
            return;
        }
        try {
            // Clear first: diagnose only writes a version it read, so an unreadable or versionless stack would
            // otherwise keep the previous stack's value.
            account.setStackTemplateVersion(null);
            cloudAccountRepository.save(account);
            stackDiagnosisService.diagnose(account);
        } catch (RuntimeException e) {
            logger.warn("Could not record the stack version for account {}: {}", account.getAwsAccountId(),
                    e.toString());
        }
    }
    @PostMapping("/verify-account")
    public ResponseEntity<?> verifyAccount(@RequestBody VerifyAccountRequest request,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        try {
            CloudAccount verifiedAccount = awsAccountService.verifyAccount(request);
            recordStackVersion(verifiedAccount);
            if (userDetails != null) {
                grantSubUserAccess(userDetails, verifiedAccount);
            }
            return ResponseEntity
                    .ok(Map.of("message", "Account " + verifiedAccount.getAccountName() + " connected successfully!"));
        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Account verification failed", "message", e.getMessage()));
        }
    }

    @GetMapping("/accounts")
    public ResponseEntity<?> getAccounts(@AuthenticationPrincipal ClientUserDetails userDetails,
            Authentication authentication) {

        logger.info("========== GET ACCOUNTS REQUEST ==========");

        if (authentication == null || userDetails == null) {
            logger.error("✗ Authentication object is NULL");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Authentication required"));
        }

        // 1. Force Tenant Context if missing (Fallback Logic)
        String currentTenant = TenantContext.getCurrentTenant();
        if (currentTenant == null || "default".equals(currentTenant)) {
            try {
                String username = userDetails.getUsername();
                logger.warn("⚠ Tenant Context is '{}'. Attempting to resolve tenant for user '{}' via Master DB...",
                        currentTenant, username);

                Optional<GlobalUserDto> globalUser = masterDatabaseService.findGlobalUser(username);
                if (globalUser.isPresent()) {
                    String resolvedTenantId = globalUser.get().getTenantId();
                    logger.info("✓ Resolved Tenant ID: {}. Switching Context now.", resolvedTenantId);
                    TenantContext.setCurrentTenant(resolvedTenantId);
                }
            } catch (Exception e) {
                logger.error("✗ Error during Tenant fallback resolution: {}", e.getMessage());
            }
        }

        // 2. Determine Target Client ID (Handle Impersonation)
        Long targetClientId = userDetails.getClientId();
        Long impersonatedUserId = ImpersonationContext.getImpersonatedUserId();

        if (impersonatedUserId != null) {
            logger.info("ℹ Impersonation Active. Target User ID: {}", impersonatedUserId);
            // Fetch the impersonated user from the CURRENT tenant DB
            Optional<User> impersonatedUserOpt = userRepository.findById(impersonatedUserId);

            if (impersonatedUserOpt.isPresent()) {
                User impersonatedUser = impersonatedUserOpt.get();
                if (impersonatedUser.getClient() != null) {
                    targetClientId = impersonatedUser.getClient().getId();
                    logger.info("✓ Switched Client ID to Impersonated User's Client: {}", targetClientId);
                } else {
                    logger.warn("⚠ Impersonated user found (ID: {}) but has no associated Client.", impersonatedUserId);
                }
            } else {
                logger.warn("⚠ Impersonated User ID {} NOT FOUND in DB. Current Tenant: {}",
                        impersonatedUserId, TenantContext.getCurrentTenant());
                // Fallback: If not found and we are in local, try finding any user by ID
                // regardless of what Hibernate might be doing with TenantContext
                logger.warn("⚠ Fallback: Attempting to find user by ID directly...");
            }
        }

        logger.info("✓ Active Tenant Context: {}", TenantContext.getCurrentTenant());
        logger.info("Fetching accounts for Client ID: {}", targetClientId);

        // 3. Fetch Accounts
        boolean isAdmin = userDetails.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(role -> "ROLE_BILLOPS_ADMIN".equals(role) || "ROLE_XAMOPS_ADMIN".equals(role)
                        || "ROLE_SUPER_ADMIN".equals(role));

        List<CloudAccount> accounts;

        // Only fetch ALL if admin AND NOT impersonating.
        // If impersonating, we usually want to see exactly what that user sees.
        if (isAdmin && impersonatedUserId == null) {
            logger.info("User is admin (no impersonation) - fetching all accounts");
            accounts = cloudAccountRepository.findAll();
        } else {
            // Fetch specific accounts for the target client (Self or Impersonated)
            Long userId = userDetails.getId();
            if (impersonatedUserId != null) {
                userId = impersonatedUserId;
            }

            Optional<User> userOpt = userRepository.findById(userId);
            List<Long> accessibleAccountIds = userCloudAccountAccessRepository.findCloudAccountIdsByUserId(userId);

            if (!accessibleAccountIds.isEmpty()) {
                logger.info("Mapped accounts found for user {} - restricting view to {} accounts", userId,
                        accessibleAccountIds.size());
                accounts = cloudAccountRepository.findAllById(accessibleAccountIds);
            } else if (userOpt.isPresent() && userOpt.get().getCreatedBy() == null) {
                // Primary user with no specific mappings: return all client accounts
                logger.info(
                        "Primary user detected (userId: {}) with no specific mappings - showing all client accounts",
                        userId);
                accounts = cloudAccountRepository.findByClientId(targetClientId);
            } else {
                // Sub-user with no mapped accounts: return empty
                logger.info("Sub-user detected (userId: {}) with no mapped accounts - returning empty list", userId);
                accounts = new ArrayList<>();
            }
        }

        logger.info("✓ Fetching accounts for Client ID: {} (Tenant: {})", targetClientId,
                TenantContext.getCurrentTenant());
        logger.info("✓ User Roles: {}", userDetails.getAuthorities());

        // ... Fetch Accounts ...

        Map<Long, com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingAccess> asAccess =
                autoSpottingAccessFor(accounts);
        return ResponseEntity.ok(accounts.stream()
                .map(this::mapToAccountDto)
                .peek(dto -> {
                    if ("AWS".equalsIgnoreCase(dto.getProvider())) {
                        dto.setAutoSpottingAccess(accessName(dto, asAccess));
                    }
                })
                .collect(Collectors.toList()));
    }

    @DeleteMapping("/accounts/{id}")
    public ResponseEntity<?> deleteAccount(@PathVariable Long id) {
        Optional<CloudAccount> existing = cloudAccountRepository.findById(id);
        if (existing.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        String accountName = existing.get().getAccountName();

        try {
            awsAccountService.deleteAccountById(id);
            return ResponseEntity.ok(Map.of("message", "Account " + accountName + " removed successfully."));
        } catch (com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException e) {
            // PO-21: AutoSpotting still manages groups here. Nothing was deleted; the body names the groups
            // and links to the "Revert all" flow (design-core.md section 7.5).
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "code", com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException.CODE,
                    "message", e.getMessage(),
                    "groups", e.getGroups(),
                    "revertAllPath", e.getRevertAllPath()));
        } catch (DataIntegrityViolationException e) {
            // A dependent table we do not clean up yet. Surface the table/constraint the
            // database named so the gap is diagnosable instead of an opaque failure.
            String detail = rootCauseMessage(e);
            logger.error("Deletion of account {} ({}) hit an unhandled foreign key: {}", id, accountName, detail);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Cannot delete " + accountName
                            + " — it still has linked data in the database. Details: " + detail));
        }
    }

    private String rootCauseMessage(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? t.toString() : message.trim();
    }

    @PostMapping("/add-gcp-account")
    public ResponseEntity<?> addGcpAccount(@RequestBody GcpAccountRequestDto gcpAccountRequestDto,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        Long clientId = userDetails.getClientId();
        Client client = clientRepository.findById(clientId).orElse(null);
        try {
            CloudAccount savedAccount = gcpDataService.createGcpAccount(gcpAccountRequestDto, client);
            grantSubUserAccess(userDetails, savedAccount);
            return ResponseEntity.ok(Map.of("message", "GCP Account added successfully.",
                    "gcpAccessType", String.valueOf(savedAccount.getGcpAccessType())));
        } catch (com.xammer.cloud.service.gcp.GcpProjectAlreadyConnectedException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** One query for the page; a failure leaves the chip off rather than failing the list. */
    private Map<Long, com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingAccess> autoSpottingAccessFor(
            List<CloudAccount> accounts) {
        if (asConnectionService == null) {
            return Map.of();
        }
        try {
            List<Long> ids = accounts.stream().filter(a -> "AWS".equalsIgnoreCase(a.getProvider()))
                    .map(CloudAccount::getId).toList();
            return asConnectionService.accessByAccountIds(ids);
        } catch (RuntimeException e) {
            logger.warn("AutoSpotting access chips unavailable ({})", e.getClass().getSimpleName());
            return Map.of();
        }
    }
    private static String accessName(AccountDto dto,
            Map<Long, com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingAccess> asAccess) {
        if (dto.getAccess() != null && "read-write".equalsIgnoreCase(dto.getAccess().trim())) {
            return com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingAccess.FULL.name();
        }
        return asAccess.getOrDefault(dto.getDbId(),
                com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingAccess.READ_ONLY).name();
    }
    private AccountDto mapToAccountDto(CloudAccount account) {
        String connectionType;
        String accountIdentifier;

        switch (account.getProvider()) {
            case "AWS":
                connectionType = "Cross-account role";
                accountIdentifier = account.getAwsAccountId();
                break;
            case "GCP":
                connectionType = "Workload Identity Federation";
                accountIdentifier = account.getGcpProjectId();
                break;
            case "Azure":
                connectionType = "Service Principal";
                accountIdentifier = account.getAzureSubscriptionId();
                break;
            default:
                connectionType = "Unknown";
                accountIdentifier = "N/A";
                break;
        }
        AccountDto dto = new AccountDto(
                account.getId(),
                account.getAccountName(),
                accountIdentifier,
                account.getAccessType(),
                connectionType,
                account.getStatus(),
                account.getRoleArn(),
                account.getExternalId(),
                account.getProvider());
        dto.setBillingExportTable(account.getBillingExportTable());
        dto.setCspManaged(account.isCspManaged());
        dto.setBillingSource(account.resolveBillingSource().name());
        dto.setBillingDataAvailable(account.getBillingDataAvailable());
        dto.setGcpAccessType(account.getGcpAccessType());
        // Per provider, so the Accounts page can say whether each connection reports spend.
        String provider = account.getProvider();
        if ("AWS".equalsIgnoreCase(provider)) {
            dto.setAwsBillingSource(account.resolveAwsBillingSource().name());
            dto.setStackName(account.getStackName());
            dto.setStackRegion(account.getStackRegion());
            dto.setStackStatus(account.getStackStatus());
            dto.setStackCheckedAt(account.getStackCheckedAt() == null ? null : account.getStackCheckedAt().toString());
        } else if ("Azure".equalsIgnoreCase(provider)) {
            dto.setAzureTenantId(account.getAzureTenantId());
            // The same signal the Azure dashboard uses: the container is only set once
            // setupCostExports succeeded.
            String container = account.getAzureBillingContainer();
            dto.setAzureCostExportConfigured(container != null && !container.isBlank());
        } else if ("GCP".equalsIgnoreCase(provider)) {
            dto.setGcpServiceAccountEmail(account.getGcpServiceAccountEmail());
            dto.setGcpAuthMode(account.getGcpAuthMode());
        }
        return dto;
    }

    /**
     * Adds or Updates an Azure account based on Subscription ID.
     * Handles upsert logic: inserts if new, updates if existing.
     */
    @PostMapping("/azure")
    public ResponseEntity<?> addAzureAccount(@RequestBody AzureAccountRequestDto request,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        Long clientId = userDetails.getClientId();

        try {
            Client client = clientRepository.findById(clientId)
                    .orElseThrow(() -> new RuntimeException("Client not found for ID: " + clientId));

            // Check if account already exists by Subscription ID
            Optional<CloudAccount> existingAccountOpt = cloudAccountRepository
                    .findByAzureSubscriptionId(request.getSubscriptionId());

            // The lookup is by subscription id across all clients, so without this check anyone
            // submitting a subscription id already connected elsewhere replaced that
            // organization's credentials and account name.
            if (existingAccountOpt.isPresent()
                    && !cloudAccountAccessService.canAccess(userDetails, existingAccountOpt.get())) {
                logger.warn("Refusing Azure account update: subscription {} belongs to another organization",
                        request.getSubscriptionId());
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body("This Azure subscription is already connected to XamOps under an account "
                                + "you do not have access to.");
            }

            // Check the credentials before saving them, as the AWS flow verifies its role. A
            // mistyped secret used to be stored as CONNECTED, and every Azure page then failed
            // or showed empty data with no indication why.
            String credentialProblem = azureCredentialProblem(request);
            if (credentialProblem != null) {
                logger.warn("Azure credential check failed for subscription {}: {}",
                        request.getSubscriptionId(), credentialProblem);
                return ResponseEntity.badRequest()
                        .body("Azure rejected these credentials. Check the tenant ID, client ID and client "
                                + "secret. Details: " + credentialProblem);
            }

            boolean isNewAccount = existingAccountOpt.isEmpty();
            CloudAccount account;
            if (existingAccountOpt.isPresent()) {
                // UPDATE existing account
                account = existingAccountOpt.get();
                logger.info("Updating existing Azure account: {}", account.getAccountName());

                account.setAccountName(request.getAccountName());
                account.setAzureTenantId(request.getTenantId());
                // Subscription ID doesn't change as it is the lookup key
                account.setAzureClientId(request.getClientId());
                account.setAzureClientSecret(request.getClientSecret());
                account.setAccessType(request.getAccess());
                account.setExternalId(request.getPrincipalId());
                account.setStatus("CONNECTED"); // Re-enable status to CONNECTED
            } else {
                // INSERT new account
                logger.info("Creating new Azure account: {}", request.getAccountName());

                account = new CloudAccount();
                account.setAccountName(request.getAccountName());
                account.setProvider("Azure");
                account.setAzureTenantId(request.getTenantId());
                account.setAzureSubscriptionId(request.getSubscriptionId());
                account.setAzureClientId(request.getClientId());
                account.setAzureClientSecret(request.getClientSecret());
                account.setStatus("CONNECTED");
                account.setClient(client);
                account.setAccessType(request.getAccess());
                account.setExternalId(request.getPrincipalId());
            }

            // Save to DB (Insert or Update)
            CloudAccount savedAccount = cloudAccountRepository.save(account);
            // The Azure client and credential are cached per subscription. Without dropping them,
            // updated credentials took effect only after a restart, so re-connecting with a
            // corrected secret appeared not to work.
            azureClientProvider.evict(savedAccount.getAzureSubscriptionId());
            if (isNewAccount) {
                grantSubUserAccess(userDetails, savedAccount);
                // Only on a first connection. Re-saving credentials for a subscription the
                // tenant already onboarded is not an onboarding, and should not re-send the
                // "your first security review" email.
                try {
                    eventPublisher.publishEvent(new CloudAccountConnectedEvent(
                            savedAccount.getId(), "Azure", false));
                } catch (Exception e) {
                    logger.warn("Could not publish connected event for Azure account {}: {}",
                            savedAccount.getId(), e.getMessage());
                }
            }

            // Logic to skip export setup based on account type is REMOVED.
            // We now rely on try-catch fallback below.

            try {
                // Attempt to setup or update cost exports
                Map<String, String> exportConfig = azureCostService.setupCostExports(savedAccount, request);
                savedAccount.setAzureBillingContainer(exportConfig.get("containerName"));
                savedAccount.setAzureBillingDirectory(exportConfig.get("directoryName"));
                CloudAccount finalAccount = cloudAccountRepository.save(savedAccount);
                return ResponseEntity.ok(finalAccount);

            } catch (Exception e) {
                logger.error("Azure account {} saved/updated, but cost export setup failed: {}", savedAccount.getId(),
                        e.getMessage());
                // The account is still saved on purpose — a bad billing parameter should not cost the
                // customer their credentials. But the connection was reported as a plain success, and
                // without a cost export no spend data ever arrives, so every cost figure for this
                // subscription then reads 0.00 and looks like a subscription that spent nothing.
                //
                // Signalled with response headers rather than by changing the body: the sole consumer
                // reads the CloudAccount shape, and headers are purely additive so no unknown consumer
                // can break on them.
                return ResponseEntity.ok()
                        .header("X-XamOps-Warning", "cost-export-setup-failed")
                        .header("X-XamOps-Warning-Detail",
                                "The Azure account is connected, but the cost export could not be created, "
                                        + "so spend data will not be available. Re-run the connection with a "
                                        + "valid billing resource group and storage account.")
                        .body(savedAccount);
            }

        } catch (Exception e) {
            logger.error("Error adding/updating Azure account", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("An unexpected error occurred while processing the account.");
        }
    }

    /**
     * Requests an ARM token with the submitted service principal.
     *
     * <p>Checks authentication only. Role assignments can take minutes to propagate after the
     * setup script runs, so an RBAC probe here would reject correct credentials.
     *
     * @return null when Azure issued a token, otherwise the reason it did not
     */
    private String azureCredentialProblem(AzureAccountRequestDto request) {
        try {
            com.azure.core.credential.AccessToken token = new com.azure.identity.ClientSecretCredentialBuilder()
                    .tenantId(request.getTenantId())
                    .clientId(request.getClientId())
                    .clientSecret(request.getClientSecret())
                    .build()
                    .getToken(new com.azure.core.credential.TokenRequestContext()
                            .addScopes("https://management.azure.com/.default"))
                    .block(java.time.Duration.ofSeconds(30));
            return token == null ? "Azure returned no access token" : null;
        } catch (Exception e) {
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            int newline = message.indexOf('\n');
            if (newline > 0) {
                message = message.substring(0, newline);
            }
            return message.length() > 300 ? message.substring(0, 300) : message;
        }
    }

    @PutMapping("/accounts/{accountId}/billing-table")
    public ResponseEntity<?> updateBillingTable(@PathVariable Long accountId,
            @RequestBody Map<String, String> payload) {
        String billingExportTable = payload.get("billingExportTable");
        if (billingExportTable == null || billingExportTable.trim().isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "billingExportTable is required in the request body."));
        }

        try {
            gcpDataService.updateBillingTable(accountId, billingExportTable.trim());
            return ResponseEntity.ok()
                    .body(Map.of("message", "Billing export table updated successfully."));
        } catch (Exception e) {
            logger.error("Failed to update billing table for account {}: {}", accountId, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("message", e.getMessage()));
        }
    }

    /**
     * If the requesting user is a sub-user (createdBy != null), create an explicit
     * UserCloudAccountAccess mapping so the newly added account is visible to them.
     */
    private void grantSubUserAccess(ClientUserDetails userDetails, CloudAccount savedAccount) {
        Optional<User> userOpt = userRepository.findById(userDetails.getId());
        if (userOpt.isPresent() && userOpt.get().getCreatedBy() != null) {
            userCloudAccountAccessRepository.save(new UserCloudAccountAccess(userOpt.get(), savedAccount));
            logger.info("Granted sub-user {} access to account {}", userDetails.getId(), savedAccount.getId());
        }
    }
}