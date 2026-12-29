package com.xammer.cloud.xampulse.service.alert.channel;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ChatCardTest {

    private static final String ID = "i-0abc1234def567890";

    private static Notification n(String kind, String severity, String hostName) {
        return new Notification(kind, "High CPU", "body", severity, 7L, ID, 42L, "/xampulse/alerts?incident=42",
                Instant.parse("2026-12-29T10:05:31Z"), hostName);
    }

    @Test
    void statusLabels() {
        assertEquals("FIRED", ChatCard.status("FIRED"));
        assertEquals("RECOVERED", ChatCard.status("RESOLVED"));
        assertEquals("ACKED", ChatCard.status("ACKED"));
        assertEquals("RESOLVED", ChatCard.status("INCIDENT_RESOLVED"));
        assertEquals("TEST", ChatCard.status("TEST"));
    }

    @Test
    void colourFollowsStateThenSeverity() {
        assertEquals("#D92D20", ChatCard.colorHex(n("FIRED", "CRITICAL", null)));
        assertEquals("#D92D20", ChatCard.colorHex(n("FIRED", "HIGH", null)));
        assertEquals("#F79009", ChatCard.colorHex(n("FIRED", "MEDIUM", null)));
        assertEquals("#667085", ChatCard.colorHex(n("FIRED", "LOW", null)));
        assertEquals("#12B76A", ChatCard.colorHex(n("RESOLVED", "CRITICAL", null)));
        assertEquals("#12B76A", ChatCard.colorHex(n("INCIDENT_RESOLVED", "HIGH", null)));
        assertEquals("#667085", ChatCard.colorHex(n("ACKED", "CRITICAL", null)));
        assertEquals("attention", ChatCard.teamsColor(n("FIRED", "HIGH", null)));
        assertEquals("warning", ChatCard.teamsColor(n("FIRED", "MEDIUM", null)));
        assertEquals("good", ChatCard.teamsColor(n("RESOLVED", "HIGH", null)));
        assertEquals("default", ChatCard.teamsColor(n("ACKED", "HIGH", null)));
        assertEquals("default", ChatCard.teamsColor(n("FIRED", "LOW", null)));
    }

    @Test
    void headlinePutsTheHostFirst() {
        assertEquals("web-prod-1 (" + ID + ") \u2014 High CPU", ChatCard.headline(n("FIRED", "HIGH", "web-prod-1")));
        assertEquals(ID + " \u2014 High CPU", ChatCard.headline(n("FIRED", "HIGH", null)));
        Notification noHost = new Notification("FIRED", "Error rate", "b", "HIGH", 7L, "checkout-service", 1L, null, null);
        assertEquals("Error rate", ChatCard.headline(noHost));
    }

    @Test
    void whenAndLabels() {
        assertEquals("2026-12-29 10:05 UTC", ChatCard.when(n("FIRED", "HIGH", null)));
        assertEquals("Opened", ChatCard.timeLabel("FIRED"));
        assertEquals("Opened", ChatCard.timeLabel("TEST"));
        assertEquals("Updated", ChatCard.timeLabel("ACKED"));
        assertEquals("7", ChatCard.account(n("FIRED", "HIGH", null)));
        assertEquals("XamPulse \u00b7 incident #42", ChatCard.context(n("FIRED", "HIGH", null)));
    }

    @Test
    void absoluteLinkRules() {
        assertEquals("https://live.xamops.com/xampulse/alerts?incident=42",
                ChatCard.absoluteLink("https://live.xamops.com/", "/xampulse/alerts?incident=42"));
        assertEquals("https://live.xamops.com/x", ChatCard.absoluteLink("https://live.xamops.com", "/x"));
        assertNull(ChatCard.absoluteLink("", "/x"));
        assertNull(ChatCard.absoluteLink(null, "/x"));
        assertEquals("https://other.example.com/y", ChatCard.absoluteLink(null, "https://other.example.com/y"));
        assertNull(ChatCard.absoluteLink("https://live.xamops.com", "javascript:alert(1)"));
        assertNull(ChatCard.absoluteLink("https://live.xamops.com", "http://plain.example.com"));
        assertNull(ChatCard.absoluteLink("https://live.xamops.com", null));
    }

    @Test
    void escapesAndTruncation() {
        assertEquals("&lt;!channel&gt; &amp; co", ChatCard.slackEscape("<!channel> & co"));
        assertEquals("&lt;b&gt;&quot;x&quot;&lt;/b&gt;", ChatCard.htmlEscape("<b>\"x\"</b>"));
        assertEquals("\\[x\\](https://evil)", ChatCard.markdownEscape("[x](https://evil)"));
        assertEquals("\\*\\_#`~>\\\\", ChatCard.markdownEscape("*_#`~>\\"));
        assertEquals("web-prod-1 (i-0abc)", ChatCard.markdownEscape("web-prod-1 (i-0abc)"), "plain text in Adaptive Cards");
        assertEquals("\\- a\n 12\\. b\nc - d 3. e", ChatCard.markdownEscape("- a\n 12. b\nc - d 3. e"),
                "list markers only at the start of a line");
        assertEquals("abc", ChatCard.truncate("abc", 3));
        assertEquals("ab\u2026", ChatCard.truncate("abcd", 3));
        assertEquals("", ChatCard.truncate(null, 3));
    }

    @Test
    void recentChangeHookIsEmptyForNow() {
        assertNull(ChatCard.recentChangeLine(n("FIRED", "HIGH", null)));
    }

    @Test
    void recentChangeHookReturnsTheAttachedLine() {
        String line = "Recent change: Deploy checkout-api v1.42 (12 min before)";
        assertEquals(line, ChatCard.recentChangeLine(n("FIRED", "HIGH", null).withRecentChange(line)));
        assertNull(ChatCard.recentChangeLine(n("FIRED", "HIGH", null).withRecentChange("  ")));
    }
}
