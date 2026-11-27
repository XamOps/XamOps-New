import React from 'react';
import '../../../styles/xampulse-apm.css';

/** How to send traces, for the empty state and Setup. */
export const TraceSetupHelp: React.FC = () => (
  <div className="xp-apm-help">
    <p>Apps send OpenTelemetry traces to the XamPulse agent on their own host (agent 1.5.0 and later, collection level T1 or T2).
      Nothing else to install on the XamPulse side, and nothing is sent until an app sends spans.</p>
    <ul>
      <li><strong>Java</strong> (no code changes): download <code>opentelemetry-javaagent.jar</code> from the OpenTelemetry Java
        instrumentation releases and start the JVM with <code>-javaagent:/path/opentelemetry-javaagent.jar</code>.</li>
      <li><strong>Node.js, Python, .NET, Go</strong>: the OpenTelemetry SDK or auto-instrumentation for the language, with the same settings.</li>
    </ul>
    <pre className="xp-span__code">{`OTEL_SERVICE_NAME=orders-api
# an app on the host itself
OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318
# an app in a Docker container: the host's bridge address
OTEL_EXPORTER_OTLP_ENDPOINT=http://172.17.0.1:4318
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
# logs and metrics already come from the agent
OTEL_LOGS_EXPORTER=none
OTEL_METRICS_EXPORTER=none`}</pre>
    <p className="xp-muted" style={{ fontSize: 12 }}>In Docker Compose, <code>extra_hosts: ["host.docker.internal:host-gateway"]</code> lets a container use
      <code> http://host.docker.internal:4318</code>. A host firewall (ufw) must let containers reach port 4318 on the bridge.
      URL query strings and command lines are removed on the host, and the account's redaction rules mask span attributes and
      exception messages as they do log lines. To link logs to traces, print the trace id in the log pattern
      (logback: <code>trace_id=%X{'{'}trace_id{'}'}</code>).</p>
  </div>
);

export default TraceSetupHelp;
