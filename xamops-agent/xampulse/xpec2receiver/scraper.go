package xpec2receiver

import (
	"bufio"
	"context"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"go.opentelemetry.io/collector/component"
	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.opentelemetry.io/collector/pdata/pmetric"
	"go.uber.org/zap"
)

const scopeName = "github.com/xamops/agent/xampulse/xpec2receiver"

// Metric names (see doc.go).
const (
	MetricPressureStall     = "xp.pressure.stall_time"
	MetricENAExceeded       = "xp.ena.allowance_exceeded"
	MetricENAConntrackAvail = "xp.ena.conntrack_allowance_available"
	MetricSpotInterruption  = "xp.ec2.spot.interruption"
	MetricRebalance         = "xp.ec2.rebalance_recommendation"
	MetricMaintenance       = "xp.ec2.maintenance.scheduled"
)

type imdsReader interface {
	state(ctx context.Context) (imdsState, error)
}

type sources struct {
	psi      func(procRoot string) ([]psiSample, error)
	listen   func(procRoot string) ([]listenSocket, error)
	conns    func(procRoot string) ([]connection, map[string]string, error)
	kernel   func(procRoot string, processes bool) (kernelStats, error)
	jvms     func(procRoot string) ([]jvmSample, error)
	memory   func(procRoot string) (memorySample, error)
	disk     func(ctx context.Context) diskResult
	stats    statsSource
	imds     imdsReader
	bootTime func(procRoot string) (time.Time, error)
	now      func() time.Time
}

// noticeSource is where Spot and maintenance notices come from: Azure Scheduled Events on an Azure VM, EC2's
// metadata service otherwise.
func noticeSource(c *Config) imdsReader {
	if c.AzureEvents {
		return newAzureEventsClient(c.IMDSEndpoint, c.IMDSTimeout)
	}
	return newIMDSClient(c.IMDSEndpoint, c.IMDSTimeout)
}

func defaultSources(c *Config) sources {
	docker := newDockerClient(c.DockerEndpoint)
	return sources{
		psi:      readPSI,
		listen:   readListening,
		conns:    connectionsWithDocker(docker),
		kernel:   readKernel,
		jvms:     func(procRoot string) ([]jvmSample, error) { return readJVMs(procRoot, docker.containers()) },
		memory:   func(procRoot string) (memorySample, error) { return readMemory(procRoot, docker.containers()) },
		disk:     func(ctx context.Context) diskResult { return scanDisk(ctx, defaultDiskEnv(c, docker)) },
		stats:    defaultStatsSource(),
		imds:     noticeSource(c),
		bootTime: readBootTime,
		now:      time.Now,
	}
}

type ec2Scraper struct {
	cfg    *Config
	log    *zap.Logger
	src    sources
	start  pcommon.Timestamp
	status map[string]string // last reported state per source, so each change is logged once

	// The disk scan runs in the background, at most one at a time; its result is emitted by the next scrape.
	begun          time.Time
	diskFirstDelay time.Duration
	diskCtx        context.Context
	diskStop       context.CancelFunc
	diskWG         sync.WaitGroup
	diskMu         sync.Mutex
	diskRunning    bool
	diskLast       time.Time
	diskReady      *diskResult
}

func newEC2Scraper(cfg *Config, log *zap.Logger, src sources) *ec2Scraper {
	return &ec2Scraper{cfg: cfg, log: log, src: src, status: map[string]string{}, diskFirstDelay: diskFirstDelay}
}

// begin is the scraper's StartFunc: counters are stamped with the boot time they count from.
func (s *ec2Scraper) begin(context.Context, component.Host) error {
	t, err := s.src.bootTime(s.cfg.ProcRoot)
	if err != nil {
		t = s.src.now()
	}
	s.start = pcommon.NewTimestampFromTime(t)
	s.begun = s.src.now()
	s.diskCtx, s.diskStop = context.WithCancel(context.Background())
	return nil
}

