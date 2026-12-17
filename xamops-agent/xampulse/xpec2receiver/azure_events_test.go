package xpec2receiver

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"go.opentelemetry.io/collector/component/componenttest"
	"go.uber.org/zap"
)

// fakeAzureIMDS answers like Azure's metadata service: only with "Metadata: true", the VM's name as text, and the
// Scheduled Events document.
type fakeAzureIMDS struct {
	name     string
	events   atomic.Value // string
	calls    atomic.Int32
	firstLag time.Duration
}

func (f *fakeAzureIMDS) handler(t *testing.T) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Metadata") != "true" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		if r.Header.Get("X-aws-ec2-metadata-token") != "" || r.Method != http.MethodGet {
			t.Errorf("an AWS-style call reached the Azure metadata service: %s %s", r.Method, r.URL)
		}
		switch r.URL.Path {
		case "/metadata/instance/compute/name":
			if r.URL.Query().Get("format") != "text" {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			_, _ = w.Write([]byte(f.name))
		case "/metadata/scheduledevents":
			if f.calls.Add(1) == 1 && f.firstLag > 0 {
				time.Sleep(f.firstLag) // the first request turns the feature on
			}
			_, _ = w.Write([]byte(f.events.Load().(string)))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	})
}

const noEvents = `{"DocumentIncarnation":1,"Events":[]}`

// enabled waits until the background first request has finished.
func enabled(t *testing.T, c *azureEventsClient) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		c.mu.Lock()
		on, starting := c.enabled, c.starting
		c.mu.Unlock()
		if on {
			return
		}
		if !starting {
			t.Fatal("the first request failed")
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal("the first request did not finish")
}

