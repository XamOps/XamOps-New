package com.xammer.cloud.xampulse.service.platform;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Host ids of both clouds, and which accounts count as AWS or Azure. */
class HostIdsTest {

    private static final String VM = "0a1b2c3d-0000-4000-8000-00000000abcd";

    @Test
    void ec2AndAzureIdsAreTold() {
        assertTrue(HostIds.isEc2("i-0123456789abcdef0"));
        assertTrue(HostIds.isEc2("i-01234567"));
        assertFalse(HostIds.isEc2("az-" + VM));
        assertTrue(HostIds.isAzure("az-" + VM));
        assertFalse(HostIds.isAzure("i-0123456789abcdef0"));
        assertFalse(HostIds.isAzure("az-" + VM.toUpperCase()), "host ids are lower-case: one VM, one id");
        assertFalse(HostIds.isAzure(VM), "the prefix says which cloud");
        assertFalse(HostIds.isAzure("az-" + VM + "0"));
        assertTrue(HostIds.isHost("i-0123456789abcdef0"));
        assertTrue(HostIds.isHost("az-" + VM));
        for (String bad : new String[] {null, "", "i-", "i-XYZ12345", "az-", "az-not-a-guid", "host-1", "az-" + VM + "\n"}) {
            assertFalse(HostIds.isHost(bad), String.valueOf(bad));
        }
    }

    @Test
    void anAzureHostIdFitsWhereEveryHostIdIsStoredAndQueried() {
        String id = HostIds.forAzureVm(VM);
        assertEquals(39, id.length());
        assertTrue(id.length() <= 64, "xp_agent.instance_id is VARCHAR(64) since V20261217_1");
        assertTrue(id.matches("^[A-Za-z0-9._\\-]{1,64}$"), "the query APIs' host id pattern");
    }

    @Test
    void theSameVmAlwaysGetsTheSameHostId() {
        assertEquals("az-" + VM, HostIds.forAzureVm(VM));
        assertEquals("az-" + VM, HostIds.forAzureVm(VM.toUpperCase()));
        assertThrows(IllegalArgumentException.class, () -> HostIds.forAzureVm("i-0123456789abcdef0"));
        assertThrows(IllegalArgumentException.class, () -> HostIds.forAzureVm(null));
        assertThrows(IllegalArgumentException.class, () -> HostIds.forAzureVm("../" + VM));
    }

    @Test
    void guidsInEitherCase() {
        assertTrue(HostIds.isGuid(VM));
        assertTrue(HostIds.isGuid(VM.toUpperCase()));
        assertFalse(HostIds.isGuid("0a1b2c3d00004000800000000000abcd"));
        assertFalse(HostIds.isGuid("0a1b2c3d-0000-4000-8000-00000000abcg"));
        assertFalse(HostIds.isGuid(null));
    }

    @Test
    void alertsNameHostsOfBothClouds() {
        assertTrue(Notification.isInstanceId("i-0123456789abcdef0"));
        assertTrue(Notification.isInstanceId("az-" + VM));
        assertFalse(Notification.isInstanceId("orders-api"));
    }

    @Test
    void accountsAreAwsOrAzure() {
        CloudAccount legacy = new CloudAccount();
        legacy.setAwsAccountId("123456789012");
        assertTrue(XpClouds.isAws(legacy), "rows from before the provider column are AWS");
        assertFalse(XpClouds.isAzure(legacy));

        CloudAccount aws = new CloudAccount();
        aws.setProvider("AWS");
        aws.setAwsAccountId("123456789012");
        assertTrue(XpClouds.isAws(aws));

        CloudAccount azure = new CloudAccount();
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
        assertTrue(XpClouds.isAzure(azure));
        assertFalse(XpClouds.isAws(azure));

        CloudAccount azureWithStrayAwsId = new CloudAccount();
        azureWithStrayAwsId.setProvider("AZURE");
        azureWithStrayAwsId.setAwsAccountId("123456789012");
        azureWithStrayAwsId.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
        assertFalse(XpClouds.isAws(azureWithStrayAwsId), "the provider decides, not a leftover id");
        assertTrue(XpClouds.isAzure(azureWithStrayAwsId));

        CloudAccount gcp = new CloudAccount();
        gcp.setProvider("GCP");
        gcp.setGcpProjectId("my-project");
        assertFalse(XpClouds.isAws(gcp));
        assertFalse(XpClouds.isAzure(gcp));

        CloudAccount azureNoSubscription = new CloudAccount();
        azureNoSubscription.setProvider("Azure");
        assertFalse(XpClouds.isAzure(azureNoSubscription));
        assertFalse(XpClouds.isAws(null));
        assertFalse(XpClouds.isAzure(null));
    }
}
