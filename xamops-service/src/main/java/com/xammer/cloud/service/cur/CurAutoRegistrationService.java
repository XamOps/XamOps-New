package com.xammer.cloud.service.cur;

import com.xammer.cloud.domain.AwsBillingSource;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.CurSource;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.CurSourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Connects an account to its Cost and Usage Report without anyone having to call the
 * admin API by hand.
 *
 * <h2>Why this exists</h2>
 * Onboarding already asks where cost data should come from, and for "create a report in
 * this account" it sends {@code CurS3Bucket=AUTO} to the CloudFormation stack — which
 * creates a bucket at a name both stacks derive independently. But nothing persisted
 * that choice, so the report existed in S3 with a role able to read it, and XamOps still
 * knew nothing about it. Finishing the setup meant three hand-written API calls, which
 * is not a reasonable thing to ask of the person who already answered the question in
 * the UI.
 *
 * <h2>What it will and will not guess</h2>
 * It reconstructs only the location the XamOps cost reporting stack itself creates:
 * bucket {@code xamops-cur-<accountId>}, prefix {@code cur}, report {@code xamops-cur}.
 * Those are the stack's own defaults, not a hopeful guess — if that report is not there,
 * the manifest read fails and the caller gets the reason.
 *
 * <p>It never guesses for a customer's pre-existing report. Those have arbitrary names,
 * and inventing one would produce a source that validates against nothing and reports $0
 * — the failure this whole feature is built to avoid.
 */
@Service
public class CurAutoRegistrationService {

    private static final Logger logger = LoggerFactory.getLogger(CurAutoRegistrationService.class);

    /** Defaults baked into xamops-cur-report.yml. Keep in step with that template. */
    private static final String CONVENTIONAL_PREFIX = "cur";
    private static final String CONVENTIONAL_REPORT = "xamops-cur";

    /** AWS::CUR::ReportDefinition is only supported here, so the bucket is here too. */
    private static final String CUR_REGION = "us-east-1";

    private final CurSourceRepository curSourceRepository;
    private final CloudAccountRepository cloudAccountRepository;
    private final CurSourceValidationService validationService;
    private final CurCostDataSource curCostDataSource;

    /** How long the scheduled retry leaves a permission-refused account alone; see {@link #isWaitingOnPermission}. */
    @Value("${xamops.cur.auto-register.permission-retry-hours:24}")
    private long permissionRetryHours = 24;

    public CurAutoRegistrationService(CurSourceRepository curSourceRepository,
                                      CloudAccountRepository cloudAccountRepository,
                                      CurSourceValidationService validationService,
                                      CurCostDataSource curCostDataSource) {
        this.curSourceRepository = curSourceRepository;
        this.cloudAccountRepository = cloudAccountRepository;
        this.validationService = validationService;
        this.curCostDataSource = curCostDataSource;
    }

