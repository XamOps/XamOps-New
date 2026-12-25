package com.xammer.cloud.service.autospotting.spi;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The reasons a launch can fail, as stable codes the database stores (never the AWS message, FR-SEC-06), the bucket
 * each belongs to and the plain-English text the page shows. {@code AWS_CAPACITY} is AWS having nothing to give
 * (nothing for the customer to fix); {@code SETUP} is a configuration, permission or quota problem the customer can
 * fix; {@code UNKNOWN} is a message the table does not know.
 */
public final class LaunchFailureReasons {
    public enum Bucket { AWS_CAPACITY, SETUP, UNKNOWN }

    /** The code of a message no matcher knows. */
    public static final String UNKNOWN_REASON = "UNKNOWN_REASON";

    public record Reason(String code, Bucket bucket, String text) {
    }

    private static final Map<String, Reason> REASONS = new LinkedHashMap<>();

    private static void add(String code, Bucket bucket, String text) {
        REASONS.put(code, new Reason(code, bucket, text));
    }

    static {
        add("SPOT_NO_CAPACITY", Bucket.AWS_CAPACITY, "AWS had no Spot capacity for this request");
        add("SPOT_PRICE_TOO_LOW", Bucket.AWS_CAPACITY, "The maximum Spot price is lower than the current Spot price");
        add("INSUFFICIENT_INSTANCE_CAPACITY", Bucket.AWS_CAPACITY, "AWS had no capacity of this instance type in the zone");
        add("CAPACITY_RESERVATION_EMPTY", Bucket.AWS_CAPACITY, "The capacity reservation had no capacity left");
        add("SPOT_INSTANCE_LIMIT_EXCEEDED", Bucket.SETUP, "The account's Spot instance limit was reached");
        add("VCPU_LIMIT_EXCEEDED", Bucket.SETUP, "The account's Spot vCPU limit was reached");
        add("INSTANCE_LIMIT_EXCEEDED", Bucket.SETUP, "The account's instance limit was reached");
        add("REQUESTED_CONFIGURATION_NOT_SUPPORTED", Bucket.SETUP, "The requested configuration is not supported");
        add("SECURITY_GROUP_NOT_FOUND", Bucket.SETUP, "A security group in the launch template does not exist");
        add("KEY_PAIR_NOT_FOUND", Bucket.SETUP, "The key pair in the launch template does not exist");
        add("INSTANCE_TYPE_NOT_IN_ZONE", Bucket.SETUP, "The instance type is not offered in the requested zone");
        add("INVALID_DEVICE_NAME", Bucket.SETUP, "A block device name in the launch template is not valid");
        add("PLACEMENT_GROUP_NOT_ALLOWED", Bucket.SETUP, "A placement group cannot be used with this instance type");
        add("EBS_OR_KMS_ACCESS", Bucket.SETUP, "The instance could not start: check EBS and KMS key access");
        add("INSTANCE_UNHEALTHY", Bucket.SETUP, "The instance became unhealthy before it entered service");
        add(UNKNOWN_REASON, Bucket.UNKNOWN, "Reason not recognised");
    }

    private LaunchFailureReasons() {
    }

    /** Every known code. */
    public static List<String> codes() {
        return List.copyOf(REASONS.keySet());
    }

    /** The reason of a stored code; a null or unknown code is {@link #UNKNOWN_REASON}. */
    public static Reason of(String code) {
        return code == null ? REASONS.get(UNKNOWN_REASON) : REASONS.getOrDefault(code, REASONS.get(UNKNOWN_REASON));
    }

    public static Bucket bucketOf(String code) {
        return of(code).bucket();
    }

    /** The codes of one bucket, for SQL {@code IN} lists. */
    public static List<String> codesIn(Bucket bucket) {
        return REASONS.values().stream().filter(r -> r.bucket() == bucket).map(Reason::code).toList();
    }

    /** What the page says for a stored code, or for a row recorded before the code existed. */
    public static String textOf(String code) {
        return code == null ? "reason not recorded" : of(code).text();
    }
}
