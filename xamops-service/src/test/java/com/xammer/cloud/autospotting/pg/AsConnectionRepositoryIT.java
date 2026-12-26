package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.domain.converter.EncryptedStringConverter;
import com.xammer.cloud.service.EncryptionService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The {@code feature_connection} table as the repository uses it (design 12): one row per account and feature, the
 * ExternalId stored as the converter's ciphertext and read back as the original, and a delete by account id.
 * The table is the real migrated one; the entity's {@link EncryptedStringConverter} is applied to the values.
 */
@Tag("containers")
class AsConnectionRepositoryIT {
    private static final String KEY_B64 = "K13FNAPVAx9eUT0oJTI2jOL8JDcj3FUkUWSRVgoXSd0=";

    @SuppressWarnings("unchecked")
    private static EncryptedStringConverter converter() {
        EncryptionService encryption = new EncryptionService();
        ReflectionTestUtils.setField(encryption, "secretKeyString", KEY_B64);
        ReflectionTestUtils.invokeMethod(encryption, "init");
        ObjectProvider<EncryptionService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(encryption);
        return new EncryptedStringConverter(provider);
    }

    private static void account(JdbcTemplate jdbc, long id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("account_name", "acct-" + id);
        row.put("status", "CONNECTED");
        row.put("provider", "AWS");
        row.put("client_id", 1L);
        PgHarness.insertRow(jdbc, "cloud_account", row);
    }

    @Test
    void roundTripsTheEncryptedExternalIdAndEnforcesOneRowPerAccount() {
        EncryptedStringConverter converter = converter();
        try (PgHarness.Database db = PgHarness.hibernateBase(jdbc -> {
            jdbc.execute("DROP TABLE IF EXISTS feature_connection");
            Map<String, Object> client = new LinkedHashMap<>();
            client.put("id", 1L);
            PgHarness.insertRow(jdbc, "client", client);
            account(jdbc, 1L);
            account(jdbc, 2L);
        })) {
            JdbcTemplate jdbc = db.jdbc();
            jdbc.execute(PgHarness.migration(FeatureConnectionMigrationIT.VERSION).sql());
            String secret = "ext-id-0123456789";
            String insert = "INSERT INTO feature_connection (cloud_account_id, feature, state, role_name, stack_name,"
                    + " external_id) VALUES (?, 'AUTOSPOTTING', 'PENDING', 'XamOpsAutoSpottingRole',"
                    + " 'XamOps-AutoSpotting-a', ?)";
            jdbc.update(insert, 1L, converter.convertToDatabaseColumn(secret));

            String stored = jdbc.queryForObject(
                    "SELECT external_id FROM feature_connection WHERE cloud_account_id = 1", String.class);
            assertThat(stored).isNotEqualTo(secret).doesNotContain(secret);
            assertThat(converter.convertToEntityAttribute(stored)).isEqualTo(secret);

            assertThatThrownBy(() -> jdbc.update(insert, 1L, converter.convertToDatabaseColumn("other")))
                    .isInstanceOf(DataIntegrityViolationException.class);

            jdbc.update(insert, 2L, converter.convertToDatabaseColumn("second"));
            assertThat(jdbc.update("DELETE FROM feature_connection WHERE cloud_account_id = 1")).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM feature_connection", Integer.class)).isEqualTo(1);
        }
    }
}
