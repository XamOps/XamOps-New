package xpec2receiver

import (
	"context"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.opentelemetry.io/collector/pdata/pmetric"
)

// What fills each local filesystem (see doc.go), measured the way "du -x" measures it: allocated blocks, a hard-linked
// file once, never crossing into another mount. Docker's data root is not walked: Docker's own accounting says what its
// images, containers, volumes, build cache and logs take, and which of them could be deleted.
//
// The scan runs in the background every disk_usage_interval and is reported once, when it finishes. It reads names and
// sizes only, never what a file holds, at most diskEntriesPerSecond entries a second and for at most diskMaxDuration,
// so a disk full of small files costs a bounded amount of I/O. The service's sandbox is kept: home folders and /tmp,
// which the agent is not allowed to see, are mounts it does not cross, so their space shows as not measured.
const (
	MetricDiskDirUsage     = "xp.disk.dir.usage"
	MetricDiskScanDuration = "xp.disk.scan.duration"
	MetricDockerDiskUsage  = "xp.docker.disk.usage"
	MetricDockerItemUsage  = "xp.docker.item.usage"
	MetricDockerRepoUsage  = "xp.docker.repository.usage"
	MetricDockerRepoImages = "xp.docker.repository.images"
)

const (
	diskMaxDepth         = 3        // /var, /var/lib, /var/lib/docker
	diskMinBytes         = 64 << 20 // smaller entries are never reported
	diskMinShare         = 0.005    // nor entries under half a percent of what was measured on their filesystem
	diskMaxReported      = 60       // entries per filesystem
	diskMaxEntries       = 5_000_000
	diskMaxDuration      = 5 * time.Minute
	diskEntriesPerSecond = 20_000
	diskMaxHardLinks     = 200_000 // files with several names remembered, so each is counted once
	diskFirstDelay       = 2 * time.Minute
	dockerMaxItems       = 25
	dockerMaxRepos       = 20 // image repositories named; the rest are added up as "other"
)

// Filesystems that hold data. Virtual ones (proc, tmpfs, a container's overlay), read-only images (squashfs) and the
// EFI partition (vfat) are not measured.
var diskFSTypes = map[string]bool{"ext2": true, "ext3": true, "ext4": true, "xfs": true, "btrfs": true, "zfs": true,
	"f2fs": true, "jfs": true, "reiserfs": true, "bcachefs": true}

// dockerKinds is the order Docker's totals are emitted in.
var dockerKinds = []string{"images", "containers", "volumes", "build_cache", "logs"}

type fileStat struct {
	dev, ino, nlink uint64
	bytes           float64 // allocated: blocks * 512, as du and df count
	dir             bool
}

type diskEntry struct {
	Path  string
	Bytes float64
	Kind  string // dir, file, or docker (Docker's data root, as Docker counts it)
}

type mountUsage struct {
	Point    string
	Bytes    float64 // everything measured on the filesystem
	Entries  []diskEntry
	Complete bool // false: a budget ran out and the sizes are too small
	Seconds  float64
}

type dockerItem struct {
	Name  string
	Kind  string // image, container (its writable layer), logs, volume
	InUse bool
	Bytes float64
}

// dockerRepo is every image of one repository ("akshay172/xamops-service", each tag an image), in use and not: the
// biggest items alone would miss the many small old tags that add up.
type dockerRepo struct {
	Name                    string
	InUse, Unused           int
	InUseBytes, UnusedBytes float64 // each image's own size: what it does not share with other images
}

type dockerUsage struct {
	Root   string
	Totals map[string][2]float64 // kind -> {total, reclaimable}
	Items  []dockerItem
	Repos  []dockerRepo
	Bytes  float64 // all of it, as it sits in the data root
}

type diskResult struct {
	At     time.Time
	Mounts []mountUsage
	Docker *dockerUsage
	Err    error
}

