package com.xammer.cloud.autospotting.core;

import com.xammer.cloud.repository.autospotting.SpotOperationRepository;
import com.xammer.cloud.repository.autospotting.SpotOperationStepRepository;
import com.xammer.cloud.repository.autospotting.SpotPlanRepository;
import com.xammer.cloud.service.autospotting.core.ops.OperationFacts;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 23b Low 9: the latest conversion target is one filtered row, not every operation of the group in memory. */
class OperationFactsTest {

    @Test
    void latestConversionTargetDoesNotLoadEveryOperationOfTheGroup() {
        SpotOperationRepository operations = mock(SpotOperationRepository.class);
        OperationFacts facts = new OperationFacts(mock(SpotPlanRepository.class), operations,
                mock(SpotOperationStepRepository.class));
        facts.latestConversionTarget(UUID.randomUUID());
        verify(operations, never()).findByGroupId(any());
    }
}
