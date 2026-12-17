// Package xampulse is the XamPulse agent: it proves the instance identity to XamOps without any stored key,
// keeps short-lived tokens, renders the OpenTelemetry Collector configuration, supervises the collector and
// reports its health. JSON names match the Java records in com.xammer.cloud.xampulse.dto.agent.
package xampulse

// StsRequest is a SigV4-signed sts:GetCallerIdentity request that the server replays to STS.
type StsRequest struct {
	URL     string              `json:"url"`
	Method  string              `json:"method"`
	Headers map[string][]string `json:"headers"`
	Body    string              `json:"body"`
}

// EnrollChallengeRequest asks for a nonce. An EC2 agent sends its region; an Azure agent sends Provider "azure"
// instead (its location is read from Azure after its proof checks out).
type EnrollChallengeRequest struct {
	Region   string `json:"region,omitempty"`
	Provider string `json:"provider,omitempty"`
}

type EnrollChallengeResponse struct {
	Nonce        string `json:"nonce"`
	ExpiresInSec int    `json:"expiresInSec"`
}

// EnrollRequest proves the server's nonce. An EC2 agent sends StsRequest; an Azure agent sends Provider "azure" and
// Attestation (the attested document's PKCS#7 signature), with its location as Region (a hint only).
type EnrollRequest struct {
	Nonce        string      `json:"nonce"`
	Region       string      `json:"region"`
	StsRequest   *StsRequest `json:"stsRequest,omitempty"`
	AgentVersion string      `json:"agentVersion"`
	OS           string      `json:"os"`
	Arch         string      `json:"arch"`
	Hostname     string      `json:"hostname"`
	Provider     string      `json:"provider,omitempty"`
	Attestation  string      `json:"attestation,omitempty"`
}

type EnrollResponse struct {
	AccessToken  string      `json:"accessToken"`
	RefreshToken string      `json:"refreshToken"`
	ExpiresAt    string      `json:"expiresAt"`
	Config       AgentConfig `json:"config"`
}

// EnrollPending is the body of a 202 answer: the server has not seen the instance in scope yet.
type EnrollPending struct {
	RetryAfterSec int    `json:"retryAfterSec"`
	Reason        string `json:"reason"`
}

type RefreshRequest struct {
	RefreshToken string `json:"refreshToken"`
}

type TokenPair struct {
	AccessToken  string `json:"accessToken"`
	RefreshToken string `json:"refreshToken"`
	ExpiresAt    string `json:"expiresAt"`
}

type QueueStatus struct {
	Bytes   int64 `json:"bytes"`
	Dropped int64 `json:"dropped"`
}

type SourceStatus struct {
	Source string `json:"source"`
	State  string `json:"state"`
	Error  string `json:"error,omitempty"`
}

type HeartbeatRequest struct {
	AgentVersion     string         `json:"agentVersion"`
	CollectorVersion string         `json:"collectorVersion"`
	UptimeSec        int64          `json:"uptimeSec"`
	Queue            QueueStatus    `json:"queue"`
	SourcesStatus    []SourceStatus `json:"sourcesStatus"`
	Errors           []string       `json:"errors"`
	// DNSNames: names apps on this host looked up and the addresses they got (new or still in use since the last
	// heartbeat), so the APM map can name an HTTPS API the tracer saw only as an IP.
	DNSNames []DNSName `json:"dnsNames,omitempty"`
}

// Commands the server may return on a heartbeat.
const (
	CommandNone         = "NONE"
	CommandReloadConfig = "RELOAD_CONFIG"
	CommandUpgrade      = "UPGRADE"
	CommandUninstall    = "UNINSTALL"
)

type HeartbeatResponse struct {
	Command       string `json:"command"`
	ConfigVersion int64  `json:"configVersion"`
	UpgradeTo     string `json:"upgradeTo,omitempty"`
}

type Source struct {
	Kind      string   `json:"kind"` // SYSTEM, DOCKER, CUSTOM
	Paths     []string `json:"paths"`
	Parser    string   `json:"parser,omitempty"`
	Multiline string   `json:"multiline,omitempty"` // regular expression that starts a new record
}

type RedactionRule struct {
	Rule        string `json:"rule"`
	Pattern     string `json:"pattern"`
	Replacement string `json:"replacement"`
}

type Limits struct {
	MaxBytesPerSec int64 `json:"maxBytesPerSec"`
	QueueMaxBytes  int64 `json:"queueMaxBytes"`
}

// AgentConfig is the desired collection setup. Level T0 = metrics only, T1 = metrics and logs, T2 = also per-process metrics.
type AgentConfig struct {
	ConfigVersion int64           `json:"configVersion"`
	Level         string          `json:"level"`
	Sources       []Source        `json:"sources"`
	Redaction     []RedactionRule `json:"redaction"`
	Limits        Limits          `json:"limits"`
	GatewayURL    string          `json:"gatewayUrl"`
}
