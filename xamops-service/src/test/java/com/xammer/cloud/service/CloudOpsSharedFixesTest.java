package com.xammer.cloud.service;

import com.xammer.cloud.domain.CicdRunRecord;
import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.AIOPsDashboardDto.RoutingSavingsEntry;
import com.xammer.cloud.dto.cicd.JenkinsJobDto;
import com.xammer.cloud.repository.CicdNotificationConfigRepository;
import com.xammer.cloud.repository.CicdRunRecordRepository;
import com.xammer.cloud.repository.GitHubIntegrationConfigRepository;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import com.xammer.cloud.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Code Quality, CI/CD and AIOps defects shared by AWS and Azure. */
class CloudOpsSharedFixesTest {

    @Nested
    @DisplayName("SonarQube ratings")
    class Ratings {
        @Test
        @DisplayName("numeric ratings from the measures API become letters")
        void numericToLetter() {
            assertThat(SonarQubeService.ratingLetter("1.0")).isEqualTo("A");
            assertThat(SonarQubeService.ratingLetter("2.0")).isEqualTo("B");
            assertThat(SonarQubeService.ratingLetter("3")).isEqualTo("C");
            assertThat(SonarQubeService.ratingLetter("5.0")).isEqualTo("E");
        }

        @Test
        @DisplayName("letters are kept, and junk or empty values give no rating")
        void lettersAndJunk() {
            assertThat(SonarQubeService.ratingLetter("b")).isEqualTo("B");
            assertThat(SonarQubeService.ratingLetter("")).isNull();
            assertThat(SonarQubeService.ratingLetter(null)).isNull();
            assertThat(SonarQubeService.ratingLetter("7.0")).isNull();
            assertThat(SonarQubeService.ratingLetter("n/a")).isNull();
        }
    }

    @Nested
    @DisplayName("Jenkins run records")
    class JenkinsRuns {

        private final CicdRunRecordRepository runs = mock(CicdRunRecordRepository.class);
        private final JenkinsService jenkins = mock(JenkinsService.class);
        private final EncryptionService encryption = mock(EncryptionService.class);
        private final JenkinsIntegrationConfigRepository jenkinsConfigs = mock(JenkinsIntegrationConfigRepository.class);
        private final CicdSyncScheduler scheduler = new CicdSyncScheduler(
                mock(GitHubIntegrationConfigRepository.class), jenkinsConfigs, runs,
                mock(CicdStatusService.class), jenkins, encryption, mock(FailureCategoryResolver.class),
                mock(CicdNotificationService.class), mock(CicdNotificationConfigRepository.class),
                mock(UserRepository.class), mock(NotificationSentMarker.class));

        private JenkinsIntegrationConfig config() {
            User user = new User();
            user.setId(9L);
            JenkinsIntegrationConfig c = new JenkinsIntegrationConfig();
            c.setId(3L);
            c.setUser(user);
            c.setEncryptedApiToken("enc");
            return c;
        }

        private JenkinsJobDto job(String name, int build) {
            JenkinsJobDto.JenkinsBuild b = new JenkinsJobDto.JenkinsBuild();
            b.setNumber(build);
            b.setTimestamp(1_700_000_000_000L);
            JenkinsJobDto j = new JenkinsJobDto();
            j.setName(name);
            j.setColor("blue");
            j.setLastBuild(b);
            return j;
        }

        @Test
        @DisplayName("two jobs with the same build number get separate records")
        void sameBuildNumberDoesNotCollide() {
            JenkinsIntegrationConfig c = config();
            when(jenkinsConfigs.findByUserId(9L)).thenReturn(List.of(c));
            when(encryption.decrypt("enc")).thenReturn("token");
            when(jenkins.getJobs(c, "token")).thenReturn(List.of(job("api", 5), job("web", 5)));
            when(runs.findByConfigIdAndProviderAndRunId(any(), anyString(), anyString())).thenReturn(Optional.empty());

            scheduler.syncForUser(9L);

            ArgumentCaptor<CicdRunRecord> saved = ArgumentCaptor.forClass(CicdRunRecord.class);
            verify(runs, times(2)).save(saved.capture());
            assertThat(saved.getAllValues()).extracting(CicdRunRecord::getRunId)
                    .containsExactly("api#5", "web#5");
        }

