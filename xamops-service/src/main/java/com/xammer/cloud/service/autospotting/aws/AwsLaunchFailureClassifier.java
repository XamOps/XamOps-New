package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.service.autospotting.aws.AwsSpotFailureMatcher.FailureClass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons;
import com.xammer.cloud.service.autospotting.spi.LaunchFailureReasons.Bucket;

import java.util.List;
import java.util.Locale;

/**
 * Classifies a failed Auto Scaling launch activity from its status message (design-aws.md §6.2, AC-EVT-03).
 * The table below is versioned; a change bumps {@link #TABLE_VERSION} and adds a recorded-message fixture under
 * {@code src/test/resources/autospotting/aws/activities/} (V-AWS-16 replaces the recorded text with real
 * samples in Phase 23). Each matcher has a stable id the tests and the audit trail can name.
 *
 * <ul>
 *   <li>{@code SPOT_NO_CAPACITY}, {@code SPOT_MAX_PRICE}: Spot-capacity failures.</li>
 *   <li>{@code SPOT_INSUFFICIENT_CAPACITY}: {@code InsufficientInstanceCapacity} <b>together with</b> a Spot
 *       marker. Without the marker it is an On-Demand failure.</li>
 *   <li>{@code SPOT_COUNT_EXCEEDED}, {@code SPOT_VCPU_QUOTA}: Spot quota failures; they do not heal by waiting.</li>
 *   <li>An unknown message is {@code OTHER}, is logged at info, and never triggers fallback. An On-Demand failure,
 *       inside the On-Demand floor or not, is never a Spot failure: it feeds DEGRADED, never FALLBACK.</li>
 * </ul>
 */
public final class AwsLaunchFailureClassifier {
    private static final Logger log = LoggerFactory.getLogger(AwsLaunchFailureClassifier.class);

    /** Version of the matcher table; bump with every change and add a fixture. */
    public static final int TABLE_VERSION = 2;

    /** The matcher ids, one fixture each. */
    public static final List<String> MATCHER_IDS = List.of("SPOT_NO_CAPACITY", "SPOT_MAX_PRICE",
            "SPOT_INSUFFICIENT_CAPACITY", "SPOT_COUNT_EXCEEDED", "SPOT_VCPU_QUOTA", "ON_DEMAND_INSUFFICIENT_CAPACITY",
            "INSUFFICIENT_CAPACITY_TEXT", "CAPACITY_RESERVATION_EMPTY", "INSTANCE_LIMIT_EXCEEDED",
            "REQUESTED_CONFIGURATION_NOT_SUPPORTED", "SECURITY_GROUP_NOT_FOUND", "KEY_PAIR_NOT_FOUND",
            "INSTANCE_TYPE_NOT_IN_ZONE", "INVALID_DEVICE_NAME", "PLACEMENT_GROUP_NOT_ALLOWED", "INSTANCE_UNHEALTHY",
            "EBS_OR_KMS_ACCESS");

    /**
     * The classification, which matcher fired ({@code null} for OTHER and for an empty message), and the stable
     * {@code reasonCode} (see {@link LaunchFailureReasons}) with its {@code bucket}. {@code failureClass} alone drives
     * fallback and DEGRADED; the reason is for the customer's view of the failure.
     */
    public record Result(FailureClass failureClass, String matcherId, String reasonCode, Bucket bucket) {
        Result(FailureClass failureClass, String matcherId, String reasonCode) {
            this(failureClass, matcherId, reasonCode, LaunchFailureReasons.bucketOf(reasonCode));
        }
        public String reasonText() {
            return LaunchFailureReasons.of(reasonCode).text();
        }
        public boolean spot() {
            return AwsSpotFailureMatcher.isSpotFailure(failureClass);
        }

        public boolean quota() {
            return failureClass == FailureClass.SPOT_QUOTA;
        }
    }

    private AwsLaunchFailureClassifier() {
    }