// dockerDiskReport is what the Docker API says about its disk use; volumes and each container's folder (its logs) are
// measured by the scan itself, at its own pace.
type dockerDiskReport struct {
	Root       string
	LayersSize float64
	Images     []dockerImage
	Containers []dockerContainerDisk
	Volumes    []dockerVolume
	BuildCache []dockerBuildCache
}

type dockerImage struct {
	Name       string
	Size       float64
	Shared     float64 // -1: not computed
	Containers int
}

type dockerContainerDisk struct {
	ID      string
	Name    string
	SizeRw  float64
	Running bool
	Volumes []string
}

type dockerVolume struct {
	Name       string
	Mountpoint string
	Local      bool
}

type dockerBuildCache struct {
	Size   float64
	InUse  bool
	Shared bool
}

type dockerDiskSource interface {
	diskReport(ctx context.Context) (*dockerDiskReport, error)
}

type diskEnv struct {
	procRoot    string
	lstat       func(path string) (fileStat, bool)
	now         func() time.Time
	sleep       func(ctx context.Context, d time.Duration)
	docker      dockerDiskSource // nil: no Docker
	rate        float64          // entries per second; 0: unlimited
	maxEntries  int
	maxDuration time.Duration
}

func defaultDiskEnv(c *Config, d *dockerClient) diskEnv {
	env := diskEnv{procRoot: c.ProcRoot, lstat: lstatEntry, now: time.Now, sleep: sleepContext,
		rate: diskEntriesPerSecond, maxEntries: diskMaxEntries, maxDuration: diskMaxDuration}
	if d != nil {
		env.docker = d
	}
	return env
}

func sleepContext(ctx context.Context, d time.Duration) {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
	case <-t.C:
	}
}

// scanDisk measures every data filesystem the agent can see, Docker first so its data root is left out of the walk.
func scanDisk(ctx context.Context, env diskEnv) diskResult {
	b, err := os.ReadFile(filepath.Join(env.procRoot, "self", "mountinfo"))
	if err != nil {
		return diskResult{At: env.now(), Err: err}
	}
	all := parseMountinfo(b)
	points := map[string]bool{}
	for _, m := range all {
		points[m.point] = true
	}
	w := &diskWalker{ctx: ctx, lstat: env.lstat, now: env.now, sleep: env.sleep, mounts: points, skip: map[string]bool{},
		links: map[[2]uint64]bool{}, rate: env.rate, maxEntries: env.maxEntries, started: env.now()}
	w.deadline = w.started.Add(env.maxDuration)

	var res diskResult
	if env.docker != nil {
		if rep, err := env.docker.diskReport(ctx); err == nil && rep != nil && strings.HasPrefix(rep.Root, "/") {
			res.Docker = measureDocker(w, rep)
			w.skip[rep.Root] = true
		}
	}
	for _, t := range diskTargets(all) {
		if w.cut {
			break
		}
		began := env.now()
		mu, ok := measureMount(w, t.point, res.Docker)
		if !ok {
			continue
		}
		mu.Complete = !w.cut
		mu.Seconds = env.now().Sub(began).Seconds()
		res.Mounts = append(res.Mounts, mu)
	}
	res.At = env.now()
	return res
}

// measureMount measures one filesystem from its mount point. When Docker's data root is on it, Docker's own total is
// added to the root and to every folder above it, so the folders still add up.
func measureMount(w *diskWalker, point string, dock *dockerUsage) (mountUsage, bool) {
	mu := mountUsage{Point: point}
	if dock != nil && within(point, dock.Root) {
		if point != dock.Root {
			return mu, false // a filesystem inside Docker's data root is Docker's
		}
		mu.Bytes = dock.Bytes
		mu.Entries = []diskEntry{{Path: point, Bytes: dock.Bytes, Kind: "docker"}}
		return mu, true
	}
	st, ok := w.lstat(point)
	if !ok || !st.dir {
		return mu, false
	}
	found := map[string]diskEntry{}
	total := st.bytes + w.size(point, st.dev, 0, found)
	if dock != nil && within(dock.Root, point) {
		if ds, ok := w.lstat(dock.Root); ok && ds.dev == st.dev {
			total += dock.Bytes
			for a := filepath.Dir(dock.Root); within(a, point) && a != point; a = filepath.Dir(a) {
				if depthBelow(a, point) > diskMaxDepth {
					continue
				}
				e := found[a]
				e.Path, e.Kind, e.Bytes = a, "dir", e.Bytes+dock.Bytes
				found[a] = e
			}
			if depthBelow(dock.Root, point) <= diskMaxDepth {
				found[dock.Root] = diskEntry{Path: dock.Root, Bytes: dock.Bytes, Kind: "docker"}
			}
		}
	}
	mu.Bytes = total
	mu.Entries = pickEntries(found, point, total)
	return mu, true
}