func TestAzureEventsFirstRequestRunsInTheBackgroundThenEachScrapeAsks(t *testing.T) {
	f := &fakeAzureIMDS{name: "xp-web-1", firstLag: 200 * time.Millisecond}
	f.events.Store(noEvents)
	srv := httptest.NewServer(f.handler(t))
	defer srv.Close()
	c := newAzureEventsClient(srv.URL, time.Second)

	start := time.Now()
	if _, err := c.state(context.Background()); !errors.Is(err, errAzureEventsStarting) {
		t.Fatalf("the first scrape must not wait for the slow first request, got %v", err)
	}
	if time.Since(start) > 100*time.Millisecond {
		t.Fatal("the scrape waited")
	}
	if _, err := c.state(context.Background()); !errors.Is(err, errAzureEventsStarting) {
		t.Fatal("one first request at a time")
	}
	enabled(t, c)
	st, err := c.state(context.Background())
	if err != nil || st != (imdsState{}) {
		t.Fatalf("no events must read as zero: %+v %v", st, err)
	}
	f.events.Store(`{"DocumentIncarnation":2,"Events":[{"EventId":"e1","EventType":"Preempt","ResourceType":"VirtualMachine",
		"Resources":["xp-web-1"],"EventStatus":"Scheduled","NotBefore":"Thu, 17 Dec 2026 10:15:30 GMT"}]}`)
	st, err = c.state(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if st.SpotAction != "evict" || st.SpotTime != "2026-12-17T10:15:30Z" {
		t.Fatalf("a Spot eviction is read at once, not a scrape later: %+v", st)
	}
	if f.calls.Load() != 3 {
		t.Fatalf("scheduled events asked %d times", f.calls.Load())
	}
}

func TestAzureNoticesCountOnlyThisVmsUnfinishedEvents(t *testing.T) {
	doc := azureEventsDocument{Events: []azureEvent{
		{EventType: "Reboot", ResourceType: "VirtualMachine", Resources: []string{"other-vm"}, EventStatus: "Scheduled",
			NotBefore: "Thu, 17 Dec 2026 09:00:00 GMT"},
		{EventType: "Freeze", ResourceType: "VirtualMachine", Resources: []string{"other-vm", "XP-WEB-1"}, EventStatus: "Scheduled",
			NotBefore: "Thu, 17 Dec 2026 11:00:00 GMT"},
		{EventType: "Redeploy", ResourceType: "VirtualMachine", Resources: []string{"xp-web-1"}, EventStatus: "Scheduled",
			NotBefore: "Thu, 17 Dec 2026 10:30:00 GMT"},
		{EventType: "Terminate", ResourceType: "VirtualMachine", Resources: []string{"xp-web-1"}, EventStatus: "Started"},
		{EventType: "Reboot", ResourceType: "VirtualMachine", Resources: []string{"xp-web-1"}, EventStatus: "Completed",
			NotBefore: "Thu, 17 Dec 2026 08:00:00 GMT"},
	}}
	st := azureNotices(doc, "xp-web-1")
	want := imdsState{ScheduledActive: 3, ScheduledEarliest: "2026-12-17T10:30:00Z"}
	if st != want {
		t.Fatalf("got %+v want %+v", st, want)
	}
	if azureNotices(doc, "") != (imdsState{}) {
		t.Fatal("without the VM's name no event can be attributed to it")
	}
	odd := azureEventsDocument{Events: []azureEvent{{EventType: "Reboot", Resources: []string{"xp-web-1"}, EventStatus: "Scheduled",
		NotBefore: "2026-12-17 10:30"}}}
	if got := azureNotices(odd, "xp-web-1"); got.ScheduledActive != 1 || got.ScheduledEarliest != "2026-12-17 10:30" {
		t.Fatalf("a time in another format is passed on as it is: %+v", got)
	}
}

func TestAzureEventsHostWithoutTheMetadataServiceIsNotAskedAgainForAWhile(t *testing.T) {
	srv := httptest.NewServer(http.NotFoundHandler())
	srv.Close() // nothing listens there now
	c := newAzureEventsClient(srv.URL, 100*time.Millisecond)
	now := time.Unix(1_800_000_000, 0)
	c.now = func() time.Time { return now }
	_, _ = c.state(context.Background())
	deadline := time.Now().Add(5 * time.Second)
	for {
		c.mu.Lock()
		starting := c.starting
		c.mu.Unlock()
		if !starting {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the first request did not give up")
		}
		time.Sleep(10 * time.Millisecond)
	}
	if _, err := c.state(context.Background()); !errors.Is(err, errNotEC2) {
		t.Fatalf("want the service reported as not answering, got %v", err)
	}
	now = now.Add(azureEventsRetry + time.Second)
	if _, err := c.state(context.Background()); !errors.Is(err, errAzureEventsStarting) {
		t.Fatalf("asked again after five minutes, got %v", err)
	}
}

func TestAzureEventsAndEc2NoticesAreExclusive(t *testing.T) {
	c := defaultConfig()
	c.AzureEvents = true
	if err := c.Validate(); err == nil || !strings.Contains(err.Error(), "different clouds") {
		t.Fatalf("imds and azure_events together must be refused, got %v", err)
	}
	c.IMDS = false
	if err := c.Validate(); err != nil {
		t.Fatal(err)
	}
	if _, ok := noticeSource(c).(*azureEventsClient); !ok {
		t.Fatal("azure_events reads Azure Scheduled Events")
	}
	if _, ok := noticeSource(defaultConfig()).(*imdsClient); !ok {
		t.Fatal("the default stays EC2's metadata service")
	}
	tr := newAzureEventsClient("http://169.254.169.254", time.Second).http.Transport.(*http.Transport)
	if tr.Proxy != nil {
		t.Fatal("the Azure metadata service must never be reached through a proxy")
	}
}

func TestScrapeOnAzureEmitsTheSameNoticeGauges(t *testing.T) {
	cfg := defaultConfig()
	cfg.IMDS, cfg.AzureEvents = false, true
	src := testSources(nil, nil, nil, nil, staticIMDS{err: errAzureEventsStarting})
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	if err := s.begin(context.Background(), componenttest.NewNopHost()); err != nil {
		t.Fatal(err)
	}
	md, _ := s.scrape(context.Background())
	if _, ok := metricsByName(md)[MetricSpotInterruption]; ok {
		t.Fatal("nothing is reported while Azure turns Scheduled Events on: a 0 would claim there is no notice")
	}
	if !strings.HasPrefix(s.status["scheduled_events"], "unavailable: Azure is turning on") {
		t.Fatalf("status %q", s.status["scheduled_events"])
	}

	s.src.imds = staticIMDS{st: imdsState{SpotAction: "evict", SpotTime: "2026-12-17T10:15:30Z", ScheduledActive: 1}}
	md, _ = s.scrape(context.Background())
	m := metricsByName(md)
	dp := m[MetricSpotInterruption].Gauge().DataPoints().At(0)
	if a, _ := dp.Attributes().Get("action"); dp.IntValue() != 1 || a.Str() != "evict" {
		t.Fatal("a Spot eviction is a Spot interruption notice")
	}
	if m[MetricMaintenance].Gauge().DataPoints().At(0).IntValue() != 1 {
		t.Fatal("maintenance count")
	}
	if s.status["scheduled_events"] != "ok" || s.status["imds"] != "" {
		t.Fatalf("reported as scheduled_events, never as imds: %v", s.status)
	}
}