    /** Classify one failed launch. Quota phrases are checked first, because a quota message also says "Spot". */
    public static Result classify(String statusMessage) {
        String m = (statusMessage == null ? "" : statusMessage).toLowerCase(Locale.ROOT);
        if (m.isEmpty()) {
            return new Result(FailureClass.OTHER, null, LaunchFailureReasons.UNKNOWN_REASON);
        }
        boolean spot = m.contains("spot");
        if (m.contains("maxspotinstancecountexceeded") || m.contains("max spot instance count exceeded")) {
            return new Result(FailureClass.SPOT_QUOTA, "SPOT_COUNT_EXCEEDED", "SPOT_INSTANCE_LIMIT_EXCEEDED");
        }
        if (spot && (m.contains("spot instance vcpu") || m.contains("vcpu limit") || m.contains("spot vcpu"))) {
            return new Result(FailureClass.SPOT_QUOTA, "SPOT_VCPU_QUOTA", "VCPU_LIMIT_EXCEEDED");
        }
        if (m.contains("there is no spot capacity available")) {
            return new Result(FailureClass.SPOT_CAPACITY, "SPOT_NO_CAPACITY", "SPOT_NO_CAPACITY");
        }
        if (m.contains("spotmaxpricetoolow") || m.contains("lower than the minimum required spot request")) {
            return new Result(FailureClass.SPOT_CAPACITY, "SPOT_MAX_PRICE", "SPOT_PRICE_TOO_LOW");
        }
        if (m.contains("insufficientinstancecapacity")) {
            return spot ? new Result(FailureClass.SPOT_CAPACITY, "SPOT_INSUFFICIENT_CAPACITY",
                    "INSUFFICIENT_INSTANCE_CAPACITY")
                    : new Result(FailureClass.ON_DEMAND, "ON_DEMAND_INSUFFICIENT_CAPACITY",
                    "INSUFFICIENT_INSTANCE_CAPACITY");
        }
        // The reasons below change what the customer is told, never what the fallback rules do: failureClass stays OTHER.
        if (m.contains("capacity reservation")) {
            return new Result(FailureClass.OTHER, "CAPACITY_RESERVATION_EMPTY", "CAPACITY_RESERVATION_EMPTY");
        }
        if (m.contains("do not have sufficient") || m.contains("insufficient capacity")) {
            return new Result(FailureClass.OTHER, "INSUFFICIENT_CAPACITY_TEXT", "INSUFFICIENT_INSTANCE_CAPACITY");
        }
        if (m.contains("instance limit") || m.contains("instancelimitexceeded") || m.contains("are already running")) {
            return new Result(FailureClass.OTHER, "INSTANCE_LIMIT_EXCEEDED", "INSTANCE_LIMIT_EXCEEDED");
        }
        if (m.contains("requested configuration is currently not supported")) {
            return new Result(FailureClass.OTHER, "REQUESTED_CONFIGURATION_NOT_SUPPORTED",
                    "REQUESTED_CONFIGURATION_NOT_SUPPORTED");
        }
        if (m.contains("security group") && m.contains("does not exist")) {
            return new Result(FailureClass.OTHER, "SECURITY_GROUP_NOT_FOUND", "SECURITY_GROUP_NOT_FOUND");
        }
        if (m.contains("key pair") && m.contains("does not exist")) {
            return new Result(FailureClass.OTHER, "KEY_PAIR_NOT_FOUND", "KEY_PAIR_NOT_FOUND");
        }
        if (m.contains("is not supported in your requested availability zone")) {
            return new Result(FailureClass.OTHER, "INSTANCE_TYPE_NOT_IN_ZONE", "INSTANCE_TYPE_NOT_IN_ZONE");
        }
        if (m.contains("invalid device name")) {
            return new Result(FailureClass.OTHER, "INVALID_DEVICE_NAME", "INVALID_DEVICE_NAME");
        }
        if (m.contains("placement groups may not be used")) {
            return new Result(FailureClass.OTHER, "PLACEMENT_GROUP_NOT_ALLOWED", "PLACEMENT_GROUP_NOT_ALLOWED");
        }
        if (m.contains("became unhealthy while waiting for instance to be in inservice")) {
            return new Result(FailureClass.OTHER, "INSTANCE_UNHEALTHY", "INSTANCE_UNHEALTHY");
        }
        if (m.contains("client.internalerror")) {
            return new Result(FailureClass.OTHER, "EBS_OR_KMS_ACCESS", "EBS_OR_KMS_ACCESS");
        }
        if (log.isInfoEnabled()) {
            // The message is not stored or logged: only that the table did not know it (FR-SEC-06).
            log.info("launch failure not in the matcher table (v{}); counted as OTHER, never a fallback trigger",
                    TABLE_VERSION);
        }
        return new Result(FailureClass.OTHER, null, LaunchFailureReasons.UNKNOWN_REASON);
    }
}