// pickEntries keeps what is worth showing: at least diskMinBytes and diskMinShare of the filesystem, the biggest
// first. A folder is never smaller than what is inside it, so a kept entry's parent folder is kept too.
func pickEntries(found map[string]diskEntry, point string, total float64) []diskEntry {
	floor := math.Max(diskMinBytes, diskMinShare*total)
	out := make([]diskEntry, 0, len(found))
	for _, e := range found {
		if e.Bytes >= floor {
			out = append(out, e)
		}
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].Bytes != out[j].Bytes {
			return out[i].Bytes > out[j].Bytes
		}
		if di, dj := depthBelow(out[i].Path, point), depthBelow(out[j].Path, point); di != dj {
			return di < dj
		}
		return out[i].Path < out[j].Path
	})
	if len(out) > diskMaxReported {
		out = out[:diskMaxReported]
	}
	return out
}

// measureDocker adds up Docker's disk use the way "docker system df" does, and measures volumes and each container's
// folder (its logs) with the scan's own walker.
func measureDocker(w *diskWalker, rep *dockerDiskReport) *dockerUsage {
	u := &dockerUsage{Root: rep.Root, Totals: map[string][2]float64{}}
	add := func(kind string, total, reclaimable float64) {
		t := u.Totals[kind]
		t[0] += total
		t[1] += reclaimable
		u.Totals[kind] = t
	}
	var items []dockerItem

	// Images: every layer once (LayersSize). What no container uses could be deleted; an image's own size is what it
	// does not share with others.
	inUse := 0.0
	repos := map[string]*dockerRepo{}
	for _, im := range rep.Images {
		own := im.Size
		if im.Shared >= 0 {
			own = im.Size - im.Shared
		}
		used := im.Containers > 0
		if used {
			inUse += own
		}
		items = append(items, dockerItem{Name: im.Name, Kind: "image", InUse: used, Bytes: nonNegative(own)})
		name := imageRepository(im.Name)
		r := repos[name]
		if r == nil {
			r = &dockerRepo{Name: name}
			repos[name] = r
		}
		if used {
			r.InUse++
			r.InUseBytes += nonNegative(own)
		} else {
			r.Unused++
			r.UnusedBytes += nonNegative(own)
		}
	}
	add("images", rep.LayersSize, nonNegative(rep.LayersSize-inUse))
	u.Repos = biggestRepos(repos)

	// Containers: the writable layer (what the container wrote outside its volumes), and its folder, which holds its logs.
	refs := map[string]bool{}
	for _, c := range rep.Containers {
		for _, v := range c.Volumes {
			refs[v] = true
		}
		stopped := 0.0
		if !c.Running {
			stopped = c.SizeRw
		}
		add("containers", c.SizeRw, stopped)
		items = append(items, dockerItem{Name: c.Name, Kind: "container", InUse: c.Running, Bytes: c.SizeRw})
		if c.ID != "" && !strings.ContainsAny(c.ID, "/.") {
			logs := w.sizeOf(filepath.Join(rep.Root, "containers", c.ID))
			add("logs", logs, 0)
			items = append(items, dockerItem{Name: c.Name, Kind: "logs", InUse: c.Running, Bytes: logs})
		}
	}
	for _, v := range rep.Volumes {
		if !v.Local || !strings.HasPrefix(v.Mountpoint, "/") {
			continue
		}
		bytes := w.sizeOf(v.Mountpoint)
		reclaim := bytes
		if refs[v.Name] {
			reclaim = 0
		}
		add("volumes", bytes, reclaim)
		items = append(items, dockerItem{Name: v.Name, Kind: "volume", InUse: refs[v.Name], Bytes: bytes})
	}
	for _, b := range rep.BuildCache {
		if b.Shared {
			continue // its size is already in another record
		}
		reclaim := b.Size
		if b.InUse {
			reclaim = 0
		}
		add("build_cache", b.Size, reclaim)
	}
	for _, k := range dockerKinds {
		u.Bytes += u.Totals[k][0]
	}
	sort.Slice(items, func(i, j int) bool {
		if items[i].Bytes != items[j].Bytes {
			return items[i].Bytes > items[j].Bytes
		}
		if items[i].Kind != items[j].Kind {
			return items[i].Kind < items[j].Kind
		}
		return items[i].Name < items[j].Name
	})
	for _, it := range items {
		if len(u.Items) >= dockerMaxItems || it.Bytes <= 0 {
			break
		}
		u.Items = append(u.Items, it)
	}
	return u
}

