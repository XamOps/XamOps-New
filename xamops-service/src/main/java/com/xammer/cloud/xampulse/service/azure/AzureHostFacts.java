package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * What an Azure subscription's VM list says about its hosts (name, size, power state and tags), keyed by host id
 * ({@code az-<vmId>}): the Azure twin of the EC2 facts the host list and alerts read from the AWS inventory. Read
 * from {@link AzureVmDirectory#list}, which never blocks and asks Azure at most once a minute, so screens and alerts
 * can ask on every request. Empty while Azure is off, for an account that is not an Azure subscription, until the
 * first list has been read, and when anything fails: callers then show the host id, as before.
 */
@Component("xpAzureHostFacts")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class AzureHostFacts {

    private static final Logger log = LoggerFactory.getLogger(AzureHostFacts.class);

    private AzureVmDirectory vms;
    private CloudAccountRepository accounts;

    /** Present only while {@code xampulse.azure.enabled} is on. */
    @Autowired(required = false)
    public void setAzure(AzureVmDirectory vms, CloudAccountRepository accounts) {
        this.vms = vms;
        this.accounts = accounts;
    }

    /** The account's VMs by host id, as last listed. */
    public Map<String, AzureVmDirectory.AzureVm> byHostId(Long accountId) {
        if (vms == null || accounts == null || accountId == null) {
            return Map.of();
        }
        try {
            CloudAccount account = accounts.findById(accountId).orElse(null);
            if (!XpClouds.isAzure(account)) {
                return Map.of();
            }
            AzureVmDirectory.VmList list = vms.list(account);
            if (list == null || list.vms() == null) {
                return Map.of();
            }
            Map<String, AzureVmDirectory.AzureVm> out = new HashMap<>();
            for (AzureVmDirectory.AzureVm vm : list.vms()) {
                if (vm != null && HostIds.isGuid(vm.vmId())) {
                    out.put(HostIds.forAzureVm(vm.vmId()), vm);
                }
            }
            return Map.copyOf(out);
        } catch (RuntimeException e) {
            log.warn("XamPulse Azure VM facts unavailable for account {}: {}", accountId, e.getClass().getSimpleName());
            return Map.of();
        }
    }
}
