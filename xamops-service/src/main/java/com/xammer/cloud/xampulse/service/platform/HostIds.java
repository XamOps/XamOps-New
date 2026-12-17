package com.xammer.cloud.xampulse.service.platform;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The forms a XamPulse host id takes. An EC2 server is its instance id ({@code i-} and 8 to 17 hex digits); an Azure VM
 * is {@code az-} and its vmId, a lower-case GUID ({@code az-} keeps it apart from every EC2 id and says which cloud
 * it is in). Features that exist for both clouds accept {@link #isHost}; AWS-only features (CloudWatch, SSM runbooks,
 * the EC2 inventory) keep accepting {@link #isEc2} alone.
 */
public final class HostIds {

    public static final String AZURE_PREFIX = "az-";

    private static final Pattern EC2 = Pattern.compile("^i-[0-9a-f]{8,17}$");
    private static final Pattern GUID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern AZURE = Pattern.compile("^az-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private HostIds() {
    }

    /** An EC2 instance id. */
    public static boolean isEc2(String id) {
        return id != null && EC2.matcher(id).matches();
    }

    /** An Azure VM's host id ({@code az-<vmId>}). */
    public static boolean isAzure(String id) {
        return id != null && AZURE.matcher(id).matches();
    }

    /** A host of either cloud. */
    public static boolean isHost(String id) {
        return isEc2(id) || isAzure(id);
    }

    /** True for a GUID in any letter case (an Azure vmId or subscription id). */
    public static boolean isGuid(String s) {
        return s != null && GUID.matcher(s.toLowerCase(Locale.ROOT)).matches();
    }

    /**
     * The host id of the Azure VM with this vmId. Azure prints GUIDs in either case, so the id is lower-cased: the same
     * VM always gets the same host id.
     *
     * @throws IllegalArgumentException when {@code vmId} is not a GUID
     */
    public static String forAzureVm(String vmId) {
        if (!isGuid(vmId)) {
            throw new IllegalArgumentException("not an Azure vmId");
        }
        return AZURE_PREFIX + vmId.toLowerCase(Locale.ROOT);
    }
}
