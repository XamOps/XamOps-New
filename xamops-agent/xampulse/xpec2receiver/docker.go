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
	slow  *http.Client // disk usage: Docker adds up container layers before it answers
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
	return &dockerClient{http: &http.Client{Transport: tr, Timeout: 2 * time.Second},
		slow: &http.Client{Transport: tr, Timeout: 2 * time.Minute}, now: time.Now}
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
	return d.getWith(context.Background(), d.http, path, into)
}

func (d *dockerClient) getWith(ctx context.Context, c *http.Client, path string, into any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "http://docker"+path, nil)
	if err != nil {
		return err
	}
	resp, err := c.Do(req)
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

// diskReport asks Docker where its data lives and what its images, containers and build cache take ("docker system df"
// without volumes, which the scan measures itself, at its own pace), and which volumes exist and who refers to them.
func (d *dockerClient) diskReport(ctx context.Context) (*dockerDiskReport, error) {
	var info struct {
		DockerRootDir string `json:"DockerRootDir"`
	}
	if err := d.getWith(ctx, d.http, "/info", &info); err != nil {
		return nil, err
	}
	var df struct {
		LayersSize int64 `json:"LayersSize"`
		Images     []struct {
			ID         string   `json:"Id"`
			RepoTags   []string `json:"RepoTags"`
			Size       int64    `json:"Size"`
			SharedSize int64    `json:"SharedSize"`
			Containers int64    `json:"Containers"`
		} `json:"Images"`
		Containers []struct {
			ID     string `json:"Id"`
			SizeRw int64  `json:"SizeRw"`
		} `json:"Containers"`
		BuildCache []struct {
			Size   int64 `json:"Size"`
			InUse  bool  `json:"InUse"`
			Shared bool  `json:"Shared"`
		} `json:"BuildCache"`
	}
	if err := d.getWith(ctx, d.slow, "/system/df?type=image&type=container&type=build-cache", &df); err != nil {
		return nil, err
	}
	var list []struct {
		ID     string   `json:"Id"`
		Names  []string `json:"Names"`
		State  string   `json:"State"`
		Mounts []struct {
			Type string `json:"Type"`
			Name string `json:"Name"`
		} `json:"Mounts"`
	}
	if err := d.getWith(ctx, d.http, "/containers/json?all=1", &list); err != nil {
		return nil, err
	}
	var vols struct {
		Volumes []struct {
			Name       string `json:"Name"`
			Driver     string `json:"Driver"`
			Mountpoint string `json:"Mountpoint"`
		} `json:"Volumes"`
	}
	if err := d.getWith(ctx, d.http, "/volumes", &vols); err != nil {
		return nil, err
	}

	rep := &dockerDiskReport{Root: info.DockerRootDir, LayersSize: float64(df.LayersSize)}
	for _, im := range df.Images {
		rep.Images = append(rep.Images, dockerImage{Name: imageName(im.RepoTags, im.ID), Size: float64(im.Size),
			Shared: float64(im.SharedSize), Containers: int(im.Containers)})
	}
	sizeRw := map[string]int64{}
	for _, c := range df.Containers {
		sizeRw[c.ID] = c.SizeRw
	}
	for _, c := range list {
		name := shortID(c.ID)
		if len(c.Names) > 0 {
			name = strings.TrimPrefix(c.Names[0], "/")
		}
		cd := dockerContainerDisk{ID: c.ID, Name: name, SizeRw: float64(max(0, sizeRw[c.ID])), Running: c.State == "running"}
		for _, m := range c.Mounts {
			if m.Type == "volume" && m.Name != "" {
				cd.Volumes = append(cd.Volumes, m.Name)
			}
		}
		rep.Containers = append(rep.Containers, cd)
	}
	for _, v := range vols.Volumes {
		rep.Volumes = append(rep.Volumes, dockerVolume{Name: volumeName(v.Name), Mountpoint: v.Mountpoint, Local: v.Driver == "local"})
	}
	for _, b := range df.BuildCache {
		rep.BuildCache = append(rep.BuildCache, dockerBuildCache{Size: float64(b.Size), InUse: b.InUse, Shared: b.Shared})
	}
	// Refer to a volume by the same short name everywhere.
	for i := range rep.Containers {
		for j, v := range rep.Containers[i].Volumes {
			rep.Containers[i].Volumes[j] = volumeName(v)
		}
	}
	return rep, nil
}

// imageName is an image's first tag, else its short id: an untagged image is often an old build nobody uses.
func imageName(tags []string, id string) string {
	for _, t := range tags {
		if t != "" && t != "<none>:<none>" {
			return t
		}
	}
	return "untagged " + shortID(id)
}

// volumeName shortens an anonymous volume's 64-character id the way docker ps shortens container ids.
func volumeName(name string) string {
	if len(name) == 64 && strings.Trim(name, "0123456789abcdef") == "" {
		return name[:12]
	}
	return name
}

func shortID(id string) string {
	id = strings.TrimPrefix(id, "sha256:")
	if len(id) > 12 {
		return id[:12]
	}
	return id
}
