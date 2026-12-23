package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.AwsStatefulClient;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.SlotRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import org.mockito.Mockito;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Builds a {@link HandoffEnv} over mocks and a fake clock that advances when the sleeper "sleeps". */
final class EnvFixture {

    static final Instant T0 = Instant.parse("2026-12-24T10:00:00Z");
    static final UUID GROUP = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID SLOT = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    static final UUID HANDOFF = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    final AwsStatefulClient aws = mock(AwsStatefulClient.class);
    final StatefulStore store = mock(StatefulStore.class);
    final FencedTx fenced = mock(FencedTx.class);
    final StatefulAudit audit = mock(StatefulAudit.class);
    final StatefulProperties props = StatefulProperties.approvedDefaults();
    final AtomicReference<Instant> now = new AtomicReference<>(T0);
    final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    final LeaseHandle handle = mock(LeaseHandle.class);
    HandoffEnv env;

    EnvFixture(HandoffRow row, SlotRow slot) {
        doAnswer(inv -> {
            ((FencedTx.Work) inv.getArgument(1)).run();
            return null;
        }).when(fenced).run(any(), any());
        when(store.updateSlot(any(), org.mockito.ArgumentMatchers.anyLong(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any()))
                .thenReturn(true);
        when(store.handoff(HANDOFF)).thenReturn(java.util.Optional.of(row));
        if (slot != null) {
            when(store.slot(SLOT)).thenReturn(java.util.Optional.of(slot));
        }
        env = new HandoffEnv(aws, store, props, clock, d -> now.updateAndGet(t -> t.plus(d)), fenced, HANDOFF, GROUP,
                "web-asg", "ap-south-1", "XamOps-StatefulHandoff", audit);
    }

    StepContext ctx(int seq) {
        return new StepContext(HANDOFF, seq, handle, null, Duration.ofSeconds(70));
    }

    static HandoffRow row(Trigger trigger, String decision, String donor, String recipient, UUID slotId) {
        return new HandoffRow(HANDOFF, GROUP, 7L, slotId, trigger, decision, "2", donor, recipient, "xamops-as-sf-launch", "tok-1",
                "ev-1", null, "sfh:tok-1", HandoffStatus.RUNNING, "FORWARD", 0, null, null, null, "SYSTEM", null,
                T0.plusSeconds(600), T0, T0, null, 0L);
    }

    static SlotRow slot(SlotState state, String owner, long generation) {
        return new SlotRow(SLOT, GROUP, "data-0", "ap-south-1a", List.of("vol-0123456789abcdef0"),
                Map.of("vol-0123456789abcdef0", "/dev/sdf"), "/data", false, state, owner, owner, 0, generation, null, null, T0, 3L);
    }
}
