package com.xammer.cloud.xampulse.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Reads the local dev stack under {@code deploy/xampulse} as text and pins its safety properties. */
class DeployFilesContractTest {
    private static final Path DIR = Path.of("../deploy/xampulse");

    private static String read(String rel) throws IOException {
        return Files.readString(DIR.resolve(rel), StandardCharsets.UTF_8);
    }

    @Test
    void composePublishesEveryPortOnLoopbackOnly() throws IOException {
        String compose = read("docker-compose.yml");
        Matcher m = Pattern.compile("(?m)^\\s*-\\s*\"([^\"]*:\\d+:\\d+)\"\\s*$").matcher(compose);
        int found = 0;
        while (m.find()) {
            found++;
            assertTrue(m.group(1).startsWith("127.0.0.1:"), "port not loopback-bound: " + m.group(1));
        }
        assertEquals(4, found, "8123, 9000, 4318 and the optional local edge on 8088");
        assertFalse(compose.contains("0.0.0.0:"));
    }

    @Test
    void imagesArePinnedAndOpenSource() throws IOException {
        String compose = read("docker-compose.yml");
        assertTrue(compose.contains("image: clickhouse/clickhouse-server:25."));
        assertTrue(compose.contains("image: otel/opentelemetry-collector-contrib:0."));
        assertFalse(compose.contains(":latest"));
    }

    @Test
    void noRealCredentialsCommitted() throws IOException {
        String compose = read("docker-compose.yml");
        String users = read("clickhouse/users.d/xampulse.xml");
        assertTrue(compose.contains("${XP_CH_WRITER_PASSWORD:?"), "compose must require the env var, not default it");
        assertTrue(users.contains("from_env=\"XP_CH_WRITER_PASSWORD\""));
        assertFalse(Pattern.compile("<password>[^<]+</password>").matcher(users).find());
        String env = read(".env.example");
        assertTrue(env.contains("dev-only"), "example passwords must be obviously dev-only");
        assertTrue(read(".gitignore").contains(".env"));
    }

    @Test
    void clickhouseAcceptsTheTenantSettingPrefix() throws IOException {
        assertTrue(read("clickhouse/config.d/xampulse.xml").contains("<custom_settings_prefixes>SQL_</custom_settings_prefixes>"));
    }

    @Test
    void gatewayStripsClientTrustedAttributesBeforeStampingThemFromHeaders() throws IOException {
        String gw = read("otel-gateway.yaml");
        assertTrue(gw.contains("include_metadata: true"));
        for (String key : new String[]{"xp.tenant_id", "xp.instance_id", "xp.retain_days", "xp.demo"}) {
            assertTrue(gw.contains("delete_key(attributes, \"" + key + "\")"), "not stripped: " + key);
            assertTrue(gw.contains("key: " + key), "not stamped: " + key);
        }
        assertTrue(gw.contains("from_context: x-xp-tenant"));
        assertTrue(gw.contains("create_schema: false"));
        int strip = gw.indexOf("transform/strip_client_xp, resource/stamp_trusted_xp");
        assertTrue(strip > 0, "strip must run before stamp in the pipelines");
        assertFalse(gw.matches("(?s).*password:\\s*[^$\\s].*"), "gateway password must come from the environment");
    }

    @Test
    void gatewayReadsTheLogLevelFromTheLineBecauseDockerSendsEverythingAsInfo() throws IOException {
        // Without this, container logs are all INFO: the container page's Error+ filter, the errors column and the
        // verdict would all say "no errors" on a container that is failing.
        String gw = read("otel-gateway.yaml");
        assertTrue(gw.contains("processors: [transform/strip_client_xp, resource/stamp_trusted_xp, transform/log_level, batch]"),
                "log_level must run in the logs pipeline, after the trusted attributes are stamped");
        int block = gw.indexOf("transform/log_level:");
        assertTrue(block > 0);
        String rules = gw.substring(block, gw.indexOf("\nservice:", block) > 0 ? gw.indexOf("\nservice:", block) : gw.length());
        for (String level : new String[]{"FATAL", "ERROR", "WARN"}) {
            assertTrue(rules.contains("\"" + level + "\""), "no rule sets " + level);
        }
        assertTrue(rules.contains("IsString(body)"), "only text bodies are parsed");
    }

