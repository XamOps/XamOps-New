package com.xammer.cloud.service.autospotting.core.ops;

import com.xammer.cloud.domain.autospotting.ConfigMode;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.OperationKind;
import com.xammer.cloud.domain.autospotting.OperationPhase;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.domain.autospotting.SpotOperation;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.repository.autospotting.SpotOperationRepository;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMetrics;
import com.xammer.cloud.service.autospotting.spi.FallbackSteps;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The FALLBACK to DEGRADED rule driven by the stateful fallback wait (review #2, round-2 reviews #2 and #7). */
class FallbackEffectsStatefulTest {

    private final SpotGroupRepository groups = mock(SpotGroupRepository.class);
    private final GroupLifecycleService lifecycle = mock(GroupLifecycleService.class);
    private final FencedTx fenced = mock(FencedTx.class);
    private final AutoSpottingAuditWriter audit = mock(AutoSpottingAuditWriter.class);
    private final SpotGroup group = mock(SpotGroup.class);
    private final SpotOperation op = mock(SpotOperation.class);
    private final FallbackEffects effects = new FallbackEffects(mock(SpotOperationRepository.class), groups,
            mock(OperationStore.class), lifecycle, fenced, audit, mock(AutoSpottingMetrics.class));

    private Step step() {
        Step s = mock(Step.class);
        when(s.name()).thenReturn(FallbackSteps.WAIT_STATEFUL_SPOT_REPLACED);
        return s;
    }

    FallbackEffectsStatefulTest() {
        UUID id = UUID.randomUUID();
        when(group.getId()).thenReturn(id);
        when(group.getConfigMode()).thenReturn(ConfigMode.FALLBACK);
        when(group.getState()).thenReturn(GroupState.FALLBACK);
        when(groups.findById(id)).thenReturn(Optional.of(group));
        when(op.getKind()).thenReturn(OperationKind.FALLBACK_ENTER);
        when(op.getPhase()).thenReturn(OperationPhase.FORWARD);
        when(op.getId()).thenReturn(UUID.randomUUID());
        doAnswer(inv -> {
            ((FencedTx.Work) inv.getArgument(1)).run();
            return null;
        }).when(fenced).run(any(), any());
    }

    @Test
    void aStatefulFallbackThatGaveUpWithSpotLeftMovesTheGroupToDegradedAndWritesAFailedRecord() {
        String out = "{\"capacity\":\"SHORT\",\"degrade\":true,\"outcome\":\"SPOT_REPLACEMENT_PENDING\",\"spotRemaining\":1}";
        effects.afterStep(mock(LeaseHandle.class), op, group, step(), new StepOutcome.Done(out, List.of()));
        ArgumentCaptor<GroupLifecycleService.TransitionRequest> cap = ArgumentCaptor.forClass(GroupLifecycleService.TransitionRequest.class);
        verify(lifecycle).transition(any(), eq(group), cap.capture());
        assertThat(cap.getValue().to()).isEqualTo(GroupState.DEGRADED);
        ArgumentCaptor<AutoSpottingAuditWriter.AuditRecord> rec = ArgumentCaptor.forClass(AutoSpottingAuditWriter.AuditRecord.class);
        verify(audit, org.mockito.Mockito.atLeastOnce()).write(rec.capture());
        assertThat(rec.getAllValues()).anySatisfy(r -> {
            assertThat(r.eventType()).isEqualTo("STATEFUL_FALLBACK_SPOT_REMAINING");
            assertThat(r.outcome()).isEqualTo("FAILED");
        });
    }

    @Test
    void aStatefulFallbackStillWaitingWithCapacityOkChangesNothing() {
        String out = "{\"capacity\":\"OK\",\"degrade\":false,\"spotRemaining\":1}";
        effects.afterStep(mock(LeaseHandle.class), op, group, step(), new StepOutcome.InProgress(java.time.Duration.ofMinutes(1), out));
        verify(lifecycle, never()).transition(any(), any(), any());
        verify(audit, never()).write(any());
    }
}