// end is the scraper's ShutdownFunc: a disk scan in progress stops at its next entry.
func (s *ec2Scraper) end(ctx context.Context) error {
	if s.diskStop != nil {
		s.diskStop()
	}
	done := make(chan struct{})
	go func() {
		s.diskWG.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-ctx.Done():
	}
	return nil
}

// report logs a source's state only when it changes ("ok", "unavailable: ...", "error: ...").
func (s *ec2Scraper) report(source, state string, err error) {
	if s.status[source] == state {
		return
	}
	s.status[source] = state
	switch {
	case state == "ok":
		s.log.Info("xampulse_ec2 source is reporting", zap.String("source", source))
	case strings.HasPrefix(state, "unavailable"):
		s.log.Info("xampulse_ec2 source not available on this host", zap.String("source", source), zap.String("reason", state))
	default:
		s.log.Warn("xampulse_ec2 source failed", zap.String("source", source), zap.Error(err))
	}
}

// scrape never returns an error: one source failing must not drop the others' points.
func (s *ec2Scraper) scrape(ctx context.Context) (pmetric.Metrics, error) {
	md := pmetric.NewMetrics()
	sm := md.ResourceMetrics().AppendEmpty().ScopeMetrics().AppendEmpty()
	sm.Scope().SetName(scopeName)
	now := pcommon.NewTimestampFromTime(s.src.now())
	if s.start == 0 {
		s.start = now
	}
	if s.cfg.PSI {
		s.scrapePSI(sm, now)
	}
	if s.cfg.ENA {
		s.scrapeENA(sm, now)
	}
	if s.cfg.IMDS || s.cfg.AzureEvents {
		s.scrapeIMDS(ctx, sm, now)
	}
	var procByInode map[string]string
	if s.cfg.Connections && s.src.conns != nil {
		procByInode = s.scrapeConnections(sm, now)
	}
	if s.cfg.Listen && s.src.listen != nil {
		s.scrapeListening(sm, now, procByInode)
	}
	if s.cfg.Kernel && s.src.kernel != nil {
		s.scrapeKernel(sm, now)
	}
	if s.cfg.JVM && s.src.jvms != nil {
		s.scrapeJVM(sm, now)
	}
	if s.cfg.Memory && s.src.memory != nil {
		s.scrapeMemory(sm, now)
	}
	if s.cfg.DiskUsage && s.src.disk != nil {
		s.scrapeDisk(sm)
	}
	return md, nil
}

// scrapeDisk starts a disk scan when one is due and emits the last one that finished, once.
func (s *ec2Scraper) scrapeDisk(sm pmetric.ScopeMetrics) {
	now := s.src.now()
	s.diskMu.Lock()
	ready := s.diskReady
	s.diskReady = nil
	due := s.diskCtx != nil && !s.diskRunning && s.diskCtx.Err() == nil &&
		((s.diskLast.IsZero() && now.Sub(s.begun) >= s.diskFirstDelay) ||
			(!s.diskLast.IsZero() && now.Sub(s.diskLast) >= s.cfg.DiskUsageInterval))
	if due {
		s.diskRunning, s.diskLast = true, now
		s.diskWG.Add(1)
	}
	s.diskMu.Unlock()
	if due {
		go func() {
			defer s.diskWG.Done()
			r := s.src.disk(s.diskCtx)
			s.diskMu.Lock()
			s.diskReady, s.diskRunning = &r, false
			s.diskMu.Unlock()
		}()
	}
	if ready == nil {
		return
	}
	switch {
	case ready.Err != nil && len(ready.Mounts) == 0 && ready.Docker == nil:
		s.report("disk", "error: "+ready.Err.Error(), ready.Err)
	case len(ready.Mounts) == 0 && ready.Docker == nil:
		s.report("disk", "unavailable: no local data filesystem the agent can measure", nil)
	default:
		s.report("disk", "ok", nil)
		s.emitDisk(sm, *ready)
	}
}