// imageRepository is an image name without its tag: "registry:5000/team/app" of "registry:5000/team/app:2". Untagged
// images are one group.
func imageRepository(name string) string {
	if strings.HasPrefix(name, "untagged ") {
		return "untagged"
	}
	if i := strings.LastIndex(name, ":"); i > strings.LastIndex(name, "/") {
		return name[:i]
	}
	return name
}

// biggestRepos orders repositories by all their images' size, biggest first, and adds up those past dockerMaxRepos as
// "other".
func biggestRepos(repos map[string]*dockerRepo) []dockerRepo {
	out := make([]dockerRepo, 0, len(repos))
	for _, r := range repos {
		out = append(out, *r)
	}
	sort.Slice(out, func(i, j int) bool {
		a, b := out[i].InUseBytes+out[i].UnusedBytes, out[j].InUseBytes+out[j].UnusedBytes
		if a != b {
			return a > b
		}
		return out[i].Name < out[j].Name
	})
	if len(out) <= dockerMaxRepos {
		return out
	}
	rest := dockerRepo{Name: "other"}
	for _, r := range out[dockerMaxRepos:] {
		rest.InUse += r.InUse
		rest.Unused += r.Unused
		rest.InUseBytes += r.InUseBytes
		rest.UnusedBytes += r.UnusedBytes
	}
	return append(out[:dockerMaxRepos:dockerMaxRepos], rest)
}

// diskWalker measures folders under one shared budget: entries per second, entries in all, and a deadline.
type diskWalker struct {
	ctx        context.Context
	lstat      func(string) (fileStat, bool)
	now        func() time.Time
	sleep      func(context.Context, time.Duration)
	mounts     map[string]bool // never crossed into
	skip       map[string]bool // measured another way
	links      map[[2]uint64]bool
	rate       float64
	maxEntries int
	started    time.Time
	deadline   time.Time
	entries    int
	cut        bool
}

// sizeOf measures one path: a file's own size, or a folder and everything in it.
func (w *diskWalker) sizeOf(path string) float64 {
	st, ok := w.lstat(path)
	if !ok {
		return 0
	}
	if !st.dir {
		return st.bytes
	}
	return st.bytes + w.size(path, st.dev, 0, nil)
}

