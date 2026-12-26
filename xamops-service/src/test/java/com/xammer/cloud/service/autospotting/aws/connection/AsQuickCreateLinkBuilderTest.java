package com.xammer.cloud.service.autospotting.aws.connection;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AsQuickCreateLinkBuilderTest {
    private static AsQuickCreateLinkBuilder.Params params(String name, String suffix, String bus) {
        return new AsQuickCreateLinkBuilder.Params("ap-south-1", "https://b.s3.ap-south-1.amazonaws.com/t.yml", name,
                "123456789012", "arn:aws:iam::999999999999:role/xamops-backend", "11111111-2222-3333-4444-555555555555",
                suffix, "-uat", "https://sqs.ap-south-1.amazonaws.com/9/q-uat", "https://b.s3.amazonaws.com/n.yaml", bus);
    }

    @Test
    void theLinkCarriesEveryParameterEncoded() {
        String url = AsQuickCreateLinkBuilder.url(params("My Acct", "-uat", ""));
        assertThat(url).startsWith("https://console.aws.amazon.com/cloudformation/home?region=ap-south-1"
                + "#/stacks/create/review?templateURL=https%3A%2F%2Fb.s3.ap-south-1.amazonaws.com%2Ft.yml");
        assertThat(url).contains("&stackName=XamOps-AutoSpotting-MyAcct");
        assertThat(url).contains("&param_XamOpsPrincipalRoleArn=arn%3Aaws%3Aiam%3A%3A999999999999%3Arole%2Fxamops-backend");
        assertThat(url).contains("&param_ExternalId=11111111-2222-3333-4444-555555555555");
        assertThat(url).contains("&param_RoleNameSuffix=-uat").contains("&param_ResourceSuffix=-uat");
        assertThat(url).contains("&param_XamOpsAutoSpottingQueueUrl=https%3A%2F%2Fsqs");
        assertThat(url).contains("&param_XamOpsAutoSpottingTemplateUrl=https%3A%2F%2Fb.s3");
        assertThat(url).doesNotContain("param_XamOpsFailureBusArn");
    }

    @Test
    void theFailureBusIsAddedOnlyWhenSet() {
        assertThat(AsQuickCreateLinkBuilder.url(params("a", "", "arn:aws:events:ap-south-1:1:event-bus/x")))
                .contains("&param_XamOpsFailureBusArn=arn%3Aaws%3Aevents");
    }

    @Test
    void theStackNameKeepsOnlySafeCharactersAndFallsBackToTheAccountId() {
        assertThat(AsQuickCreateLinkBuilder.stackName("a b/c;d$e-f", "1")).isEqualTo("XamOps-AutoSpotting-abcde-f");
        assertThat(AsQuickCreateLinkBuilder.stackName("***", "123456789012"))
                .isEqualTo("XamOps-AutoSpotting-123456789012");
        assertThat(AsQuickCreateLinkBuilder.stackName(null, "123456789012"))
                .isEqualTo("XamOps-AutoSpotting-123456789012");
    }

    @Test
    void theStackNameIsAtMost128Characters() {
        assertThat(AsQuickCreateLinkBuilder.stackName("x".repeat(500), "1")).hasSize(128);
    }

    @Test
    void anInjectedNameCannotChangeTheHostOrAddParameters() {
        String url = AsQuickCreateLinkBuilder.url(params("evil&param_ExternalId=1#", "", ""));
        assertThat(url).startsWith("https://console.aws.amazon.com/");
        assertThat(url.split("param_ExternalId=", -1)).hasSize(2);
    }

    @Test
    void consoleLinksUseTheStackRegion() {
        assertThat(AsQuickCreateLinkBuilder.deleteStackUrl("eu-west-1", "XamOps-AutoSpotting-a"))
                .isEqualTo("https://console.aws.amazon.com/cloudformation/home?region=eu-west-1"
                        + "#/stacks?filteringText=XamOps-AutoSpotting-a&filteringStatus=active");
        assertThat(AsQuickCreateLinkBuilder.updateStackUrl("eu-west-1", "arn:aws:cloudformation:eu-west-1:1:stack/s/x"))
                .startsWith("https://console.aws.amazon.com/cloudformation/home?region=eu-west-1#/stacks/update");
    }
}