// scrapeKernel emits the OS-limit gauges and counters. Each source is reported only when it was read.
func (s *ec2Scraper) scrapeKernel(sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	k, err := s.src.kernel(s.cfg.ProcRoot, s.cfg.ProcessFiles)
	if err != nil {
		s.report("kernel", "error: "+err.Error(), err)
		return
	}
	s.report("kernel", "ok", nil)
	gauge := func(m pmetric.Metric, v float64, attrs ...string) {
		dp := m.Gauge().DataPoints().AppendEmpty()
		dp.SetTimestamp(now)
		dp.SetDoubleValue(v)
		for i := 0; i+1 < len(attrs); i += 2 {
			dp.Attributes().PutStr(attrs[i], attrs[i+1])
		}
	}
	sum := func(m pmetric.Metric, v float64, key, val string) {
		dp := m.Sum().DataPoints().AppendEmpty()
		dp.SetStartTimestamp(s.start)
		dp.SetTimestamp(now)
		dp.SetDoubleValue(v)
		dp.Attributes().PutStr(key, val)
	}
	if k.HaveFiles {
		m := newGauge(sm, MetricFileHandles, "{file}", "Open file handles in the whole system, and the system limit (fs.file-max).")
		gauge(m, k.FilesAllocated, "state", "allocated")
		gauge(m, k.FileMax, "state", "max")
	}
	if len(k.Processes) > 0 {
		m := newGauge(sm, MetricProcessFiles, "{file}", "Open files of a process holding at least half of its own open-file limit.")
		for _, p := range k.Processes {
			gauge(m, p.Open, "pid", strconv.Itoa(p.PID), "name", p.Name, "limit", strconv.FormatFloat(p.Limit, 'f', -1, 64))
		}
	}
	if k.HavePorts {
		m := newGauge(sm, MetricLocalPorts, "{port}", "Local TCP ports in use inside the ephemeral range, and the size of the range.")
		gauge(m, k.PortsUsed, "state", "used")
		gauge(m, k.PortsRange, "state", "range")
	}
	if k.HaveTCP {
		m := newSum(sm, MetricTCPSegments, "{segment}", "TCP segments sent, and segments sent again (retransmitted), since boot.")
		sum(m, k.OutSegs, "type", "out")
		sum(m, k.RetransSegs, "type", "retrans")
	}
	if k.HaveListen {
		m := newSum(sm, MetricListenQueue, "{connection}", "Connections dropped because a listen queue was full, since boot.")
		sum(m, k.ListenOverflows, "event", "overflow")
		sum(m, k.ListenDrops, "event", "drop")
	}
}

// scrapeConnections emits the established connections and returns the process of each socket inode (or nil).
func (s *ec2Scraper) scrapeConnections(sm pmetric.ScopeMetrics, now pcommon.Timestamp) map[string]string {
	conns, owners, err := s.src.conns(s.cfg.ProcRoot)
	if err != nil {
		s.report("connections", "error: "+err.Error(), err)
		return nil
	}
	s.report("connections", "ok", nil)
	if len(conns) == 0 {
		return owners
	}
	m := newGauge(sm, MetricConnections, "{connection}", "Established TCP connections, per direction, process, peer and port.")
	for _, c := range conns {
		dp := m.Gauge().DataPoints().AppendEmpty()
		dp.SetTimestamp(now)
		dp.SetDoubleValue(float64(c.Count))
		dp.Attributes().PutStr("direction", c.Direction)
		dp.Attributes().PutStr("process", c.Process)
		dp.Attributes().PutStr("peer", c.PeerAddress)
		dp.Attributes().PutStr("port", strconv.Itoa(c.Port))
		if c.PeerProcess != "" {
			dp.Attributes().PutStr("peer_process", c.PeerProcess)
		}
		if c.Container != "" {
			dp.Attributes().PutStr("container", c.Container)
		}
		if c.PeerContainer != "" {
			dp.Attributes().PutStr("peer_container", c.PeerContainer)
		}
	}
	return owners
}