// size adds up what is in a folder on the filesystem dev. Folders down to diskMaxDepth below where the walk started,
// and files of at least diskMinBytes there, are recorded in found (when not nil).
func (w *diskWalker) size(path string, dev uint64, depth int, found map[string]diskEntry) float64 {
	f, err := os.Open(path)
	if err != nil {
		return 0
	}
	defer f.Close()
	total := 0.0
	for !w.cut {
		ents, err := f.ReadDir(256)
		for _, e := range ents {
			if !w.tick() {
				break
			}
			child := filepath.Join(path, e.Name())
			st, ok := w.lstat(child)
			if !ok {
				continue // gone meanwhile
			}
			if st.dir {
				if st.dev != dev || w.mounts[child] || w.skip[child] {
					continue
				}
				sub := st.bytes + w.size(child, dev, depth+1, found)
				total += sub
				if found != nil && depth+1 <= diskMaxDepth {
					found[child] = diskEntry{Path: child, Bytes: sub, Kind: "dir"}
				}
				continue
			}
			if st.nlink > 1 {
				key := [2]uint64{st.dev, st.ino}
				if w.links[key] {
					continue
				}
				if len(w.links) < diskMaxHardLinks {
					w.links[key] = true
				}
			}
			total += st.bytes
			if found != nil && depth+1 <= diskMaxDepth && st.bytes >= diskMinBytes {
				found[child] = diskEntry{Path: child, Bytes: st.bytes, Kind: "file"}
			}
		}
		if err != nil {
			break // the end of the folder, or it went away
		}
	}
	return total
}

// tick counts one entry and keeps the walk within its budget; false once a budget ran out or the agent stops.
func (w *diskWalker) tick() bool {
	if w.cut {
		return false
	}
	w.entries++
	if w.entries%256 != 0 {
		return true
	}
	if w.ctx.Err() != nil || w.entries >= w.maxEntries || !w.now().Before(w.deadline) {
		w.cut = true
		return false
	}
	if w.rate > 0 {
		want := time.Duration(float64(w.entries) / w.rate * float64(time.Second))
		if got := w.now().Sub(w.started); got < want {
			w.sleep(w.ctx, want-got)
		}
	}
	return true
}

type mountEntry struct {
	dev, root, point, fsType string
	readOnly                 bool // the filesystem itself is read-only (the agent's sandbox shows every mount read-only)
}

// parseMountinfo reads /proc/<pid>/mountinfo: "id parent major:minor root point options [optional...] - type source super".
func parseMountinfo(b []byte) []mountEntry {
	var out []mountEntry
	for _, line := range strings.Split(string(b), "\n") {
		f := strings.Fields(line)
		sep := -1
		for i := 6; i < len(f); i++ {
			if f[i] == "-" {
				sep = i
				break
			}
		}
		if sep < 0 || len(f) < sep+4 {
			continue
		}
		e := mountEntry{dev: f[2], root: unescapeMount(f[3]), point: unescapeMount(f[4]), fsType: f[sep+1]}
		for _, o := range strings.Split(f[sep+3], ",") {
			if o == "ro" {
				e.readOnly = true
			}
		}
		out = append(out, e)
	}
	return out
}

