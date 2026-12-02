package com.xammer.cloud.controller.compai;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRG-2: the SOC 2 Program writes mutate the single comp.ai organization every tenant reads, so
 * each one must be limited to platform staff. Reads stay open to authenticated users.
 */
class CompAiControllerWriteGuardTest {

    private static boolean isWrite(Method m) {
        return m.isAnnotationPresent(PostMapping.class)
                || m.isAnnotationPresent(PatchMapping.class)
                || m.isAnnotationPresent(DeleteMapping.class);
    }

    @Test
    void everyWriteIsLimitedToPlatformAdmins() {
        List<Method> writes = Arrays.stream(CompAiController.class.getDeclaredMethods())
                .filter(CompAiControllerWriteGuardTest::isWrite)
                .toList();
        assertThat(writes).hasSize(14);
        for (Method m : writes) {
            PreAuthorize guard = m.getAnnotation(PreAuthorize.class);
            assertThat(guard).as(m.getName()).isNotNull();
            assertThat(guard.value()).as(m.getName()).isEqualTo(CompAiController.PLATFORM_ADMIN);
        }
        assertThat(CompAiController.PLATFORM_ADMIN)
                .contains("ROLE_SUPER_ADMIN", "ROLE_XAMOPS_ADMIN", "ROLE_BILLOPS_ADMIN");
    }

    @Test
    void readsAreNotRestricted() {
        Arrays.stream(CompAiController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class))
                .forEach(m -> assertThat(m.getAnnotation(PreAuthorize.class)).as(m.getName()).isNull());
    }
}
