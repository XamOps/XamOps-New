package com.xammer.cloud.service.autospotting.core.ops;

import com.xammer.cloud.domain.autospotting.OperationStatus;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.domain.autospotting.SpotOperation;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.repository.autospotting.SpotOperationRepository;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseLostException;
import com.xammer.cloud.service.autospotting.spi.ProviderRegistry;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F-5 of the stateful live test (2026-12-25): an op whose lease is lost mid-run must not stay RUNNING. */
class OperationRunnerLeaseLossTest {

    @Test
    void anOpWhoseLeaseIsLostIsRequeuedForTheNextHolderInsteadOfStayingRunning() {
        SpotOperationRepository operations = mock(SpotOperationRepository.class);
        SpotGroupRepository groups = mock(SpotGroupRepository.class);
        OperationStore store = mock(OperationStore.class);
        ProviderRegistry providers = mock(ProviderRegistry.class);
        UUID opId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        SpotOperation op = mock(SpotOperation.class);
        when(op.getId()).thenReturn(opId);
        when(op.getStatus()).thenReturn(OperationStatus.RUNNING);
        when(op.getGroupId()).thenReturn(groupId);
        SpotGroup group = mock(SpotGroup.class);
        when(group.getId()).thenReturn(groupId);
        when(operations.findById(opId)).thenReturn(Optional.of(op));
        when(groups.findById(groupId)).thenReturn(Optional.of(group));
        when(providers.find(any())).thenThrow(new LeaseLostException("fence failed for group " + groupId));
        OperationRunner runner = new OperationRunner(operations, groups, store, null, null, null, null, null, null,
                providers, null);

        runner.runClaimed(mock(LeaseHandle.class), opId);

        verify(store).requeueAfterLeaseLoss(opId);
    }
}
