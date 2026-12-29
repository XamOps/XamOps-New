package com.xammer.cloud.xampulse.service.alert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpIncidentEvent;
import com.xammer.cloud.xampulse.repository.XpIncidentEventRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.ApplicationEventPublisher;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
/** A real IncidentService over list-backed repository mocks (as IncidentServiceTest), for lifecycle tests. */
final class InMemoryIncidents {
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    final List<XpIncident> stored = new ArrayList<>();
    final List<XpIncidentEvent> timeline = new ArrayList<>();
    final XpIncidentRepository repo = mock(XpIncidentRepository.class);
    final XpIncidentEventRepository events = mock(XpIncidentEventRepository.class);
    final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    final IncidentService service;
    private final AtomicLong ids = new AtomicLong(10);
    InMemoryIncidents() {
        when(repo.save(any(XpIncident.class))).thenAnswer(inv -> {
            XpIncident i = inv.getArgument(0);
            if (i.getId() == null) {
                i.setId(ids.incrementAndGet());
            }
            if (!stored.contains(i)) {
                stored.add(i);
            }
            return i;
        });
        when(repo.findByCloudAccountIdAndOriginAndStateIn(anyLong(), anyString(), anyCollection())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            String origin = inv.getArgument(1);
            Collection<String> states = inv.getArgument(2);
            return stored.stream().filter(i -> account.equals(i.getCloudAccountId()) && origin.equals(i.getOrigin())
                    && states.contains(i.getState())).toList();
        });
        when(repo.findByCloudAccountIdAndStateIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Collection<String> states = inv.getArgument(1);
            return stored.stream().filter(i -> account.equals(i.getCloudAccountId()) && states.contains(i.getState())).toList();
        });
        when(repo.findByIdAndCloudAccountId(anyLong(), anyLong())).thenAnswer(inv -> stored.stream()
                .filter(i -> i.getId().equals(inv.getArgument(0)) && i.getCloudAccountId().equals(inv.getArgument(1))).findFirst());
        when(repo.findByIdAndCloudAccountIdIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            Collection<Long> accounts = inv.getArgument(1);
            return stored.stream().filter(i -> i.getId().equals(inv.getArgument(0)) && accounts.contains(i.getCloudAccountId())).findFirst();
        });
        when(events.save(any(XpIncidentEvent.class))).thenAnswer(inv -> {
            XpIncidentEvent e = inv.getArgument(0);
            e.setId((long) timeline.size() + 1);
            timeline.add(e);
            return e;
        });
        when(events.findByIncidentIdOrderByTsAsc(anyLong())).thenAnswer(inv -> timeline.stream()
                .filter(e -> e.getIncidentId().equals(inv.getArgument(0))).sorted(Comparator.comparing(XpIncidentEvent::getTs)).toList());
        when(events.findTopByIncidentIdOrderByTsDesc(anyLong())).thenAnswer(inv -> timeline.stream()
                .filter(e -> e.getIncidentId().equals(inv.getArgument(0))).max(Comparator.comparing(XpIncidentEvent::getTs)));
        when(repo.claimSecurityEmail(anyLong(), anyLong(), any())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Long id = inv.getArgument(1);
            Instant sentAt = inv.getArgument(2);
            var found = stored.stream().filter(i -> i.getId().equals(id) && account.equals(i.getCloudAccountId())
                    && "SECURITY".equals(i.getOrigin()) && "OPEN".equals(i.getState()) && i.getPredefinedEmailSentAt() == null).findFirst();
            found.ifPresent(i -> i.setPredefinedEmailSentAt(sentAt));
            return found.isPresent() ? 1 : 0;
        });
        when(repo.releaseSecurityEmail(anyLong(), anyLong(), any())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            Long id = inv.getArgument(1);
            Instant sentAt = inv.getArgument(2);
            var found = stored.stream().filter(i -> i.getId().equals(id) && account.equals(i.getCloudAccountId())
                    && "SECURITY".equals(i.getOrigin()) && sentAt.equals(i.getPredefinedEmailSentAt())).findFirst();
            found.ifPresent(i -> i.setPredefinedEmailSentAt(null));
            return found.isPresent() ? 1 : 0;
        });
        service = new IncidentService(repo, events, mock(XamPulseAccessGuard.class), mapper);
        service.setEventPublisher(publisher);
    }
    /** Moves every timeline entry of the incident to {@code at} (addEvent stamps the wall clock). */
    void lastActivity(Long incidentId, Instant at) {
        timeline.stream().filter(e -> e.getIncidentId().equals(incidentId)).forEach(e -> e.setTs(at));
    }
    List<XpIncidentEvent> eventsOf(Long incidentId) {
        return timeline.stream().filter(e -> e.getIncidentId().equals(incidentId)).toList();
    }
    XpIncident byId(Long id) {
        return stored.stream().filter(i -> i.getId().equals(id)).findFirst().orElseThrow();
    }
}
