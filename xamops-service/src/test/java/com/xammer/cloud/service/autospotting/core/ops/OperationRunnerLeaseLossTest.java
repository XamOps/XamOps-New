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

    @Test
    void anOpWhoseLeaseIsLostInsideAStepIsRequeuedAndNotFailed() {
        // Review #10: the path the live test hit, a LeaseLostException out of the step executor in the drive loop.
        SpotOperationRepository operations = mock(SpotOperationRepository.class);
        SpotGroupRepository groups = mock(SpotGroupRepository.class);
        OperationStore store = mock(OperationStore.class);
        ProviderRegistry providers = mock(ProviderRegistry.class);
        StepExecutor executor = mock(StepExecutor.class);
        com.xammer.cloud.service.autospotting.core.switches.SwitchService switches =
                mock(com.xammer.cloud.service.autospotting.core.switches.SwitchService.class);
        com.xammer.cloud.service.autospotting.core.SpotOpsLifecycle lifecycle =
                mock(com.xammer.cloud.service.autospotting.core.SpotOpsLifecycle.class);
        UUID opId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        SpotOperation op = mock(SpotOperation.class);
        when(op.getId()).thenReturn(opId);
        when(op.getStatus()).thenReturn(OperationStatus.RUNNING);
        when(op.getGroupId()).thenReturn(groupId);
        when(op.getKind()).thenReturn(com.xammer.cloud.domain.autospotting.OperationKind.ENABLE);
        when(op.getPhase()).thenReturn(com.xammer.cloud.domain.autospotting.OperationPhase.FORWARD);
        SpotGroup group = mock(SpotGroup.class);
        when(group.getId()).thenReturn(groupId);
        when(group.getProvider()).thenReturn(com.xammer.cloud.domain.autospotting.Provider.AWS);
        when(operations.findById(opId)).thenReturn(Optional.of(op));
        when(groups.findById(groupId)).thenReturn(Optional.of(group));
        com.xammer.cloud.service.autospotting.spi.Step step = mock(com.xammer.cloud.service.autospotting.spi.Step.class);
        com.xammer.cloud.service.autospotting.spi.SpotProvider provider = mock(com.xammer.cloud.service.autospotting.spi.SpotProvider.class);
        when(provider.executeConversion(any())).thenReturn(new com.xammer.cloud.service.autospotting.spi.StepProgram(java.util.List.of(step)));
        when(providers.find(any())).thenReturn(Optional.of(provider));
        when(switches.readUncached()).thenReturn(new com.xammer.cloud.service.autospotting.core.switches.SwitchState(
                java.util.Set.of(), java.util.Set.of(), false, false));
        when(executor.run(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
                .thenThrow(new LeaseLostException("fence failed for group " + groupId));
        OperationRunner runner = new OperationRunner(operations, groups, store, executor, null, null, null, switches, lifecycle,
                providers, null);

        runner.runClaimed(mock(LeaseHandle.class), opId);

        verify(executor).run(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any());
        verify(store).requeueAfterLeaseLoss(opId);
        verify(store, org.mockito.Mockito.never()).finishFailed(any(), any(), any());
    }
}