    /**
     * Makes this account's CUR usable, doing whatever is still outstanding.
     *
     * <p>Idempotent and safe to call on every button press: an account already wired up
     * returns its existing source untouched.
     *
     * <p>A failure keeps what it learned. Validation saves the source as FAILED with the
     * reason before this method throws, and {@code noRollbackFor} is what lets that save
     * commit. It used to roll back, which erased the only record of why an account was not
     * reading its report. The 30-minute retry then had nothing to go on and queried Athena
     * again on every pass, each time adding another AccessDenied to the customer's CloudTrail.
     * The retained row is adopted by the next attempt (step 3 below), so no duplicates build up.
     *
     * @return the now-ACTIVE source
     * @throws IllegalStateException with a message naming what could not be completed
     */
    @Transactional(noRollbackFor = IllegalStateException.class)
    public CurSource ensureRegistered(CloudAccount account) {
        String accountId = account.getAwsAccountId();

        // 1. Already wired up and healthy — nothing to do, unless the discovered metadata
        //    is incomplete.
        //
        //    ACTIVE is not the same as fully known. Granularity is probed with a real
        //    query, and that probe swallows its own failure so a transient Athena problem
        //    cannot fail an otherwise good source. The cost is that a source can sit ACTIVE
        //    with timeUnit null — and null means supportsDailyGranularity() is false, so
        //    every daily chart silently routes to Cost Explorer forever. Re-validating here
        //    is what repairs it, rather than waiting for someone to notice the daily charts
        //    never came from the report.
        List<CurSource> active = curSourceRepository.findActiveByAwsAccountId(accountId);
        if (!active.isEmpty()) {
            CurSource source = active.get(0);
            if (source.getTimeUnit() != null) {
                return source;
            }
            logger.info("[CUR] Source {} is ACTIVE but its granularity is unknown — re-validating",
                    source.getId());
            CurSource revalidated = validationService.validate(source, account);
            // A failed re-validation must not take a working source offline: it still
            // answers every query that does not need day buckets.
            return revalidated.isActive() ? revalidated : source;
        }

        // 2. A source is attached but not ACTIVE. Usually it was registered before the
        //    first delivery landed, so validation had no manifest to read. Retry it —
        //    that is the whole reason a FAILED source is worth keeping rather than
        //    deleting.
        CurSource attached = account.getCurSource();
        if (attached != null) {
            logger.info("[CUR] Re-validating {} source {} for account {}",
                    attached.getStatus(), attached.getId(), accountId);
            CurSource revalidated = validationService.validate(attached, account);
            if (!revalidated.isActive()) {
                throw new IllegalStateException("The report for this account could not be read: "
                        + revalidated.getStatusDetail()
                        + (isPermissionDenial(revalidated.getStatusDetail())
                                ? ". The connection role was refused — run Update stack for this account."
                                : ""));
            }
            return revalidated;
        }

        // 3. Nothing attached. Adopt a source already pointing at this account's
        //    conventional bucket before creating another — re-onboarding the same account
        //    must not accumulate duplicate rows for one report.
        String bucket = conventionalBucket(accountId);
        CurSource source = curSourceRepository
                .findByS3BucketAndReportName(bucket, CONVENTIONAL_REPORT)
                .orElseGet(() -> createConventionalSource(account, bucket));

        CurSource validated = validationService.validate(source, account);
        if (!validated.isActive()) {
            String location = "s3://" + bucket + "/" + CONVENTIONAL_PREFIX + "/" + CONVENTIONAL_REPORT;
            if (isPermissionDenial(validated.getStatusDetail())) {
                // Not "no report": validation only reaches Athena after it has listed the bucket
                // and read the manifest. Saying "not found" here sent people looking for a missing
                // report that was being delivered perfectly well.
                throw new IllegalStateException(
                        "The connection role was refused while reading the Cost and Usage Report at "
                        + location + " — " + validated.getStatusDetail()
                        + ". Run Update stack for this account: it sets CurS3Bucket=AUTO, which grants"
                        + " the role read on its own report.");
            }
            throw new IllegalStateException(
                    "No Cost and Usage Report found at " + location + " — " + validated.getStatusDetail()
                    + ". If this account uses a report at a different location, register it"
                    + " explicitly instead.");
        }

        attachToAccount(account, validated);
        return validated;
    }

    /**
     * Whether the scheduled retry should leave this account alone for now: its last attempt
     * was refused by the connection role, recently.
     *
     * <p>A refusal is not something time fixes. The role lacks a permission until its stack
     * changes, so retrying every 30 minutes only re-ran the refused Athena query. Each refusal
     * is an AccessDenied in the customer's CloudTrail, and with several backend instances that
     * meant a steady stream of "unauthorized API call" alarms on the customer's side. Waiting
     * {@code xamops.cur.auto-register.permission-retry-hours} caps that at one a day per
     * account. A successful Update stack clears the wait ({@link #clearPermissionWait}), so the
     * fix is picked up on the next pass rather than a day later.
     *
     * <p>Looks up the conventional source by bucket, not through {@code account.getCurSource()}.
     * The scheduler loads accounts outside a transaction, so that lazy association cannot be
     * read there. The accounts it retries have no source attached anyway, because attaching one
     * is what moves them off Cost Explorer.
     */
    @Transactional(readOnly = true)
    public boolean isWaitingOnPermission(CloudAccount account) {
        LocalDateTime since = LocalDateTime.now().minusHours(permissionRetryHours);
        return conventionalSource(account)
                .filter(source -> isRefusedByPermission(source))
                .filter(source -> source.getLastValidatedAt() != null
                        && source.getLastValidatedAt().isAfter(since))
                .isPresent();
    }