func (s *ec2Scraper) scrapeListening(sm pmetric.ScopeMetrics, now pcommon.Timestamp, procByInode map[string]string) {
	socks, err := s.src.listen(s.cfg.ProcRoot)
	if err != nil {
		s.report("listen", "error: "+err.Error(), err)
		return
	}
	s.report("listen", "ok", nil)
	m := newGauge(sm, MetricListening, "{socket}", "A listening socket (TCP) or bound UDP socket below the ephemeral range.")
	for _, l := range socks {
		dp := m.Gauge().DataPoints().AppendEmpty()
		dp.SetTimestamp(now)
		dp.SetDoubleValue(1)
		dp.Attributes().PutStr("protocol", l.Protocol)
		dp.Attributes().PutStr("port", strconv.Itoa(l.Port))
		dp.Attributes().PutStr("bind", l.Bind)
		dp.Attributes().PutStr("address", l.Address)
		if p := procByInode[l.Inode]; p != "" {
			dp.Attributes().PutStr("process", p)
		}
	}
}

func (s *ec2Scraper) scrapePSI(sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	samples, err := s.src.psi(s.cfg.ProcRoot)
	switch {
	case errors.Is(err, os.ErrNotExist):
		s.report("psi", "unavailable: kernel has no /proc/pressure (PSI disabled)", nil)
		return
	case err != nil && len(samples) == 0:
		s.report("psi", "error: "+err.Error(), err)
		return
	}
	s.report("psi", "ok", nil)
	m := newSum(sm, MetricPressureStall, "s", "Total time tasks were stalled waiting for the resource (PSI).")
	for _, p := range samples {
		dp := m.Sum().DataPoints().AppendEmpty()
		dp.SetStartTimestamp(s.start)
		dp.SetTimestamp(now)
		dp.SetDoubleValue(float64(p.TotalUS) / 1e6)
		dp.Attributes().PutStr("resource", p.Resource)
		dp.Attributes().PutStr("level", p.Level)
	}
}

func (s *ec2Scraper) scrapeENA(sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	nics, err := s.src.stats(s.cfg.ENADrivers)
	if err != nil && len(nics) == 0 {
		s.report("ena", "error: "+err.Error(), err)
		return
	}
	if len(nics) == 0 {
		s.report("ena", "unavailable: no interface uses the ENA driver", nil)
		return
	}
	var exceeded, avail pmetric.Metric
	found := false
	sort.Slice(nics, func(i, j int) bool { return nics[i].Device < nics[j].Device })
	for _, nic := range nics {
		names := make([]string, 0, len(enaAllowances))
		for k := range enaAllowances {
			names = append(names, k)
		}
		sort.Strings(names)
		for _, stat := range names {
			v, ok := nic.Stats[stat]
			if !ok {
				continue
			}
			if !found {
				exceeded = newSum(sm, MetricENAExceeded, "{packet}", "Packets queued or dropped because the instance exceeded an ENA allowance.")
				found = true
			}
			dp := exceeded.Sum().DataPoints().AppendEmpty()
			dp.SetStartTimestamp(s.start)
			dp.SetTimestamp(now)
			dp.SetIntValue(int64(v))
			dp.Attributes().PutStr("device", nic.Device)
			dp.Attributes().PutStr("allowance", enaAllowances[stat])
		}
		if v, ok := nic.Stats[enaConntrackAvailable]; ok {
			if avail == (pmetric.Metric{}) {
				avail = sm.Metrics().AppendEmpty()
				avail.SetName(MetricENAConntrackAvail)
				avail.SetUnit("{connection}")
				avail.SetDescription("Tracked connections the instance can still open before reaching its conntrack allowance.")
				avail.SetEmptyGauge()
			}
			dp := avail.Gauge().DataPoints().AppendEmpty()
			dp.SetTimestamp(now)
			dp.SetIntValue(int64(v))
			dp.Attributes().PutStr("device", nic.Device)
		}
	}
	if !found {
		// Older ENA drivers do not expose the allowance counters.
		s.report("ena", "unavailable: the ENA driver does not report allowance counters (update the ENA driver)", nil)
		return
	}
	s.report("ena", "ok", nil)
}