// unescapeMount undoes the kernel's octal escapes in mountinfo paths (\040 is a space).
func unescapeMount(s string) string {
	if !strings.Contains(s, `\`) {
		return s
	}
	var b strings.Builder
	for i := 0; i < len(s); i++ {
		if s[i] == '\\' && i+4 <= len(s) {
			if n, err := strconv.ParseUint(s[i+1:i+4], 8, 8); err == nil {
				b.WriteByte(byte(n))
				i += 3
				continue
			}
		}
		b.WriteByte(s[i])
	}
	return b.String()
}

// diskTargets picks the filesystems to measure: writable data filesystems, each once. Only the mount on top of a
// mount point counts (the sandbox hides home folders by mounting over them); a filesystem mounted at several places is
// measured at its shortest mount point, and a bind mount of one of its folders is not measured again.
func diskTargets(mounts []mountEntry) []mountEntry {
	top := map[string]int{}
	for i, m := range mounts {
		top[m.point] = i
	}
	var cands []mountEntry
	for i, m := range mounts {
		if top[m.point] == i && diskFSTypes[m.fsType] && !m.readOnly && strings.HasPrefix(m.point, "/") {
			cands = append(cands, m)
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if len(cands[i].root) != len(cands[j].root) {
			return len(cands[i].root) < len(cands[j].root)
		}
		if len(cands[i].point) != len(cands[j].point) {
			return len(cands[i].point) < len(cands[j].point)
		}
		return cands[i].point < cands[j].point
	})
	var out []mountEntry
	for _, m := range cands {
		dup := false
		for _, o := range out {
			if o.dev == m.dev && within(m.root, o.root) {
				dup = true
				break
			}
		}
		if !dup {
			out = append(out, m)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].point < out[j].point })
	return out
}

// within reports whether path is dir or inside it.
func within(path, dir string) bool {
	return path == dir || dir == "/" || strings.HasPrefix(path, dir+"/")
}

// depthBelow counts the folders from base down to path ("/var/lib" is 2 below "/").
func depthBelow(path, base string) int {
	rel := strings.TrimPrefix(strings.TrimPrefix(path, base), "/")
	if rel == "" {
		return 0
	}
	return strings.Count(rel, "/") + 1
}

func (s *ec2Scraper) emitDisk(sm pmetric.ScopeMetrics, r diskResult) {
	ts := pcommon.NewTimestampFromTime(r.At)
	gauge := func(m pmetric.Metric, v float64, attrs ...string) {
		dp := m.Gauge().DataPoints().AppendEmpty()
		dp.SetTimestamp(ts)
		dp.SetDoubleValue(v)
		for i := 0; i+1 < len(attrs); i += 2 {
			dp.Attributes().PutStr(attrs[i], attrs[i+1])
		}
	}
	if len(r.Mounts) > 0 {
		g := newGauge(sm, MetricDiskDirUsage, "By",
			"Space a folder or file takes on its filesystem, as du -x counts it; path = mountpoint is all that was measured there.")
		for _, m := range r.Mounts {
			point := clean(m.Point)
			gauge(g, m.Bytes, "mountpoint", point, "path", point, "type", "dir")
			for _, e := range m.Entries {
				if e.Path == m.Point {
					continue
				}
				gauge(g, e.Bytes, "mountpoint", point, "path", clean(e.Path), "type", e.Kind)
			}
		}
		d := newGauge(sm, MetricDiskScanDuration, "s", "How long measuring a filesystem took; complete=false: a budget ran out and its sizes are too small.")
		for _, m := range r.Mounts {
			gauge(d, m.Seconds, "mountpoint", clean(m.Point), "complete", strconv.FormatBool(m.Complete))
		}
	}
	if r.Docker != nil {
		g := newGauge(sm, MetricDockerDiskUsage, "By", "Docker's disk use per kind, and how much of it nothing uses (could be deleted).")
		for _, k := range dockerKinds {
			t := r.Docker.Totals[k]
			gauge(g, t[0], "kind", k, "state", "total")
			gauge(g, t[1], "kind", k, "state", "reclaimable")
		}
		if len(r.Docker.Items) > 0 {
			it := newGauge(sm, MetricDockerItemUsage, "By", "Docker's biggest images, container layers, container logs and volumes.")
			for _, x := range r.Docker.Items {
				gauge(it, x.Bytes, "item", clean(x.Name), "kind", x.Kind, "in_use", strconv.FormatBool(x.InUse))
			}
		}
		if len(r.Docker.Repos) > 0 {
			rb := newGauge(sm, MetricDockerRepoUsage, "By", "The images of each repository, in use by a container or not: each image's own size.")
			rc := newGauge(sm, MetricDockerRepoImages, "{images}", "How many images each repository has, in use by a container or not.")
			for _, x := range r.Docker.Repos {
				name := clean(x.Name)
				if x.InUse > 0 {
					gauge(rb, x.InUseBytes, "repository", name, "in_use", "true")
					gauge(rc, float64(x.InUse), "repository", name, "in_use", "true")
				}
				if x.Unused > 0 {
					gauge(rb, x.UnusedBytes, "repository", name, "in_use", "false")
					gauge(rc, float64(x.Unused), "repository", name, "in_use", "false")
				}
			}
		}
	}
}
