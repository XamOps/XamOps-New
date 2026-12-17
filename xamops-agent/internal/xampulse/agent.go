package xampulse

import (
	"context"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

// Agent ties enrolment, token upkeep, config rendering, collector supervision and heartbeats together.
type Agent struct {
	Version       string
	ServerURL     string
	StateDir      string
	CollectorPath string
	// ReleaseBaseURL enables UPGRADE commands (optional).
	ReleaseBaseURL string
	// PinnedKeyPath is the release public key; empty means DefaultPinnedKeyPath. Without the file UPGRADE is ignored.
	PinnedKeyPath string
	Uninstaller   Uninstaller
	IMDS          Credentialer
	// Azure is the Azure metadata service, used on an Azure VM instead of IMDS.
	Azure AzureMetadata
	// Cloud is where the agent runs; empty means detect it once (see DetectCloud).
	Cloud Cloud
	// AssetTagPath is read to detect Azure; empty means DMIAssetTagPath.
	AssetTagPath string

	started time.Time
	mu      sync.Mutex
	cfg     AgentConfig
	// traces: the running collector config receives application traces (so 4317/4318 are its own, not taken).
	traces bool
	// tracesOff says why traces are not received although the collector could (reported in the heartbeat).
	tracesOff string
	// dns: the names apps looked up (see dnsnames.go); dnsOff says why they are not read, when they are not.
	dns    *DNSNames
	dnsOff string
}

func (a *Agent) store() TokenStore { return TokenStore{Dir: a.StateDir} }

// cloud is where the agent runs, detected on first use and kept for the life of the process. An agent without an
// Azure metadata client can only prove an EC2 identity, so it is AWS without looking (tests stay the same on any
// host: CI runners are themselves Azure VMs).
func (a *Agent) cloud() Cloud {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.Cloud == "" && a.Azure == nil {
		a.Cloud = CloudAWS
	}
	if a.Cloud == "" {
		path := a.AssetTagPath
		if path == "" {
			path = DMIAssetTagPath
		}
		a.Cloud = DetectCloud(path)
		if a.Cloud == CloudAzure {
			log.Printf("xampulse: running on an Azure VM")
		}
	}
	return a.Cloud
}

func (a *Agent) queueDir() string   { return filepath.Join(a.StateDir, "queue") }
func (a *Agent) configPath() string { return filepath.Join(a.StateDir, "collector.yaml") }

// EnsureEnrolled returns the initial config, enrolling when there are no stored tokens.
func (a *Agent) EnsureEnrolled(ctx context.Context) error {
	if _, err := a.store().Load(); err == nil {
		return nil
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	e := &Enroller{ServerURL: a.ServerURL, Cloud: a.cloud(), IMDS: a.IMDS, Azure: a.Azure, AgentVersion: a.Version}
	res, err := e.Enroll(ctx)
	if err != nil {
		return err
	}
	if err := a.store().Save(StoredTokens{AccessToken: res.AccessToken, RefreshToken: res.RefreshToken, ExpiresAt: res.ExpiresAt}); err != nil {
		return err
	}
	a.mu.Lock()
	a.cfg = res.Config
	a.mu.Unlock()
	return nil
}

// Run enrols if needed, starts the collector and reports until ctx ends or the server removes the agent.
// When the server refuses the stored credentials (rotation reuse, expiry) the agent proves its identity again once
// before giving up; a refusal there means the instance is no longer covered and the agent uninstalls itself.
// It returns ErrUninstalled after that so the caller can exit with ExitUninstalled.
func (a *Agent) Run(ctx context.Context) error {
	const maxReenrols = 3
	reenrols := 0
	for {
		err := a.runOnce(ctx)
		if !errors.Is(err, ErrRevoked) {
			return err
		}
		reenrols++
		if reenrols > maxReenrols {
			return a.handleAuthError(err)
		}
		log.Printf("xampulse: credentials refused; proving identity again (%d/%d)", reenrols, maxReenrols)
		_ = os.Remove(filepath.Join(a.StateDir, TokenFileName))
		_ = os.Remove(filepath.Join(a.StateDir, AccessTokenFileName))
		a.mu.Lock()
		a.cfg = AgentConfig{}
		a.mu.Unlock()
		if eerr := a.EnsureEnrolled(ctx); eerr != nil {
			return a.handleAuthError(eerr)
		}
	}
}

func (a *Agent) runOnce(ctx context.Context) error {
	a.started = time.Now()
	if IsDisabled(a.StateDir) {
		return fmt.Errorf("collection is disabled by %s", filepath.Join(a.StateDir, DisabledMarker))
	}
	if err := a.EnsureEnrolled(ctx); err != nil {
		return a.handleAuthError(err)
	}
	tokens := &TokenManager{Store: a.store(), ServerURL: a.ServerURL}
	api := &API{ServerURL: a.ServerURL, Tokens: tokens}

	if _, err := tokens.Access(ctx); err != nil {
		return err
	}
	a.mu.Lock()
	cfg := a.cfg
	a.mu.Unlock()
	if cfg.GatewayURL == "" { // restart of an enrolled agent: pull the config
		fetched, err := api.FetchConfig(ctx, 0)
		if err != nil {
			return err
		}
		if fetched == nil {
			return errors.New("server returned no config")
		}
		cfg = *fetched
		a.mu.Lock()
		a.cfg = cfg
		a.mu.Unlock()
	}

	sup := &Supervisor{BinaryFunc: a.collectorBinary, ConfigPath: a.configPath(), Stdout: os.Stdout, Stderr: os.Stderr}
	a.mu.Lock()
	a.traces = false // a new collector: the ports are checked again
	a.mu.Unlock()
	if err := a.render(sup, cfg); err != nil {
		return err
	}
	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	supDone := make(chan error, 1)
	go func() { supDone <- sup.Run(runCtx) }()
	// API names: the answers to the DNS lookups apps make, for the HTTPS calls a tracer sees only by IP.
	a.mu.Lock()
	if a.dns == nil {
		a.dns = NewDNSNames()
	}
	names := a.dns
	a.mu.Unlock()
	go func() {
		if err := WatchDNS(runCtx, names); err != nil {
			log.Printf("xampulse: %v", err)
			a.mu.Lock()
			a.dnsOff = err.Error()
			a.mu.Unlock()
		}
	}()
	// Containers send traces through the bridge forwarder; it forwards to the collector only while traces are on.
	bridge := &TraceBridge{Target: TraceHTTPAddr}
	go func() {
		for {
			a.mu.Lock()
			on := a.traces
			a.mu.Unlock()
			if on {
				bridge.Run(runCtx)
				return
			}
			select {
			case <-runCtx.Done():
				return
			case <-time.After(30 * time.Second):
			}
		}
	}()

	hbErr := api.Loop(runCtx, HeartbeatInterval, statusFunc(func(c context.Context) HeartbeatRequest {
		return a.status(c, sup)
	}), func(resp HeartbeatResponse) error {
		return a.onCommand(runCtx, api, sup, resp)
	})
	cancel()
	<-supDone
	if hbErr == nil || errors.Is(hbErr, context.Canceled) {
		return nil
	}
	return hbErr
}

type statusFunc func(ctx context.Context) HeartbeatRequest

func (f statusFunc) Status(ctx context.Context) HeartbeatRequest { return f(ctx) }

var errUninstalled = errors.New("xampulse: uninstalled by server")

// ErrUninstalled is returned by Run after the server asked the agent to remove itself.
var ErrUninstalled = errUninstalled

func (a *Agent) handleAuthError(err error) error {
	if errors.Is(err, ErrRevoked) || errors.Is(err, ErrNotInScope) {
		log.Printf("xampulse: %v; uninstalling", err)
		if uerr := a.Uninstaller.Uninstall(); uerr != nil {
			log.Printf("xampulse: uninstall: %v", uerr)
		}
		return ErrUninstalled
	}
	return err
}

func (a *Agent) collectorBinary() string {
	staged := filepath.Join(a.StateDir, "bin", fmt.Sprintf("xampulse-otelcol_linux_%s", runtime.GOARCH))
	if st, err := os.Stat(staged); err == nil && !st.IsDir() {
		return staged
	}
	return a.CollectorPath
}

func (a *Agent) render(sup *Supervisor, cfg AgentConfig) error {
	_, conntrackErr := os.Stat(ConntrackCountFile)
	has := collectorComponents(context.Background(), a.collectorBinary())
	a.mu.Lock()
	running := a.traces
	a.mu.Unlock()
	// A port another program holds would stop the whole collector, so traces are only received on free ports (or on
	// ports the running collector already holds for them).
	traces, off := false, ""
	if has(OTLPReceiverType) {
		traces = running || portsFree(TraceGRPCAddr, TraceHTTPAddr)
		if !traces {
			off = "application traces are off: " + TraceGRPCAddr + " or " + TraceHTTPAddr + " is in use by another program"
		}
	}
	data, err := RenderCollectorConfig(cfg, RenderOptions{
		QueueDir:        a.queueDir(),
		AccessTokenFile: a.store().AccessPath(),
		Conntrack:       conntrackErr == nil,
		EC2Receiver:     has(EC2ReceiverType),
		Azure:           a.cloud() == CloudAzure,
		FilterProcessor: has(FilterProcessorType),
		Traces:          traces,
	})
	if err != nil {
		return fmt.Errorf("render collector config: %w", err)
	}
	if err := sup.WriteConfig(data); err != nil {
		return err
	}
	a.mu.Lock()
	a.traces = traces && !strings.EqualFold(cfg.Level, "T0")
	a.tracesOff = off
	a.mu.Unlock()
	return nil
}

func (a *Agent) status(ctx context.Context, sup *Supervisor) HeartbeatRequest {
	var errs []string
	state := "RUNNING"
	if !sup.Healthy(ctx) {
		state = "UNHEALTHY"
		errs = append(errs, "collector health check failed")
	}
	a.mu.Lock()
	cfg := a.cfg
	if a.tracesOff != "" {
		errs = append(errs, a.tracesOff)
	}
	if a.dnsOff != "" {
		errs = append(errs, a.dnsOff)
	}
	names := a.dns
	a.mu.Unlock()
	var dnsNames []DNSName
	if names != nil {
		dnsNames = names.Drain()
	}
	var statuses []SourceStatus
	for _, s := range cfg.Sources {
		statuses = append(statuses, SourceStatus{Source: s.Kind, State: state})
	}
	return HeartbeatRequest{
		AgentVersion:     a.Version,
		CollectorVersion: "bundled",
		UptimeSec:        int64(time.Since(a.started).Seconds()),
		Queue:            QueueStatus{Bytes: QueueBytes(a.queueDir()), Dropped: DroppedItems(ctx, "")},
		SourcesStatus:    statuses,
		Errors:           errs,
		DNSNames:         dnsNames,
	}
}

func (a *Agent) onCommand(ctx context.Context, api *API, sup *Supervisor, resp HeartbeatResponse) error {
	switch resp.Command {
	case CommandReloadConfig:
		a.mu.Lock()
		have := a.cfg.ConfigVersion
		a.mu.Unlock()
		fetched, err := api.FetchConfig(ctx, have)
		if err != nil {
			return err
		}
		if fetched == nil {
			return nil
		}
		if err := a.render(sup, *fetched); err != nil {
			log.Printf("xampulse: keeping the previous config: %v", err)
			return nil
		}
		a.mu.Lock()
		a.cfg = *fetched
		a.mu.Unlock()
		sup.Reload()
	case CommandUpgrade:
		if a.ReleaseBaseURL == "" || resp.UpgradeTo == "" {
			log.Printf("xampulse: UPGRADE ignored (no release URL or version)")
			return nil
		}
		keyPath := a.PinnedKeyPath
		if keyPath == "" {
			keyPath = DefaultPinnedKeyPath
		}
		verify, err := LoadPinnedVerifier(keyPath)
		if err != nil {
			log.Printf("xampulse: UPGRADE ignored (pinned key unusable): %v", err)
			return nil
		}
		if verify == nil {
			log.Printf("xampulse: UPGRADE ignored (no pinned release key at %s); upgrades are manual", keyPath)
			return nil
		}
		u := &Updater{ReleaseBaseURL: a.ReleaseBaseURL, BinDir: filepath.Join(a.StateDir, "bin"), VerifySignature: verify}
		warn, err := u.Stage(ctx, resp.UpgradeTo, []string{
			fmt.Sprintf("xampulse-agent_linux_%s", runtime.GOARCH),
			fmt.Sprintf("xampulse-otelcol_linux_%s", runtime.GOARCH),
		})
		if err != nil {
			log.Printf("xampulse: upgrade not applied: %v", err)
			return nil
		}
		if warn != "" {
			log.Printf("xampulse: %s", warn)
		}
		sup.Reload() // picks up the staged collector; the agent binary is replaced on the next service start
	case CommandUninstall:
		if err := a.Uninstaller.Uninstall(); err != nil {
			log.Printf("xampulse: uninstall: %v", err)
		}
		return ErrUninstalled
	}
	return nil
}