    /**
     * Lets the next scheduled pass retry an account that was waiting on a permission.
     *
     * <p>Called once the connection stack has finished updating, which is the event that can
     * grant the missing permission. It clears the timestamp that starts the wait and keeps the
     * FAILED status and its reason, so the account still reads as "refused" until the retry
     * actually succeeds.
     */
    @Transactional
    public void clearPermissionWait(CloudAccount account) {
        conventionalSource(account)
                .filter(source -> isRefusedByPermission(source) && source.getLastValidatedAt() != null)
                .ifPresent(source -> {
                    source.setLastValidatedAt(null);
                    curSourceRepository.save(source);
                    logger.info("[CUR] Connection stack for {} updated — source {} will be retried on the next pass",
                            account.getAwsAccountId(), source.getId());
                });
    }

    private Optional<CurSource> conventionalSource(CloudAccount account) {
        String accountId = account.getAwsAccountId();
        if (accountId == null || accountId.isBlank()) {
            return Optional.empty();
        }
        return curSourceRepository.findByS3BucketAndReportName(conventionalBucket(accountId), CONVENTIONAL_REPORT);
    }

    private static boolean isRefusedByPermission(CurSource source) {
        return "FAILED".equals(source.getStatus()) && isPermissionDenial(source.getStatusDetail());
    }

    /**
     * Whether a failure reason is AWS refusing the caller, as opposed to the report not being
     * there yet.
     *
     * <p>Matches the refusal wording of every service validation touches: Athena and Glue
     * ("not authorized to perform"), S3 ("Access Denied", including Athena's "Access denied when
     * writing output"), KMS (same wording as Glue), and Lake Formation, which refuses with its
     * own phrase. "No billing period folders" and a missing manifest are deliberately not
     * matched. Those are a report that has not been delivered yet, which time does fix, and
     * listing an empty bucket is allowed, so retrying them raises no alarm.
     */
    static boolean isPermissionDenial(String detail) {
        if (detail == null || detail.isBlank()) {
            return false;
        }
        String d = detail.toLowerCase(java.util.Locale.ROOT);
        return d.contains("not authorized to perform")
                || d.contains("access denied")
                || d.contains("accessdenied")
                || d.contains("lake formation permission");
    }

    private String conventionalBucket(String accountId) {
        return "xamops-cur-" + accountId;
    }

    private CurSource createConventionalSource(CloudAccount account, String bucket) {
        CurSource source = new CurSource();
        source.setName(account.getAccountName() + " (" + account.getAwsAccountId() + ")");
        source.setOwnerAccountId(account.getAwsAccountId());
        // The bucket is in the customer's own account, so it is reached by assuming that
        // account's onboarding role — the same path every other AWS call for it takes.
        source.setXamopsOwned(false);
        source.setS3Bucket(bucket);
        source.setS3Prefix(CONVENTIONAL_PREFIX);
        source.setReportName(CONVENTIONAL_REPORT);
        source.setRegion(CUR_REGION);
        source.setAthenaDatabase("xamops_cur");
        source.setAthenaTable("xamops_cur_" + account.getAwsAccountId());
        // Must match the prefix the CloudFormation role policy grants s3:PutObject on.
        source.setAthenaResultsLocation("s3://" + bucket + "/xamops-athena-results/");
        source.setStatus("PENDING");

        logger.info("[CUR] Auto-registering conventional source for account {} at s3://{}/{}",
                account.getAwsAccountId(), bucket, CONVENTIONAL_PREFIX);
        return curSourceRepository.save(source);
    }

    /**
     * Points the account at the source it was just validated against.
     *
     * <p>The presence check every other assignment runs is skipped deliberately: this
     * source was derived from the account's own id, so it cannot be the wrong payer's
     * report — the mistake that check exists to catch. A brand-new report may also have
     * no rows for the current month yet, and refusing on that would block the very case
     * this method is for.
     */
    private void attachToAccount(CloudAccount account, CurSource source) {
        account.setCurSource(source);
        account.setAwsBillingSource(AwsBillingSource.OWN_CUR);
        cloudAccountRepository.save(account);
        logger.info("✅ [CUR] Account {} now reads from source {}",
                account.getAwsAccountId(), source.getId());
    }

    /** Whether this account has an ACTIVE source right now, without changing anything. */
    public Optional<CurSource> currentSource(String awsAccountId) {
        return curSourceRepository.findActiveByAwsAccountId(awsAccountId).stream().findFirst();
    }
}