    @Test
    void edgeProxyClearsTheDemoHeaderOnIngest() throws IOException {
        String nginx = Files.readString(Path.of("../api-gateway/nginx-prod.conf"), StandardCharsets.UTF_8);
        assertTrue(nginx.contains("proxy_set_header X-Xp-Demo \"\";"));
    }

    @Test
    void edgeProxyTurnsAnOverQuotaAuthAnswerIntoA429WithRetryAfter() throws IOException {
        String nginx = Files.readString(Path.of("../api-gateway/nginx-prod.conf"), StandardCharsets.UTF_8);
        assertTrue(nginx.contains("proxy_set_header X-Xp-Auth-Mode nginx;"));
        assertTrue(nginx.contains("error_page 403 = @xp_quota;"));
        int quota = nginx.indexOf("location @xp_quota");
        assertTrue(quota > 0);
        String block = nginx.substring(quota, nginx.indexOf('}', quota));
        assertTrue(block.contains("add_header Retry-After 300 always;"));
        assertTrue(block.contains("return 429;"));
        int auth = nginx.indexOf("location = /_xp_auth");
        String authBlock = nginx.substring(auth, nginx.indexOf('}', auth));
        assertTrue(authBlock.contains("include /etc/nginx/xampulse-secret.conf;"), "the secret include must stay in /_xp_auth");
    }

    /**
     * Without an explicit Host, nginx sends the upstream name (xamops_service) and Tomcat rejects the underscore with
     * 400, which auth_request turns into a 500 for every ingest request. Pinned for prod and the local edge.
     */
    @Test
    void theAuthSubrequestSetsAHostTomcatAccepts() throws IOException {
        for (String conf : new String[] {
                Files.readString(Path.of("../api-gateway/nginx-prod.conf"), StandardCharsets.UTF_8),
                read("nginx/local-edge.conf.template")}) {
            int auth = conf.indexOf("location = /_xp_auth");
            assertTrue(auth >= 0);
            String authBlock = conf.substring(auth, conf.indexOf('}', auth));
            assertTrue(authBlock.contains("proxy_set_header Host $host;"), "/_xp_auth must set Host");
        }
    }