        @Test
        @DisplayName("a row under the old number-only key for the same job is re-keyed, not duplicated")
        void legacyRowIsRekeyed() {
            JenkinsIntegrationConfig c = config();
            when(jenkinsConfigs.findByUserId(9L)).thenReturn(List.of(c));
            when(encryption.decrypt("enc")).thenReturn("token");
            when(jenkins.getJobs(c, "token")).thenReturn(List.of(job("api", 5)));
            CicdRunRecord legacy = new CicdRunRecord();
            legacy.setRunId("5");
            legacy.setWorkflowName("api");
            when(runs.findByConfigIdAndProviderAndRunId(3L, "JENKINS", "api#5")).thenReturn(Optional.empty());
            when(runs.findByConfigIdAndProviderAndRunId(3L, "JENKINS", "5")).thenReturn(Optional.of(legacy));

            scheduler.syncForUser(9L);

            verify(runs).save(legacy);
            assertThat(legacy.getRunId()).isEqualTo("api#5");
        }

        @Test
        @DisplayName("a legacy row belonging to another job is left alone")
        void otherJobsLegacyRowUntouched() {
            JenkinsIntegrationConfig c = config();
            when(jenkinsConfigs.findByUserId(9L)).thenReturn(List.of(c));
            when(encryption.decrypt("enc")).thenReturn("token");
            when(jenkins.getJobs(c, "token")).thenReturn(List.of(job("web", 5)));
            CicdRunRecord apiLegacy = new CicdRunRecord();
            apiLegacy.setRunId("5");
            apiLegacy.setWorkflowName("api");
            when(runs.findByConfigIdAndProviderAndRunId(3L, "JENKINS", "web#5")).thenReturn(Optional.empty());
            when(runs.findByConfigIdAndProviderAndRunId(3L, "JENKINS", "5")).thenReturn(Optional.of(apiLegacy));

            scheduler.syncForUser(9L);

            assertThat(apiLegacy.getRunId()).isEqualTo("5");
        }
    }

    @Nested
    @DisplayName("AIOps routing savings")
    class RoutingSavings {
        @Test
        @DisplayName("routed traffic is priced at the model it was routed away from")
        void savingsFromOriginalModel() {
            // 1M input + 1M output tokens: gpt-4o costs 2.50 + 10.00, gpt-4o-mini 0.15 + 0.60.
            double routedCost = LlmProxyService.estimateCost("gpt-4o-mini", 1_000_000, 1_000_000);
            List<Object[]> rows = new ArrayList<>();
            rows.add(new Object[]{"gpt-4o", "gpt-4o-mini", 10L, routedCost, 1_000_000L, 1_000_000L});
            List<RoutingSavingsEntry> entries = new ArrayList<>();

            AIOpsService.RoutingTotals totals = AIOpsService.routingTotals(rows, entries);

            assertThat(totals.actualSpend()).isCloseTo(0.75, within(1e-9));
            assertThat(totals.wouldHaveSpent()).isCloseTo(12.50, within(1e-9));
            assertThat(totals.savings()).isCloseTo(11.75, within(1e-9));
            assertThat(entries).hasSize(1);
        }

        @Test
        @DisplayName("an unpriced original model never counts as a saving")
        void unknownModelNoSaving() {
            List<Object[]> rows = new ArrayList<>();
            rows.add(new Object[]{"in-house-model", "gpt-4o-mini", 3L, 0.20, 1000L, 1000L});

            AIOpsService.RoutingTotals totals = AIOpsService.routingTotals(rows, new ArrayList<>());

            assertThat(totals.savings()).isZero();
            assertThat(totals.wouldHaveSpent()).isCloseTo(0.20, within(1e-9));
        }

        @Test
        @DisplayName("routing to a dearer model gives no negative saving")
        void noNegativeSavings() {
            double dearer = LlmProxyService.estimateCost("gpt-4o", 1_000_000, 0);
            List<Object[]> rows = new ArrayList<>();
            rows.add(new Object[]{"gpt-4o-mini", "gpt-4o", 1L, dearer, 1_000_000L, 0L});

            assertThat(AIOpsService.routingTotals(rows, new ArrayList<>()).savings()).isZero();
        }
    }
}
