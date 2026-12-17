package xpec2receiver

import (
	"errors"
	"net/url"
	"strings"
	"time"

	"go.opentelemetry.io/collector/scraper/scraperhelper"
)

// Config for the xampulse_ec2 receiver.
type Config struct {
	scraperhelper.ControllerConfig `mapstructure:",squash"`

	// PSI reads /proc/pressure/{cpu,memory,io}.
	PSI bool `mapstructure:"psi"`
	// ENA reads the allowance counters from the ethtool statistics of interfaces whose driver is listed in
	// ENADrivers (default: the Elastic Network Adapter driver, "ena").
	ENA        bool     `mapstructure:"ena"`
	ENADrivers []string `mapstructure:"ena_drivers"`
	// IMDS reads Spot interruption, rebalance and scheduled maintenance notices from the instance metadata service.
	IMDS         bool          `mapstructure:"imds"`
	IMDSEndpoint string        `mapstructure:"imds_endpoint"`
	IMDSTimeout  time.Duration `mapstructure:"imds_timeout"`
	// AzureEvents reads Azure Scheduled Events from the same metadata address instead (an Azure VM), and reports
	// them as the same notices: Spot evictions, and reboots, redeploys, freezes and deletions as maintenance.
	AzureEvents bool `mapstructure:"azure_events"`
	// Listen reads the listening sockets from /proc/net (for the exposure check: what a security group could expose).
	Listen bool `mapstructure:"listen"`
	// Connections reads the established TCP connections of every network namespace (containers too) and the
	// process holding each, from /proc/net and /proc/<pid>/fd: who this host talks to.
	Connections bool `mapstructure:"connections"`
	// DockerEndpoint is the Docker Engine API, used to name the containers at either end of a connection. Empty
	// disables it; an unreachable socket only means containers are not named.
	DockerEndpoint string `mapstructure:"docker_endpoint"`
	// Kernel reads the OS limits from /proc: open file handles, local ports in use, TCP retransmissions and
	// listen-queue overflows. ProcessFiles adds each process near its own open-file limit (reads /proc/<pid>/fd).
	Kernel       bool `mapstructure:"kernel"`
	ProcessFiles bool `mapstructure:"process_files"`
	// JVM reads each Java process's HotSpot performance counters (heap, garbage collection, threads) from its
	// /tmp/hsperfdata_<user>/<pid> file, containers included. Nothing attaches to the JVM.
	JVM bool `mapstructure:"jvm"`
	// Memory reads where the host's RAM goes (/proc/meminfo) and which containers and programs hold it, in RAM and in
	// swap (/proc/<pid>/status). Nothing is read from a process's memory.
	Memory bool `mapstructure:"memory"`
	// DiskUsage measures what fills each local filesystem, as du -x does, every DiskUsageInterval in the background:
	// folder and file names and sizes only, rate-limited, and Docker's own accounting for its data root.
	DiskUsage         bool          `mapstructure:"disk_usage"`
	DiskUsageInterval time.Duration `mapstructure:"disk_usage_interval"`
	// ProcRoot is where /proc is mounted (tests, or a collector running in a container with the host's /proc).
	ProcRoot string `mapstructure:"proc_root"`
}

func defaultConfig() *Config {
	cc := scraperhelper.NewDefaultControllerConfig()
	cc.CollectionInterval = 30 * time.Second
	return &Config{
		ControllerConfig:  cc,
		PSI:               true,
		ENA:               true,
		ENADrivers:        []string{"ena"},
		IMDS:              true,
		Listen:            true,
		Connections:       true,
		DockerEndpoint:    "unix:///var/run/docker.sock",
		Kernel:            true,
		ProcessFiles:      true,
		JVM:               true,
		Memory:            true,
		DiskUsage:         true,
		DiskUsageInterval: 15 * time.Minute,
		IMDSEndpoint:      "http://169.254.169.254",
		IMDSTimeout:       time.Second,
		ProcRoot:          "/proc",
	}
}

// Validate rejects configurations that could never work, so a bad rendered config fails at start-up, not silently.
func (c *Config) Validate() error {
	if c.IMDS && c.AzureEvents {
		return errors.New("imds and azure_events are for different clouds: enable one")
	}
	if c.IMDS || c.AzureEvents {
		u, err := url.Parse(c.IMDSEndpoint)
		if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
			return errors.New("imds_endpoint must be an http(s) URL")
		}
		if c.IMDSTimeout <= 0 || c.IMDSTimeout > 10*time.Second {
			return errors.New("imds_timeout must be between 0 and 10s")
		}
	}
	if (c.PSI || c.Listen || c.Connections || c.Kernel || c.JVM || c.Memory || c.DiskUsage) && !strings.HasPrefix(c.ProcRoot, "/") {
		return errors.New("proc_root must be an absolute path")
	}
	if c.DockerEndpoint != "" && !strings.HasPrefix(c.DockerEndpoint, "unix:///") {
		return errors.New("docker_endpoint must be a unix:/// socket path")
	}
	if c.DiskUsage && (c.DiskUsageInterval < time.Minute || c.DiskUsageInterval > 24*time.Hour) {
		return errors.New("disk_usage_interval must be between 1m and 24h")
	}
	if c.ENA && len(c.ENADrivers) == 0 {
		return errors.New("ena_drivers must list at least one driver when ena is enabled")
	}
	return nil
}