    /**
     * UAT: ClickHouse and the gateway on their own box, the app host's nginx and backend pointed at it. Pins what keeps
     * that safe: ports published on the box's private IP only, memory caps, the narrow tenant-setting prefix,
     * passwords only from the environment, the same edge protections as prod, and nothing started on the app host.
     */
    @Test
    void uatXamPulseBoxListensPrivatelyStaysInsideItsMemoryAndTheEdgeKeepsProdProtections() throws IOException {
        String box = read("uat/setup-clickhouse-host.sh");
        assertTrue(box.contains("-p \"$BIND_IP:8123:8123\"") && box.contains("-p \"$BIND_IP:4318:4318\""), "published on the private IP");
        assertEquals(2, Pattern.compile("\\s-p\\s+\"").matcher(box).results().count(), "8123 and 4318 only (9000 stays inside)");
        assertFalse(Pattern.compile("\\s-p\\s+(0\\.0\\.0\\.0:)?[0-9]").matcher(box).find(), "never on all interfaces");
        assertTrue(box.contains("--memory=2560m --memory-swap=2560m"), "ClickHouse is capped");
        assertTrue(box.contains("--ip \"$CH_IP\"") && box.contains("--add-host \"clickhouse:$CH_IP\""),
                "the gateway reaches ClickHouse at a fixed address, without Docker's name lookup (it failed on UAT's box)");
        assertTrue(box.contains("s#tcp://clickhouse:9000#tcp://$CH_IP:9000#"), "the gateway's config names ClickHouse by address");
        assertTrue(box.contains("--memory=384m --memory-swap=384m"), "the gateway is capped");
        assertTrue(box.contains("CH_IMAGE=clickhouse/clickhouse-server:25.") && box.contains("GW_IMAGE=otel/opentelemetry-collector-contrib:0."));
        assertFalse(box.contains(":latest"));

        String app = read("uat/setup-app-host.sh");
        assertFalse(Pattern.compile("^\\s*docker run", Pattern.MULTILINE).matcher(app).find(), "nothing runs on the app host");
        assertTrue(app.contains("nginx -t") && app.contains("cat \"$BACKUP\" > \"$CONF\""), "a config nginx rejects is rolled back");
        assertTrue(app.contains("XAMPULSE_CLICKHOUSE_URL=jdbc:clickhouse://$XP_CH_HOST:8123/xampulse"));

        // The agent's installer deletes /opt/xampulse on a host it is told not to watch: settings live elsewhere.
        for (String script : new String[] {box, app}) {
            assertTrue(script.contains("DIR=${XP_DIR:-/etc/xamops-xampulse}"), "settings must stay out of the agent's /opt/xampulse");
        }
        String ci = Files.readString(Path.of("../.github/workflows/ci-cd.yml"), StandardCharsets.UTF_8);
        assertTrue(ci.contains("for f in /etc/xamops-xampulse/backend.env "), "the deploy reads the settings from /etc/xamops-xampulse first");

        String config = read("uat/clickhouse/config.d/xampulse-uat.xml");
        assertTrue(config.contains("<custom_settings_prefixes>SQL_xp_</custom_settings_prefixes>"));
        assertTrue(config.contains("<max_server_memory_usage>2147483648</max_server_memory_usage>"));
        String users = read("uat/clickhouse/users.d/xampulse-uat.xml");
        assertTrue(users.contains("from_env=\"XP_CH_WRITER_PASSWORD\""));
        assertFalse(Pattern.compile("<password>[^<]+</password>").matcher(users).find());
        assertFalse(users.contains("::/0"), "the writer is reachable from private networks only");

        String edge = read("uat/nginx-xampulse.conf.template");
        assertTrue(edge.contains("proxy_set_header X-Xp-Internal \"__XP_INTERNAL_SECRET__\";"), "the secret is filled in on the host");
        assertFalse(edge.matches("(?s).*X-Xp-Internal \"[0-9a-f]{16,}\".*"));
        int auth = edge.indexOf("location = /_xp_auth");
        assertTrue(edge.substring(auth, edge.indexOf('}', auth)).contains("proxy_set_header Host $host;"));
        for (String must : new String[] {"proxy_set_header X-Xp-Demo \"\";", "proxy_set_header X-Xp-Auth-Mode nginx;",
                "error_page 403 = @xp_quota;", "return 429;", "proxy_set_header X-Xp-Tenant $xp_tenant;",
                "proxy_pass http://__XP_GATEWAY__/;"}) {
            assertTrue(edge.contains(must), "UAT ingest route lacks: " + must);
        }
    }

    @Test
    void localEdgeIsOptionalLoopbackOnlyAndTakesTheSecretFromTheEnvironment() throws IOException {
        String compose = read("docker-compose.yml");
        assertTrue(compose.contains("profiles: [\"edge\"]"), "the edge must not start with a plain `docker compose up`");
        assertTrue(compose.contains("\"127.0.0.1:8088:8088\""));
        String edge = read("nginx/local-edge.conf.template");
        assertTrue(edge.contains("proxy_set_header X-Xp-Internal \"${XP_INTERNAL_SECRET}\";"), "secret comes from .env, never the repo");
        assertTrue(edge.contains("proxy_set_header X-Xp-Tenant $xp_tenant;"), "client tenant headers are overwritten");
        assertFalse(read(".env.example").matches("(?s).*XP_INTERNAL_SECRET=[0-9a-f]{16,}.*"), ".env.example must not carry a secret");
    }
    @Test
    void demoSeederIsOffByDefaultAndLoopbackOnly() throws IOException {
        String seeder = read("demo/xp_demo_seed.py");
        assertTrue(seeder.contains("XAMPULSE_DEMO_ENABLED"));
        assertTrue(seeder.contains("is_loopback"));
        assertTrue(seeder.contains("demo seeding is OFF"));
        assertTrue(seeder.contains("X-Xp-Demo"));
        assertFalse(read("docker-compose.yml").toLowerCase().contains("demo"), "the stack must never seed demo data by itself");
    }
}
