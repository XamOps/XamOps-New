package com.xammer.cloud.service.faq;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureFaqMatcherTest {

    private FeatureFaqMatcher matcher;

    @BeforeEach
    void setUp() {
        matcher = new FeatureFaqMatcher();
    }

    @Test
    void match_returnsEntry_whenExactLabelPhrasePresent() {
        Optional<FeatureFaqEntry> result = matcher.match("what does disk rightsizing do?");

        assertThat(result).isPresent();
        assertThat(result.get().tabKey()).isEqualTo("finops-disk-rightsizing");
    }

    @Test
    void match_isCaseAndPunctuationInsensitive() {
        Optional<FeatureFaqEntry> result = matcher.match("WHAT DOES DISK RIGHTSIZING DO?!?!");

        assertThat(result).isPresent();
        assertThat(result.get().tabKey()).isEqualTo("finops-disk-rightsizing");
    }

    @Test
    void match_returnsEntry_whenEnoughKeywordsPresentWithoutExactLabel() {
        // "gp2" + "gp3" + "unattached" = 3 keyword hits, no label phrase — above threshold.
        Optional<FeatureFaqEntry> result = matcher.match("can you resize my gp2 volume to gp3, it's unattached");

        assertThat(result).isPresent();
        assertThat(result.get().tabKey()).isEqualTo("finops-disk-rightsizing");
    }

    @Test
    void match_returnsEmpty_whenBelowMinimumScore() {
        // "cost" alone is a single keyword hit (score 1) on multiple entries — below threshold of 2.
        Optional<FeatureFaqEntry> result = matcher.match("cost");

        assertThat(result).isEmpty();
    }

    @Test
    void match_returnsEmpty_whenTopScoreIsTiedBetweenTwoEntries() {
        // "Alerts" (secops-alerts) and "Setup" (sre-setup) are both bare tab labels —
        // a message naming both ties at the label-match score with no differentiating
        // keywords, so the matcher must not guess.
        Optional<FeatureFaqEntry> result = matcher.match("what do alerts and setup do");

        assertThat(result).isEmpty();
    }

    @Test
    void match_breaksTie_whenOneEntryHasAdditionalKeywordHits() {
        // Ties on the "alerts" and "setup" label matches, but "cloudguard" is a
        // secops-alerts-only keyword, pushing its score above sre-setup.
        Optional<FeatureFaqEntry> result = matcher.match("what do the cloudguard alerts and setup tabs do");

        assertThat(result).isPresent();
        assertThat(result.get().tabKey()).isEqualTo("secops-alerts");
    }

    @Test
    void match_returnsEmpty_forBlankOrNullMessage() {
        assertThat(matcher.match("")).isEmpty();
        assertThat(matcher.match("   ")).isEmpty();
        assertThat(matcher.match(null)).isEmpty();
    }

    @Test
    void match_returnsEmpty_forUnrelatedFreeTextMessage() {
        Optional<FeatureFaqEntry> result = matcher.match("hi, my invoice for last month looks wrong, can someone check?");

        assertThat(result).isEmpty();
    }

    @Test
    void match_doesNotFalsePositiveOnShortKeywordSubstring() {
        // Regression: "ri" is a finops-reservations keyword. Before the word-boundary
        // fix, it matched as a raw substring inside "security", combining with the
        // legitimate "coverage" keyword hit to reach MIN_SCORE and produce a wrong,
        // non-tied auto-answer about Reservations.
        Optional<FeatureFaqEntry> result = matcher.match("is there a security coverage issue on my account");

        assertThat(result).isEmpty();
    }

    @Test
    void match_returnsEntry_whenCompoundBrandLabelIsTypedWithSpacing() {
        // Regression: a bare "xamsecure" (one word) label match requires the exact
        // one-word form. Real users type it spaced ("xam secure"), which previously
        // only earned +1 from a keyword (below MIN_SCORE). The label check must also
        // recognize the camelCase-boundary-spaced form to earn the +3 label bonus.
        assertThat(matcher.match("What is xam secure?").map(FeatureFaqEntry::tabKey))
                .contains("secops-xamsecure");
        assertThat(matcher.match("tell me about auto spotting").map(FeatureFaqEntry::tabKey))
                .contains("finops-autospotting");
        assertThat(matcher.match("what does cloud sitter do").map(FeatureFaqEntry::tabKey))
                .contains("finops-cloudsitter");
        assertThat(matcher.match("what is db ops").map(FeatureFaqEntry::tabKey))
                .contains("cloudops-dbops");
    }
}
