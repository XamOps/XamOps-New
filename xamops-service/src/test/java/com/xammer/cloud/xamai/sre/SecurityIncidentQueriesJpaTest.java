package com.xammer.cloud.xamai.sre;

import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Boots the queries the security incidents added (XpIncidentRepository and XamaiInvestigationRepository) against a
 * real JPA context, so a JPQL or property-name mistake fails here rather than at startup. Each is scoped to one account.
 */
@DataJpaTest
@ContextConfiguration(classes = SecurityIncidentQueriesJpaTest.SecurityIncidentQueriesJpaConfig.class)
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:xp-security-queries;DB_CLOSE_DELAY=-1"
})
class SecurityIncidentQueriesJpaTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"com.xammer.cloud.domain", "com.xammer.cloud.xampulse.domain", "com.xammer.cloud.xamai.sre"})
    @EnableJpaRepositories(basePackageClasses = {XpIncidentRepository.class, XamaiInvestigationRepository.class})
    static class SecurityIncidentQueriesJpaConfig { // a unique name: XamPulseWiringTest rejects two classes sharing one
    }

    @Autowired
    XpIncidentRepository incidents;

    @Autowired
    XamaiInvestigationRepository investigations;

    private final Instant now = Instant.parse("2026-12-24T10:00:00Z");

    @Test
    void claimSecurityEmailClaimsOnceAndOnlyAnOpenSecurityIncidentOfThatAccount() {
        XpIncident security = incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        XpIncident rule = incidents.saveAndFlush(incident(7L, "RULE", "OPEN"));
        XpIncident resolved = incidents.saveAndFlush(incident(7L, "SECURITY", "RESOLVED"));

        assertEquals(0, incidents.claimSecurityEmail(8L, security.getId(), now), "another account cannot claim it");
        assertEquals(1, incidents.claimSecurityEmail(7L, security.getId(), now));
        assertEquals(0, incidents.claimSecurityEmail(7L, security.getId(), now.plusSeconds(60)), "claimed once");
        assertEquals(0, incidents.claimSecurityEmail(7L, rule.getId(), now));
        assertEquals(0, incidents.claimSecurityEmail(7L, resolved.getId(), now));
        assertEquals(now, incidents.findById(security.getId()).orElseThrow().getPredefinedEmailSentAt());
        assertNull(incidents.findById(rule.getId()).orElseThrow().getPredefinedEmailSentAt());
    }

    @Test
    void releaseSecurityEmailClearsOnlyThatClaimOfThatAccount() {
        XpIncident security = incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        assertEquals(1, incidents.claimSecurityEmail(7L, security.getId(), now));
        assertEquals(0, incidents.releaseSecurityEmail(8L, security.getId(), now), "another account cannot release it");
        assertEquals(0, incidents.releaseSecurityEmail(7L, security.getId(), now.plusSeconds(60)), "a later claim is left alone");
        assertEquals(1, incidents.releaseSecurityEmail(7L, security.getId(), now));
        assertNull(incidents.findById(security.getId()).orElseThrow().getPredefinedEmailSentAt());
        assertEquals(1, incidents.claimSecurityEmail(7L, security.getId(), now.plusSeconds(60)), "claimable again");
    }

    @Test
    void emailedIncidentsAreReadForOneAccountOnly() {
        XpIncident emailed = incident(7L, "SECURITY", "OPEN");
        emailed.setPredefinedEmailSentAt(now);
        emailed = incidents.saveAndFlush(emailed);
        XpIncident notEmailed = incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        XpIncident otherAccount = incident(8L, "SECURITY", "OPEN");
        otherAccount.setPredefinedEmailSentAt(now);
        otherAccount = incidents.saveAndFlush(otherAccount);

        List<XpIncident> found = incidents.findByCloudAccountIdAndIdInAndPredefinedEmailSentAtIsNotNull(7L,
                List.of(emailed.getId(), notEmailed.getId(), otherAccount.getId()));

        assertEquals(List.of(emailed.getId()), found.stream().map(XpIncident::getId).toList());
    }

    @Test
    void theOriginFiltersReturnOnlyThatOriginOfTheGivenAccounts() {
        incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        incidents.saveAndFlush(incident(7L, "SECURITY", "RESOLVED"));
        incidents.saveAndFlush(incident(7L, "RULE", "OPEN"));
        incidents.saveAndFlush(incident(8L, "SECURITY", "OPEN"));

        assertEquals(2, incidents.findByCloudAccountIdInAndOrigin(List.of(7L), "SECURITY", PageRequest.of(0, 10))
                .getTotalElements());
        assertEquals(1, incidents.findByCloudAccountIdInAndOriginAndStateIn(List.of(7L), "SECURITY", List.of("OPEN"),
                PageRequest.of(0, 10)).getTotalElements());
        assertEquals(1, incidents.findByCloudAccountIdAndOriginAndStateIn(7L, "SECURITY", List.of("OPEN")).size());
    }

    @Test
    void countSecurityCountsOnlyThatAccountsRecentSecurityInvestigations() {
        XpIncident security = incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        XpIncident rule = incidents.saveAndFlush(incident(7L, "RULE", "OPEN"));
        XpIncident oldSecurity = incidents.saveAndFlush(incident(7L, "SECURITY", "OPEN"));
        XpIncident otherAccount = incidents.saveAndFlush(incident(8L, "SECURITY", "OPEN"));
        investigations.saveAndFlush(investigation(security.getId(), 7L, now));
        investigations.saveAndFlush(investigation(rule.getId(), 7L, now));
        investigations.saveAndFlush(investigation(oldSecurity.getId(), 7L, now.minusSeconds(7200)));
        investigations.saveAndFlush(investigation(otherAccount.getId(), 8L, now));
        // A row naming another account's SECURITY incident never counts for this account.
        XpIncident foreign = incidents.saveAndFlush(incident(9L, "SECURITY", "OPEN"));
        investigations.saveAndFlush(investigation(foreign.getId(), 7L, now));

        assertEquals(1, investigations.countSecurityByCloudAccountIdSince(7L, now.minusSeconds(3600)));
        assertEquals(1, investigations.countSecurityByCloudAccountIdSince(8L, now.minusSeconds(3600)));
        assertNotNull(investigations.findByIncidentId(security.getId()).orElse(null));
    }

    private static XpIncident incident(Long accountId, String origin, String state) {
        XpIncident i = new XpIncident();
        i.setCloudAccountId(accountId);
        i.setTitle(origin + " incident");
        i.setSeverity("HIGH");
        i.setState(state);
        i.setOrigin(origin);
        i.setOpenedAt(Instant.parse("2026-12-24T09:00:00Z"));
        return i;
    }

    private static XamaiInvestigation investigation(Long incidentId, Long accountId, Instant createdAt) {
        XamaiInvestigation inv = new XamaiInvestigation();
        inv.setIncidentId(incidentId);
        inv.setCloudAccountId(accountId);
        inv.setStatus("DONE");
        inv.setTriggerReason("AUTO");
        inv.setCreatedAt(createdAt);
        return inv;
    }
}
