package com.xammer.cloud.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import static org.assertj.core.api.Assertions.assertThat;

/** The only XamOps route that writes to Kytte is for super admins and BillOps admins, never Login-As or demo. */
class KytteCustomerAdminControllerAccessTest {

    @Test
    void isLimitedToBillOpsAdminsWithTheAdminDenials() {
        String rule = KytteCustomerAdminController.class.getAnnotation(PreAuthorize.class).value();
        assertThat(rule).contains("'ROLE_SUPER_ADMIN'").contains("'ROLE_BILLOPS_ADMIN'")
                .contains("@autoSpottingAdminAccess.permits(authentication)")
                .doesNotContain("ROLE_XAMOPS_ADMIN").doesNotContain("kytteAccess");
    }
}
