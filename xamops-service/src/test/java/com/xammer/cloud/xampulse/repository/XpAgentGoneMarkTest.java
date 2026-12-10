package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpAgent;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The incident cleanup's mark on servers it found gone, as stored: one account at a time, first time kept. */
@DataJpaTest
@ContextConfiguration(classes = XpAgentGoneMarkTest.XpAgentGoneMarkJpaConfig.class)
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:xp-agent-gone;DB_CLOSE_DELAY=-1"
})
class XpAgentGoneMarkTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"com.xammer.cloud.domain", "com.xammer.cloud.xampulse.domain"})
    static class XpAgentGoneMarkJpaConfig { // a unique name: XamPulseWiringTest rejects two XamPulse classes sharing one
    }

    @Autowired
    XpAgentRepository agents;

    private final Instant first = Instant.parse("2026-12-10T10:00:00Z");

    @Test
    void marksOnlyTheNamedServersOfThatAccount_andKeepsTheFirstTime() {
        agents.save(agent(7L, "i-0aaaaaaaaaaaaaaaa"));
        agents.save(agent(7L, "i-0bbbbbbbbbbbbbbbb"));
        agents.save(agent(8L, "i-0aaaaaaaaaaaaaaaa")); // the same id in another account

        assertEquals(1, agents.markGone(7L, List.of("i-0aaaaaaaaaaaaaaaa"), first));
        assertEquals(0, agents.markGone(7L, List.of("i-0aaaaaaaaaaaaaaaa"), first.plusSeconds(300)), "already marked");

        assertEquals(first, find(7L, "i-0aaaaaaaaaaaaaaaa").getGoneAt());
        assertNull(find(7L, "i-0bbbbbbbbbbbbbbbb").getGoneAt());
        assertNull(find(8L, "i-0aaaaaaaaaaaaaaaa").getGoneAt(), "another account's server is never touched");
    }

    @Test
    void aClearedMarkIsStoredAndCanBeSetAgain() {
        agents.save(agent(7L, "i-0aaaaaaaaaaaaaaaa"));
        agents.markGone(7L, List.of("i-0aaaaaaaaaaaaaaaa"), first);

        XpAgent back = find(7L, "i-0aaaaaaaaaaaaaaaa");
        back.setGoneAt(null); // what a heartbeat does
        agents.saveAndFlush(back);
        assertNull(find(7L, "i-0aaaaaaaaaaaaaaaa").getGoneAt());

        assertEquals(1, agents.markGone(7L, List.of("i-0aaaaaaaaaaaaaaaa"), first.plusSeconds(600)));
        assertEquals(first.plusSeconds(600), find(7L, "i-0aaaaaaaaaaaaaaaa").getGoneAt());
    }

    private XpAgent find(Long accountId, String instanceId) {
        return agents.findByCloudAccountIdAndInstanceId(accountId, instanceId).orElseThrow();
    }

    private static XpAgent agent(Long accountId, String instanceId) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(accountId);
        a.setInstanceId(instanceId);
        a.setRegion("ap-south-1");
        a.setState("ACTIVE");
        a.setCollectionLevel("T1");
        return a;
    }
}
