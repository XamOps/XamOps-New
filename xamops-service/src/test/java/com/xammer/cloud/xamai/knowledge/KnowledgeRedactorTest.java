package com.xammer.cloud.xamai.knowledge;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KnowledgeRedactorTest {

    @Test
    void awsAccessKeyIdsAreRedacted() {
        assertThat(KnowledgeRedactor.redact("used AKIAABCDEFGHIJKLMNOP and ASIAABCDEFGHIJKLMNOP"))
                .isEqualTo("used [redacted] and [redacted]");
    }

    @Test
    void keyValueSecretsKeepTheKeyName() {
        assertThat(KnowledgeRedactor.redact("aws_secret_access_key = wJalrXUtnFEMI/K7MDENG"))
                .isEqualTo("aws_secret_access_key = [redacted]");
        assertThat(KnowledgeRedactor.redact("password: hunter2 and pwd=abc"))
                .isEqualTo("password: [redacted] and pwd=[redacted]");
        assertThat(KnowledgeRedactor.redact("api_key=123 apikey:456 api-key = 789"))
                .isEqualTo("api_key=[redacted] apikey:[redacted] api-key = [redacted]");
        assertThat(KnowledgeRedactor.redact("client_secret=xyz token=abc secret: s3"))
                .isEqualTo("client_secret=[redacted] token=[redacted] secret: [redacted]");
        assertThat(KnowledgeRedactor.redact("{\"password\":\"p\"}")).isEqualTo("{\"password\":[redacted]");
    }

    @Test
    void bearerTokensAreRedacted() {
        assertThat(KnowledgeRedactor.redact("Authorization: Bearer abcdefgh12345678"))
                .isEqualTo("Authorization: Bearer [redacted]");
    }

    @Test
    void jwtsAreRedacted() {
        assertThat(KnowledgeRedactor.redact("jwt eyJhbGciOi.eyJzdWIiOiIx.SflKxwRJSMeKKF2QT4fw end"))
                .isEqualTo("jwt [redacted] end");
    }

    @Test
    void privateKeyBlocksAreRedacted() {
        String pem = "key:\n-----BEGIN RSA PRIVATE KEY-----\nMIIEow\nIBAAKC\n-----END RSA PRIVATE KEY-----\ndone";
        assertThat(KnowledgeRedactor.redact(pem)).isEqualTo("key:\n[redacted]\ndone");
    }

    @Test
    void credentialsInUrlsAreRedacted() {
        assertThat(KnowledgeRedactor.redact("postgres://admin:s3cret@db.internal:5432/app"))
                .isEqualTo("postgres://[redacted]@db.internal:5432/app");
    }

    @Test
    void slackAndGithubTokensAreRedacted() {
        assertThat(KnowledgeRedactor.redact("xoxb-1234567890-abc ghp_abcdefghijKLMNOP gho_0123456789ab github_pat_11AAAAAAA_bbbb"))
                .isEqualTo("[redacted] [redacted] [redacted] [redacted]");
    }

    @Test
    void textWithoutSecretsPassesThroughUnchanged() {
        String plain = "Nginx ran out of worker connections on web-1; raised worker_connections to 4096 and reloaded. "
                + "Tokens per minute stayed flat. See https://example.com/runbook.";
        assertThat(KnowledgeRedactor.redact(plain)).isEqualTo(plain);
        assertThat(KnowledgeRedactor.redact(null)).isNull();
    }

    @Test
    void capsClipWithAnEllipsisAndBlankBecomesNull() {
        String longText = "a".repeat(KnowledgeRedactor.CAUSE_MAX + 50);
        String capped = KnowledgeRedactor.cap(longText, KnowledgeRedactor.CAUSE_MAX);
        assertThat(capped).hasSize(KnowledgeRedactor.CAUSE_MAX).endsWith("…");
        assertThat(KnowledgeRedactor.cap("  short  ", KnowledgeRedactor.TITLE_MAX)).isEqualTo("short");
        assertThat(KnowledgeRedactor.cap("   ", KnowledgeRedactor.TITLE_MAX)).isNull();
        assertThat(KnowledgeRedactor.cap("b".repeat(5000), KnowledgeRedactor.FIX_MAX)).hasSize(4000);
        assertThat(KnowledgeRedactor.cap("c".repeat(300), KnowledgeRedactor.TITLE_MAX)).hasSize(200);
        assertThat(KnowledgeRedactor.clip("abc", 10)).isEqualTo("abc");
    }

    @Test
    void stripHtmlKeepsTheText() {
        assertThat(KnowledgeRedactor.stripHtml("<p>Disk &amp; CPU</p><script>alert(1)</script><br>full <b>now</b>"))
                .isEqualTo("Disk & CPU\nfull now");
    }
}
