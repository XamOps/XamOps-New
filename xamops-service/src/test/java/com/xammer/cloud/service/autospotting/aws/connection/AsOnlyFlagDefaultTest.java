package com.xammer.cloud.service.autospotting.aws.connection;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * PD-AO-10: {@code autospotting.only.enabled} stays off in every environment until the flag-on blockers in
 * prod-readiness.md close. No committed profile may turn it on, neither as a literal nor as the default of a
 * placeholder ({@code ${AUTOSPOTTING_ONLY_ENABLED:true}}). Turning it on is an environment variable only.
 */
class AsOnlyFlagDefaultTest {
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final String KEY = "autospotting.only.enabled";
    /** A literal value, or the default of a placeholder `${VAR:default}`; a placeholder with no default resolves to nothing. */
    private static final Pattern PLACEHOLDER = Pattern.compile("^\\$\\{[^:}]+(?::([^}]*))?}$");
    static String effectiveDefault(String raw) {
        String v = raw.trim();
        Matcher m = PLACEHOLDER.matcher(v);
        if (m.matches()) return m.group(1) == null ? "" : m.group(1).trim();
        return v;
    }
    @Test
    void noProfileDefaultsTheFlagToTrue() throws IOException {
        List<Path> files;
        try (Stream<Path> s = Files.list(RESOURCES)) {
            files = s.filter(p -> p.getFileName().toString().matches("application.*\\.properties")).sorted().toList();
        }
        assertThat(files).as("profile files found").hasSizeGreaterThanOrEqualTo(4);
        for (Path f : files) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
            }
            String raw = p.getProperty(KEY);
            if (raw == null) continue;
            assertThat(effectiveDefault(raw)).as("%s in %s must default to false (PD-AO-10)", KEY, f.getFileName())
                    .isNotEqualToIgnoringCase("true");
        }
    }
    @Test
    void theParserSeesThroughPlaceholders() {
        assertThat(effectiveDefault("${AUTOSPOTTING_ONLY_ENABLED:true}")).isEqualTo("true");
        assertThat(effectiveDefault("${AUTOSPOTTING_ONLY_ENABLED:false}")).isEqualTo("false");
        assertThat(effectiveDefault("${AUTOSPOTTING_ONLY_ENABLED}")).isEmpty();
        assertThat(effectiveDefault(" TRUE ")).isEqualTo("TRUE");
    }
}
