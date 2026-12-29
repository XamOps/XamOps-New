package com.xammer.cloud.onboarding;
import com.xammer.cloud.service.autospotting.aws.AsOnlyCapabilities;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The published template location and the version the backend asks for must agree, or a customer's quick-create link
 * points at a template that is not there (blocker 6). Static: reads the template and the properties files, no AWS call.
 * {@code scripts/publish-autospotting-only-template.sh} checks the same facts before it uploads.
 */
class AsOnlyTemplatePublishTest {
    private static final Path CLOUDFORMATION = Path.of("..", "cloudformation");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Pattern PLACEHOLDER = Pattern.compile("^\\$\\{[^:}]+(?::(.*))?}$");
    private static final Pattern VERSION_IN_URL = Pattern.compile(".*/autospotting-only/([^/]+)/([^/]+)$");

    private static String templateVersion() throws IOException {
        for (String line : Files.readAllLines(CLOUDFORMATION.resolve("xamops-autospotting-only-role.yml"), StandardCharsets.UTF_8)) {
            Matcher m = Pattern.compile("^    TemplateVersion:\\s*(\\S+)\\s*$").matcher(line);
            if (m.matches()) {
                return m.group(1);
            }
        }
        throw new IllegalStateException("no Metadata.XamOps.TemplateVersion in the template");
    }

    private static Properties load(String profile) throws IOException {
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(RESOURCES.resolve("application-" + profile + ".properties"), StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return p;
    }

    private static String defaultOf(String raw) {
        if (raw == null) {
            return "";
        }
        Matcher m = PLACEHOLDER.matcher(raw.trim());
        return m.matches() ? (m.group(1) == null ? "" : m.group(1).trim()) : raw.trim();
    }

    @Test
    void theTemplateVersionIsTheOneTheBackendRequires() throws IOException {
        assertThat(templateVersion()).isEqualTo(AsOnlyCapabilities.MINIMUM_VERSION)
                .isEqualTo(AsOnlyCapabilities.latestVersion());
    }

    @Test
    void everyProfileThatNamesATemplateUrlPointsAtTheTemplateVersionAndFile() throws IOException {
        String version = templateVersion();
        for (String profile : List.of("uat", "preprod", "prod")) {
            Properties p = load(profile);
            String main = defaultOf(p.getProperty("autospotting.only.template-url"));
            String nested = defaultOf(p.getProperty("autospotting.only.events-template-url"));
            if (profile.equals("uat")) {
                assertThat(main).as("uat main template url").isNotBlank();
                assertThat(nested).as("uat events template url").isNotBlank();
            }
            if (!main.isBlank()) {
                Matcher m = VERSION_IN_URL.matcher(main);
                assertThat(m.matches()).as(profile + " main url " + main).isTrue();
                assertThat(m.group(1)).as(profile + " main url version").isEqualTo(version);
                assertThat(m.group(2)).isEqualTo("xamops-autospotting-only-role.yml");
                assertThat(main).startsWith("https://").contains(".s3.ap-south-1.amazonaws.com/");
            }
            if (!nested.isBlank()) {
                Matcher m = VERSION_IN_URL.matcher(nested);
                assertThat(m.matches()).as(profile + " events url " + nested).isTrue();
                assertThat(m.group(1)).as(profile + " events url version").isEqualTo(version);
                assertThat(m.group(2)).isEqualTo("xamops-autospotting-events-nested.yaml");
            }
        }
    }

    @Test
    void prodAndPreprodNameTheUrlsButLeaveThemBlankAndNeverSetTheFlag() throws IOException {
        for (String profile : List.of("preprod", "prod")) {
            Properties p = load(profile);
            assertThat(p.stringPropertyNames()).as(profile).contains("autospotting.only.template-url",
                    "autospotting.only.events-template-url", "autospotting.only.principal-role-arn");
            assertThat(defaultOf(p.getProperty("autospotting.only.template-url"))).isBlank();
            assertThat(p.getProperty("autospotting.only.enabled")).as(profile + " does not set the flag").isNull();
        }
    }

    @Test
    void thePublishScriptIsDryRunByDefaultAndOnlyUploadsWithApply() throws IOException {
        String script = Files.readString(Path.of("..", "scripts", "publish-autospotting-only-template.sh"), StandardCharsets.UTF_8);
        assertThat(script).contains("if [[ \"$APPLY\" != \"--apply\" ]]");
        // the first aws call comes after the dry-run exit
        assertThat(script.indexOf("aws s3")).isGreaterThan(script.indexOf("Dry run: nothing was uploaded"));
        assertThat(script.indexOf("aws s3api")).isGreaterThan(script.indexOf("Dry run: nothing was uploaded"));
        assertThat(script).contains("never overwritten");
    }
}
