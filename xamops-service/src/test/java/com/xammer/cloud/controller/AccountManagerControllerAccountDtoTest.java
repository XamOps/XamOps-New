package com.xammer.cloud.controller;

import com.xammer.cloud.domain.AwsBillingSource;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.AccountDto;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The accounts list carries what the Accounts page needs to say whether a connection reports
 * spend: the AWS cost source and stack, whether an Azure cost export exists, and how a GCP
 * project signs in. Each field is set for its own provider only.
 */
class AccountManagerControllerAccountDtoTest {

    private final AccountManagerController controller = new AccountManagerController();

    private AccountDto map(CloudAccount account) {
        return ReflectionTestUtils.invokeMethod(controller, "mapToAccountDto", account);
    }

    private CloudAccount account(String provider) {
        CloudAccount a = new CloudAccount("Acme", "ext-1", "read-only", mock(Client.class));
        a.setProvider(provider);
        a.setStatus("CONNECTED");
        return a;
    }

    @Test
    void awsCarriesItsCostSourceAndStack() {
        CloudAccount a = account("AWS");
        a.setAwsAccountId("315335024497");
        a.setAwsBillingSource(AwsBillingSource.OWN_CUR);
        a.setStackName("XamOps-Connection-Acme");
        a.setStackRegion("ap-south-1");
        a.setStackStatus("CREATE_COMPLETE");
        a.setStackCheckedAt(Instant.parse("2026-12-24T09:14:00Z"));

        AccountDto dto = map(a);

        assertThat(dto.getAwsBillingSource()).isEqualTo("OWN_CUR");
        assertThat(dto.getStackName()).isEqualTo("XamOps-Connection-Acme");
        assertThat(dto.getStackRegion()).isEqualTo("ap-south-1");
        assertThat(dto.getStackStatus()).isEqualTo("CREATE_COMPLETE");
        assertThat(dto.getStackCheckedAt()).isEqualTo("2026-12-24T09:14:00Z");
        assertThat(dto.getAzureCostExportConfigured()).isNull();
        assertThat(dto.getGcpAuthMode()).isNull();
    }

    @Test
    void anAwsAccountWithNoRecordedSourceReadsCostExplorer() {
        CloudAccount a = account("AWS");

        AccountDto dto = map(a);

        assertThat(dto.getAwsBillingSource()).isEqualTo("COST_EXPLORER_ONLY");
        assertThat(dto.getStackCheckedAt()).isNull();
    }

    @Test
    void azureSaysWhetherItsCostExportExists() {
        CloudAccount withExport = account("Azure");
        withExport.setAzureTenantId("tenant-1");
        withExport.setAzureBillingContainer("xamops-exports");
        CloudAccount withoutExport = account("Azure");
        withoutExport.setAzureBillingContainer("  ");

        assertThat(map(withExport).getAzureCostExportConfigured()).isTrue();
        assertThat(map(withExport).getAzureTenantId()).isEqualTo("tenant-1");
        assertThat(map(withoutExport).getAzureCostExportConfigured()).isFalse();
        assertThat(map(withExport).getAwsBillingSource()).isNull();
    }

    @Test
    void gcpCarriesHowItSignsIn() {
        CloudAccount a = account("GCP");
        a.setGcpProjectId("acme-prod");
        a.setGcpServiceAccountEmail("xamops@acme-prod.iam.gserviceaccount.com");
        a.setGcpAuthMode("KEY");

        AccountDto dto = map(a);

        assertThat(dto.getId()).isEqualTo("acme-prod");
        assertThat(dto.getGcpServiceAccountEmail()).isEqualTo("xamops@acme-prod.iam.gserviceaccount.com");
        assertThat(dto.getGcpAuthMode()).isEqualTo("KEY");
        assertThat(dto.getAwsBillingSource()).isNull();
        assertThat(dto.getAzureCostExportConfigured()).isNull();
    }
}
