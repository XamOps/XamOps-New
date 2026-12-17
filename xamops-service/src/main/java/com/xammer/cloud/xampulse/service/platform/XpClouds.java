package com.xammer.cloud.xampulse.service.platform;

import com.xammer.cloud.domain.CloudAccount;

/**
 * Which cloud a connected account belongs to, as XamPulse sees it. An account with no provider is an AWS account (the
 * column came later than the AWS onboarding). Jobs that call AWS for every XamPulse account (CloudFormation stacks,
 * the S3 archive) skip {@link #isAzure} accounts and treat every other account as before, so a broken AWS row (no
 * AWS account id) still fails where an operator sees it.
 */
public final class XpClouds {

    private XpClouds() {
    }

    public static boolean isAws(CloudAccount a) {
        return a != null && a.getAwsAccountId() != null && !a.getAwsAccountId().isBlank()
                && (a.getProvider() == null || "AWS".equalsIgnoreCase(a.getProvider()));
    }

    public static boolean isAzure(CloudAccount a) {
        return a != null && "Azure".equalsIgnoreCase(a.getProvider())
                && a.getAzureSubscriptionId() != null && !a.getAzureSubscriptionId().isBlank();
    }
}
