package com.xammer.cloud.dto;

public class AccountDto {
    private Long dbId;
    private String name;
    private String id; // AWS Account ID or GCP Project ID
    private String access;
    private String connection;
    private String status;
    private String roleArn;
    private String externalId;
    private String provider;
    private String billingExportTable;
    private boolean cspManaged;
    private String billingSource;
    private Boolean billingDataAvailable;
    private String gcpAccessType;

    /*
     * Read by the Accounts page to say whether each connection can report spend, and how it signs
     * in. Each is set only for the provider it belongs to and stays null for the others. All of
     * them are already on CloudAccount; none is a credential.
     */
    /** AWS: where cost data is read from, resolved (accounts predating the column read COST_EXPLORER_ONLY). */
    private String awsBillingSource;
    /** AWS: the connection stack as last recorded, when known. */
    private String stackName;
    private String stackRegion;
    private String stackStatus;
    /** AWS: when the stack was last inspected, ISO-8601. */
    private String stackCheckedAt;
    /**
     * AWS: what AutoSpotting may do here, FULL, AUTOSPOTTING_ONLY or READ_ONLY, for the Account Manager chip.
     * Null for other providers. Never carries the ExternalId.
     */
    private String autoSpottingAccess;
    private String azureTenantId;
    /**
     * Azure: whether onboarding created the cost export. False means no spend data arrives for
     * the subscription, which every cost widget would otherwise show as a confident zero.
     */
    private Boolean azureCostExportConfigured;
    private String gcpServiceAccountEmail;
    /** GCP: KEY or WIF. */
    private String gcpAuthMode;

    public AccountDto() {
    }

    public AccountDto(Long dbId, String name, String id, String access, String connection, String status,
            String roleArn, String externalId, String provider) {
        this.dbId = dbId;
        this.name = name;
        this.id = id;
        this.access = access;
        this.connection = connection;
        this.status = status;
        this.roleArn = roleArn;
        this.externalId = externalId;
        this.provider = provider;
    }

    public Long getDbId() {
        return dbId;
    }

    public void setDbId(Long dbId) {
        this.dbId = dbId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getAccess() {
        return access;
    }

    public void setAccess(String access) {
        this.access = access;
    }

    public String getConnection() {
        return connection;
    }

    public void setConnection(String connection) {
        this.connection = connection;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getRoleArn() {
        return roleArn;
    }

    public void setRoleArn(String roleArn) {
        this.roleArn = roleArn;
    }

    public String getExternalId() {
        return externalId;
    }

    public void setExternalId(String externalId) {
        this.externalId = externalId;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getBillingExportTable() {
        return billingExportTable;
    }

    public void setBillingExportTable(String billingExportTable) {
        this.billingExportTable = billingExportTable;
    }

    public boolean isCspManaged() {
        return cspManaged;
    }

    public void setCspManaged(boolean cspManaged) {
        this.cspManaged = cspManaged;
    }

    public String getBillingSource() {
        return billingSource;
    }

    public void setBillingSource(String billingSource) {
        this.billingSource = billingSource;
    }

    public Boolean getBillingDataAvailable() {
        return billingDataAvailable;
    }

    public void setBillingDataAvailable(Boolean billingDataAvailable) {
        this.billingDataAvailable = billingDataAvailable;
    }

    public String getGcpAccessType() {
        return gcpAccessType;
    }

    public void setGcpAccessType(String gcpAccessType) {
        this.gcpAccessType = gcpAccessType;
    }

    public String getAwsBillingSource() {
        return awsBillingSource;
    }

    public void setAwsBillingSource(String awsBillingSource) {
        this.awsBillingSource = awsBillingSource;
    }

    public String getStackName() {
        return stackName;
    }

    public void setStackName(String stackName) {
        this.stackName = stackName;
    }

    public String getStackRegion() {
        return stackRegion;
    }

    public void setStackRegion(String stackRegion) {
        this.stackRegion = stackRegion;
    }

    public String getStackStatus() {
        return stackStatus;
    }

    public void setStackStatus(String stackStatus) {
        this.stackStatus = stackStatus;
    }

    public String getAutoSpottingAccess() {
        return autoSpottingAccess;
    }
    public void setAutoSpottingAccess(String autoSpottingAccess) {
        this.autoSpottingAccess = autoSpottingAccess;
    }
    public String getStackCheckedAt() {
        return stackCheckedAt;
    }

    public void setStackCheckedAt(String stackCheckedAt) {
        this.stackCheckedAt = stackCheckedAt;
    }

    public String getAzureTenantId() {
        return azureTenantId;
    }

    public void setAzureTenantId(String azureTenantId) {
        this.azureTenantId = azureTenantId;
    }

    public Boolean getAzureCostExportConfigured() {
        return azureCostExportConfigured;
    }

    public void setAzureCostExportConfigured(Boolean azureCostExportConfigured) {
        this.azureCostExportConfigured = azureCostExportConfigured;
    }

    public String getGcpServiceAccountEmail() {
        return gcpServiceAccountEmail;
    }

    public void setGcpServiceAccountEmail(String gcpServiceAccountEmail) {
        this.gcpServiceAccountEmail = gcpServiceAccountEmail;
    }

    public String getGcpAuthMode() {
        return gcpAuthMode;
    }

    public void setGcpAuthMode(String gcpAuthMode) {
        this.gcpAuthMode = gcpAuthMode;
    }
}
