package xpec2receiver

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"
)

// errAzureEventsStarting: the first request to Azure Scheduled Events is still running. That request turns the
// feature on for the VM and can take up to two minutes.
var errAzureEventsStarting = errors.New("azure scheduled events are being turned on for this VM")

const (
	azureEventsAPI   = "2020-07-01"
	azureComputeAPI  = "2021-02-01"
	azureFirstWait   = 150 * time.Second
	azureEventsRetry = 5 * time.Minute
)

// azureEventsClient reads Azure Scheduled Events and reports them as the notices EC2 gives, so every card and alert
// built on them works on Azure too:
//
//   - Preempt (a Spot VM's eviction) is a Spot interruption, action "evict";
//   - Freeze, Reboot, Redeploy and Terminate are scheduled maintenance events.
//
// Only events naming this VM count (one document covers every VM of an availability set or scale set). The first
// request runs in the background; after it answered, each scrape asks directly, since a Spot eviction can come with
// only 30 seconds' notice. A host whose metadata service does not answer is not asked again for retryAfter.
type azureEventsClient struct {
	endpoint     string
	http         *http.Client
	timeout      time.Duration
	firstTimeout time.Duration
	retryAfter   time.Duration
	now          func() time.Time

	mu        sync.Mutex
	vmName    string
	enabled   bool
	starting  bool
	downUntil time.Time
}

func newAzureEventsClient(endpoint string, timeout time.Duration) *azureEventsClient {
	return &azureEventsClient{
		endpoint: strings.TrimRight(endpoint, "/"),
		// Microsoft requires that requests to the metadata service never go through a proxy. Each call has its own
		// deadline (the first one is long), so the client has none.
		http: &http.Client{
			Transport:     &http.Transport{Proxy: nil},
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		},
		timeout:      timeout,
		firstTimeout: azureFirstWait,
		retryAfter:   azureEventsRetry,
		now:          time.Now,
	}
}

func (c *azureEventsClient) state(ctx context.Context) (imdsState, error) {
	c.mu.Lock()
	if c.now().Before(c.downUntil) {
		c.mu.Unlock()
		return imdsState{}, errNotEC2
	}
	if !c.enabled {
		if !c.starting {
			c.starting = true
			go c.turnOn()
		}
		c.mu.Unlock()
		return imdsState{}, errAzureEventsStarting
	}
	name := c.vmName
	c.mu.Unlock()

	cctx, cancel := context.WithTimeout(ctx, c.timeout)
	defer cancel()
	doc, err := c.events(cctx)
	if err != nil {
		return imdsState{}, err
	}
	return azureNotices(doc, name), nil
}

// turnOn reads the VM's name and makes the first, slow, Scheduled Events request.
func (c *azureEventsClient) turnOn() {
	ctx, cancel := context.WithTimeout(context.Background(), c.firstTimeout)
	defer cancel()
	name, err := c.get(ctx, "/metadata/instance/compute/name?api-version="+azureComputeAPI+"&format=text")
	if err == nil && strings.TrimSpace(string(name)) == "" {
		err = errors.New("the metadata service gave no VM name")
	}
	if err == nil {
		_, err = c.events(ctx)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.starting = false
	if err != nil {
		c.downUntil = c.now().Add(c.retryAfter)
		return
	}
	c.vmName = strings.TrimSpace(string(name))
	c.enabled = true
}

type azureEventsDocument struct {
	DocumentIncarnation int          `json:"DocumentIncarnation"`
	Events              []azureEvent `json:"Events"`
}

type azureEvent struct {
	EventID      string   `json:"EventId"`
	EventType    string   `json:"EventType"`
	ResourceType string   `json:"ResourceType"`
	Resources    []string `json:"Resources"`
	EventStatus  string   `json:"EventStatus"`
	NotBefore    string   `json:"NotBefore"`
}

func (c *azureEventsClient) events(ctx context.Context) (azureEventsDocument, error) {
	var doc azureEventsDocument
	b, err := c.get(ctx, "/metadata/scheduledevents?api-version="+azureEventsAPI)
	if err != nil {
		return doc, err
	}
	if err := json.Unmarshal(b, &doc); err != nil {
		return doc, fmt.Errorf("scheduled events: %w", err)
	}
	return doc, nil
}

func (c *azureEventsClient) get(ctx context.Context, pathAndQuery string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.endpoint+pathAndQuery, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Metadata", "true")
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("%s: HTTP %d", strings.SplitN(pathAndQuery, "?", 2)[0], resp.StatusCode)
	}
	return body, nil
}

// azureNotices maps the events that name this VM and have not finished to EC2's notices. Times are written as
// RFC 3339 in UTC, like EC2's Spot notice; one Azure does not write in its documented format is passed on as it is.
func azureNotices(doc azureEventsDocument, vmName string) imdsState {
	var st imdsState
	var maintenance, unparsed []string
	for _, e := range doc.Events {
		if e.ResourceType != "" && !strings.EqualFold(e.ResourceType, "VirtualMachine") {
			continue
		}
		if !names(e.Resources, vmName) {
			continue
		}
		if !strings.EqualFold(e.EventStatus, "Scheduled") && !strings.EqualFold(e.EventStatus, "Started") {
			continue
		}
		when, parsed := azureTime(e.NotBefore)
		switch strings.ToLower(e.EventType) {
		case "preempt":
			st.SpotAction, st.SpotTime = "evict", when
		case "freeze", "reboot", "redeploy", "terminate":
			st.ScheduledActive++
			if when == "" {
				continue
			}
			if !parsed {
				unparsed = append(unparsed, when)
				continue
			}
			maintenance = append(maintenance, when)
		}
	}
	switch {
	case len(maintenance) > 0:
		sort.Strings(maintenance) // RFC 3339 in UTC sorts by time
		st.ScheduledEarliest = maintenance[0]
	case len(unparsed) > 0:
		st.ScheduledEarliest = unparsed[0]
	}
	return st
}

func names(resources []string, vmName string) bool {
	if vmName == "" {
		return false
	}
	for _, r := range resources {
		if strings.EqualFold(strings.TrimSpace(r), vmName) {
			return true
		}
	}
	return false
}

// azureTime turns Azure's "Mon, 19 Sep 2016 18:29:47 GMT" into "2016-09-19T18:29:47Z"; parsed is false when the
// text is in another format and is returned as it is. A started event has no time.
func azureTime(s string) (out string, parsed bool) {
	s = strings.TrimSpace(s)
	if s == "" {
		return "", false
	}
	if t, err := time.Parse(time.RFC1123, s); err == nil {
		return t.UTC().Format(time.RFC3339), true
	}
	return s, false
}
