package com.xammer.cloud.service.kytte;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The setup a customer's developer follows to connect one agent: Kytte's Python SDK (aigie), the ingest URL
 * and the agent key. Built from XamOps config only; nothing here calls Kytte. When {@code key} is null the
 * snippets carry a placeholder, because a key is shown only once, when it is created.
 */
public final class KytteSdkSetup {

    /** The SDK version xamai-trace-bridge runs against (xamai-trace-bridge/requirements.txt). */
    public static final String SDK_PACKAGE = "aigie==0.14.4";
    public static final String KEY_PLACEHOLDER = "<agent key shown once when it was created>";

    private KytteSdkSetup() {
    }

    public static Map<String, String> build(String ingestUrl, String agentName, String key) {
        String token = key == null ? KEY_PLACEHOLDER : key;
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ingestUrl", ingestUrl);
        out.put("agentName", agentName);
        out.put("install", "pip install " + SDK_PACKAGE);
        out.put("env", "KYTTE_URL=" + ingestUrl + "\nKYTTE_TOKEN=" + token + "\nKYTTE_AGENT_NAME=" + agentName);
        out.put("python", String.join("\n",
                "import os",
                "from aigie import Aigie",
                "",
                "client = Aigie(",
                "    kytte_url=os.environ[\"KYTTE_URL\"],",
                "    kytte_token=os.environ[\"KYTTE_TOKEN\"],",
                "    agent_name=os.environ.get(\"KYTTE_AGENT_NAME\", \"" + agentName + "\"),",
                ")",
                "await client.initialize()"));
        return out;
    }
}