func (s *ec2Scraper) scrapeIMDS(ctx context.Context, sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	source, service := "imds", "instance metadata service"
	if s.cfg.AzureEvents {
		source, service = "scheduled_events", "Azure metadata service"
	}
	st, err := s.src.imds.state(ctx)
	if errors.Is(err, errNotEC2) {
		s.report(source, "unavailable: "+service+" did not answer", nil)
		return
	}
	if errors.Is(err, errAzureEventsStarting) {
		s.report(source, "unavailable: Azure is turning on Scheduled Events for this VM (the first request takes up to two minutes)", nil)
		return
	}
	if err != nil {
		s.report(source, "error: "+err.Error(), err)
		return
	}
	s.report(source, "ok", nil)
	g := newGauge(sm, MetricSpotInterruption, "1", "1 while EC2 has issued a Spot interruption notice for this instance.")
	dp := g.Gauge().DataPoints().AppendEmpty()
	dp.SetTimestamp(now)
	if st.SpotAction != "" {
		dp.SetIntValue(1)
		dp.Attributes().PutStr("action", st.SpotAction)
		dp.Attributes().PutStr("time", st.SpotTime)
	} else {
		dp.SetIntValue(0)
	}
	g = newGauge(sm, MetricRebalance, "1", "1 while EC2 recommends rebalancing this Spot Instance (elevated interruption risk).")
	dp = g.Gauge().DataPoints().AppendEmpty()
	dp.SetTimestamp(now)
	if st.RebalanceNotice != "" {
		dp.SetIntValue(1)
		dp.Attributes().PutStr("notice_time", st.RebalanceNotice)
	} else {
		dp.SetIntValue(0)
	}
	g = newGauge(sm, MetricMaintenance, "{event}", "Active scheduled maintenance events for this instance.")
	dp = g.Gauge().DataPoints().AppendEmpty()
	dp.SetTimestamp(now)
	dp.SetIntValue(int64(st.ScheduledActive))
	if st.ScheduledEarliest != "" {
		dp.Attributes().PutStr("not_before", st.ScheduledEarliest)
	}
}

func newSum(sm pmetric.ScopeMetrics, name, unit, desc string) pmetric.Metric {
	m := sm.Metrics().AppendEmpty()
	m.SetName(name)
	m.SetUnit(unit)
	m.SetDescription(desc)
	sum := m.SetEmptySum()
	sum.SetIsMonotonic(true)
	sum.SetAggregationTemporality(pmetric.AggregationTemporalityCumulative)
	return m
}

func newGauge(sm pmetric.ScopeMetrics, name, unit, desc string) pmetric.Metric {
	m := sm.Metrics().AppendEmpty()
	m.SetName(name)
	m.SetUnit(unit)
	m.SetDescription(desc)
	m.SetEmptyGauge()
	return m
}

// readBootTime reads btime from /proc/stat: PSI totals and ENA counters both count from boot.
func readBootTime(procRoot string) (time.Time, error) {
	f, err := os.Open(filepath.Join(procRoot, "stat"))
	if err != nil {
		return time.Time{}, err
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		if v, ok := strings.CutPrefix(sc.Text(), "btime "); ok {
			n, err := strconv.ParseInt(strings.TrimSpace(v), 10, 64)
			if err != nil {
				return time.Time{}, err
			}
			return time.Unix(n, 0), nil
		}
	}
	return time.Time{}, errors.New("no btime in stat")
}

// connectionsWithDocker reads connections with the containers Docker reports (none when d is nil or unreachable).
func connectionsWithDocker(d *dockerClient) func(procRoot string) ([]connection, map[string]string, error) {
	return func(procRoot string) ([]connection, map[string]string, error) {
		return readConnections(procRoot, d.containers())
	}
}
