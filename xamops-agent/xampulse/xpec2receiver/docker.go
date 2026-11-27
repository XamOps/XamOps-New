package xpec2receiver

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

// dockerContainer is what the Docker API says about one running container: its name, the pid of its main process
// (to find its network namespace) and its addresses on Docker networks (to name a peer that is a container here).
type dockerContainer struct {
	Name string
	Pid  int
	IPs  []string
}

// dockerTTL: containers are listed at most once a minute, not on every scrape.
const dockerTTL = time.Minute

// dockerClient lists running containers through the Docker Engine API on a unix socket. The agent reaches it as a
// member of the docker group (the same access the docker_stats receiver uses). Any failure gives no containers:
// connections are then named by process and address only.
type dockerClient struct {
	http  *http.Client
	now   func() time.Time
	mu    sync.Mutex
	at    time.Time
	cache []dockerContainer
}

// newDockerClient takes "unix:///var/run/docker.sock"; an empty endpoint disables it (nil client).
func newDockerClient(endpoint string) *dockerClient {
	path, ok := strings.CutPrefix(endpoint, "unix://")
	if !ok || path == "" {
		return nil
	}
	tr := &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		var d net.Dialer
		return d.DialContext(ctx, "unix", path)
	}}
	return &dockerClient{http: &http.Client{Transport: tr, Timeout: 2 * time.Second}, now: time.Now}
}

// containers returns the running containers, listed at most once per dockerTTL.
func (d *dockerClient) containers() []dockerContainer {
	if d == nil {
		return nil
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if !d.at.IsZero() && d.now().Sub(d.at) < dockerTTL {
		return d.cache
	}
	list, err := d.fetch()
	d.at = d.now()
	if err != nil {
		d.cache = nil
	} else {
		d.cache = list
	}
	return d.cache
}

func (d *dockerClient) fetch() ([]dockerContainer, error) {
	var list []struct {
		ID              string   `json:"Id"`
		Names           []string `json:"Names"`
		NetworkSettings struct {
			Networks map[string]struct {
				IPAddress         string `json:"IPAddress"`
				GlobalIPv6Address string `json:"GlobalIPv6Address"`
			} `json:"Networks"`
		} `json:"NetworkSettings"`
	}
	if err := d.get("/containers/json", &list); err != nil {
		return nil, err
	}
	out := make([]dockerContainer, 0, len(list))
	for _, c := range list {
		name := c.ID
		if len(c.Names) > 0 {
			name = strings.TrimPrefix(c.Names[0], "/")
		}
		var ips []string
		for _, n := range c.NetworkSettings.Networks {
			for _, ip := range []string{n.IPAddress, n.GlobalIPv6Address} {
				if ip != "" {
					ips = append(ips, ip)
				}
			}
		}
		var detail struct {
			State struct {
				Pid int `json:"Pid"`
			} `json:"State"`
		}
		if err := d.get("/containers/"+c.ID+"/json", &detail); err != nil {
			continue // it stopped between the two calls
		}
		out = append(out, dockerContainer{Name: name, Pid: detail.State.Pid, IPs: ips})
	}
	return out, nil
}

func (d *dockerClient) get(path string, into any) error {
	resp, err := d.http.Get("http://docker" + path)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("docker %s: %s", path, resp.Status)
	}
	if err := json.NewDecoder(resp.Body).Decode(into); err != nil {
		return errors.Join(fmt.Errorf("docker %s", path), err)
	}
	return nil
}
