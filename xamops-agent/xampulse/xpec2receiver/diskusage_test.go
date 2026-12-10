package xpec2receiver

import (
	"context"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"go.opentelemetry.io/collector/component/componenttest"
	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.uber.org/zap"
)

func TestMountinfoKeepsWritableDataFilesystemsOnceAndKeepsTheSandbox(t *testing.T) {
	info := strings.Join([]string{
		// The sandbox shows every mount read-only (ProtectSystem=strict); the filesystem itself is read-write.
		`25 1 259:1 / / ro,noatime shared:1 - xfs /dev/nvme0n1p1 rw,attr2,inode64`,
		`26 25 259:2 / /boot/efi ro,noatime shared:2 - vfat /dev/nvme0n1p128 rw`,
		`27 25 0:5 / /proc rw,nosuid shared:3 - proc proc rw`,
		// PrivateTmp: a folder of the root filesystem mounted over /tmp; measured as part of / if at all, never twice.
		`40 25 259:1 /tmp/systemd-private-abc-xampulse-agent.service-x/tmp /tmp rw shared:1 - xfs /dev/nvme0n1p1 rw`,
		// A separate /home that ProtectHome hides by mounting over it: only the mount on top counts.
		`41 25 259:3 / /home ro shared:5 - ext4 /dev/nvme1n1 rw`,
		`42 41 0:40 / /home ro shared:6 - tmpfs tmpfs ro,mode=000`,
		`43 25 259:4 / /data ro shared:7 - xfs /dev/nvme2n1 ro`,
		`44 25 259:5 / /mnt/my\040disk ro shared:8 - ext4 /dev/nvme3n1 rw`,
		`45 25 259:5 / /srv/same/disk/again ro shared:8 - ext4 /dev/nvme3n1 rw`,
		`46 25 0:50 / /var/lib/docker/overlay2/abc/merged rw - overlay overlay rw`,
		`garbage line`,
	}, "\n")
	got := diskTargets(parseMountinfo([]byte(info)))
	var points []string
	for _, m := range got {
		points = append(points, m.point)
	}
	if strings.Join(points, "|") != "/|/mnt/my disk" {
		t.Fatalf("targets: %q", points)
	}
}

func TestBtrfsSubvolumesAreFilesystemsOfTheirOwn(t *testing.T) {
	info := "25 1 0:30 /@ / rw - btrfs /dev/sda2 rw\n26 25 0:30 /@home /srv rw - btrfs /dev/sda2 rw\n27 25 0:30 /@/var/x /x rw - btrfs /dev/sda2 rw\n"
	got := diskTargets(parseMountinfo([]byte(info)))
	if len(got) != 2 || got[0].point != "/" || got[1].point != "/srv" {
		t.Fatalf("targets: %+v", got)
	}
}

// diskTree is a real folder tree whose files have sizes given here (no need to write gigabytes) and whose "other"
// folder pretends to be another filesystem.
type diskTree struct {
	root  string
	sizes map[string]float64
	dev   map[string]uint64
}

func newDiskTree(t *testing.T) *diskTree {
	return &diskTree{root: filepath.Join(t.TempDir(), "root"), sizes: map[string]float64{}, dev: map[string]uint64{}}
}

func (d *diskTree) file(t *testing.T, rel string, bytes float64) string {
	t.Helper()
	p := filepath.Join(d.root, rel)
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	d.sizes[p] = bytes
	return p
}

func (d *diskTree) lstat(path string) (fileStat, bool) {
	st, ok := lstatEntry(path)
	if !ok {
		return st, false
	}
	st.bytes = d.sizes[path] // folders take no space here, so the sums are exact
	for p, dev := range d.dev {
		if within(path, p) {
			st.dev = dev
		}
	}
	return st, true
}

type fakeDocker struct {
	rep *dockerDiskReport
	err error
}

func (f fakeDocker) diskReport(context.Context) (*dockerDiskReport, error) { return f.rep, f.err }

func TestScanMeasuresFoldersLikeDuAndCountsDockerAsDockerDoes(t *testing.T) {
	d := newDiskTree(t)
	d.file(t, "swapfile", 512*mib)
	d.file(t, "var/log/big.log", 100*mib)
	data := d.file(t, "var/lib/app/data.bin", 200*mib)
	if err := os.Link(data, filepath.Join(d.root, "var/lib/app/again.bin")); err != nil {
		t.Fatal(err)
	}
	d.sizes[filepath.Join(d.root, "var/lib/app/again.bin")] = 200 * mib // the same file under a second name
	d.file(t, "opt/tool/bin", 10*mib)
	d.file(t, "home/user/huge", 300*mib) // hidden by the sandbox: a mount point
	d.file(t, "other/fs/huge", 300*mib)  // another filesystem
	d.dev[filepath.Join(d.root, "other")] = 99
	docker := filepath.Join(d.root, "var/lib/docker")
	d.file(t, "var/lib/docker/overlay2/l/layer", 5000*mib) // never walked: Docker counts it
	d.file(t, "var/lib/docker/volumes/pg/_data/base", 300*mib)
	d.file(t, "var/lib/docker/volumes/old/_data/x", 100*mib)
	d.file(t, "var/lib/docker/containers/aaa/aaa-json.log", 70*mib)

	proc := writeProc(t, map[string]string{"self/mountinfo": "25 1 259:1 / " + d.root + " ro - xfs /dev/nvme0n1p1 rw\n" +
		"26 25 0:40 / " + filepath.Join(d.root, "home") + " ro - tmpfs tmpfs ro\n"})
	rep := &dockerDiskReport{
		Root:       docker,
		LayersSize: 1024 * mib,
		Images:     []dockerImage{{Name: "app:1", Size: 700 * mib, Shared: 100 * mib, Containers: 1}, {Name: "untagged 0123456789ab", Size: 400 * mib, Shared: 0}},
		Containers: []dockerContainerDisk{{ID: "aaa", Name: "app", SizeRw: 50 * mib, Running: true, Volumes: []string{"pg"}},
			{ID: "bbb", Name: "old-job", SizeRw: 10 * mib}},
		Volumes: []dockerVolume{{Name: "pg", Mountpoint: filepath.Join(docker, "volumes/pg/_data"), Local: true},
			{Name: "old", Mountpoint: filepath.Join(docker, "volumes/old/_data"), Local: true}, {Name: "nfs", Mountpoint: "/mnt/nfs"}},
		BuildCache: []dockerBuildCache{{Size: 80 * mib}, {Size: 20 * mib, InUse: true}, {Size: 5 * mib, Shared: true}},
	}
	env := diskEnv{procRoot: proc, lstat: d.lstat, now: time.Now, sleep: sleepContext, docker: fakeDocker{rep: rep},
		maxEntries: diskMaxEntries, maxDuration: time.Minute}
	r := scanDisk(context.Background(), env)

	if r.Docker == nil {
		t.Fatal("no Docker usage")
	}
	wantDocker := map[string][2]float64{
		"images":      {1024 * mib, 424 * mib}, // all layers; what the used image does not share is kept
		"containers":  {60 * mib, 10 * mib},    // the stopped container's layer could go
		"logs":        {70 * mib, 0},
		"volumes":     {400 * mib, 100 * mib}, // no container refers to "old"; the NFS volume is not on this disk
		"build_cache": {100 * mib, 80 * mib},  // the shared record is not counted twice
	}
	for k, v := range wantDocker {
		if r.Docker.Totals[k] != v {
			t.Errorf("docker %s = %v MiB, want %v MiB", k, inMiB(r.Docker.Totals[k]), inMiB(v))
		}
	}
	if r.Docker.Bytes != 1654*mib {
		t.Errorf("docker all = %v MiB", r.Docker.Bytes/mib)
	}
	if it := r.Docker.Items[0]; it.Name != "app:1" || it.Kind != "image" || !it.InUse || it.Bytes != 600*mib {
		t.Errorf("biggest item: %+v", it)
	}
	wantRepos := []dockerRepo{{Name: "app", InUse: 1, InUseBytes: 600 * mib}, {Name: "untagged", Unused: 1, UnusedBytes: 400 * mib}}
	if fmt.Sprint(r.Docker.Repos) != fmt.Sprint(wantRepos) {
		t.Errorf("repositories %+v, want %+v", r.Docker.Repos, wantRepos)
	}

	if len(r.Mounts) != 1 {
		t.Fatalf("mounts: %+v", r.Mounts)
	}
	m := r.Mounts[0]
	if !m.Complete || m.Point != d.root {
		t.Errorf("mount: %+v", m)
	}
	// 512 + 100 + 200 (once) + 10 + Docker 1654; nothing from home, the other filesystem or Docker's layers.
	if m.Bytes != 2476*mib {
		t.Errorf("measured %v MiB, want 2476", m.Bytes/mib)
	}
	got := map[string]string{}
	for _, e := range m.Entries {
		got[strings.TrimPrefix(e.Path, d.root)] = e.Kind + " " + mibString(e.Bytes)
	}
	want := map[string]string{
		"/var":             "dir 1954",
		"/var/lib":         "dir 1854",
		"/var/lib/docker":  "docker 1654",
		"/swapfile":        "file 512",
		"/var/lib/app":     "dir 200",
		"/var/log":         "dir 100",
		"/var/log/big.log": "file 100",
	}
	if len(got) != len(want) {
		t.Errorf("entries: %v", got)
	}
	for k, v := range want {
		if got[k] != v {
			t.Errorf("%s = %q, want %q", k, got[k], v)
		}
	}
	if m.Entries[0].Path != filepath.Join(d.root, "var") {
		t.Errorf("biggest first: %+v", m.Entries[0])
	}
}

func TestImagesAddUpPerRepositoryTheRestAsOther(t *testing.T) {
	for in, want := range map[string]string{"akshay172/xamops-service:4dec": "akshay172/xamops-service",
		"registry:5000/team/app:2": "registry:5000/team/app", "registry:5000/team/app": "registry:5000/team/app",
		"nginx": "nginx", "untagged 0123456789ab": "untagged"} {
		if got := imageRepository(in); got != want {
			t.Errorf("imageRepository(%q) = %q, want %q", in, got, want)
		}
	}
	var images []dockerImage
	for i := 0; i < 3; i++ { // one tag in use, two old ones nobody uses
		images = append(images, dockerImage{Name: fmt.Sprintf("akshay172/xamops-service:v%d", i), Size: 700 * mib, Shared: 100 * mib, Containers: map[bool]int{true: 1}[i == 0]})
	}
	for i := 0; i < dockerMaxRepos+1; i++ { // small repositories: with the big one, the two smallest are past the limit
		images = append(images, dockerImage{Name: fmt.Sprintf("tool%02d:latest", i), Size: float64(dockerMaxRepos+1-i) * mib, Shared: -1})
	}
	u := measureDocker(&diskWalker{ctx: context.Background()}, &dockerDiskReport{LayersSize: 4096 * mib, Images: images})
	if len(u.Repos) != dockerMaxRepos+1 {
		t.Fatalf("%d repositories", len(u.Repos))
	}
	if r := u.Repos[0]; r != (dockerRepo{Name: "akshay172/xamops-service", InUse: 1, Unused: 2, InUseBytes: 600 * mib, UnusedBytes: 1200 * mib}) {
		t.Errorf("biggest: %+v", r)
	}
	if r := u.Repos[dockerMaxRepos]; r != (dockerRepo{Name: "other", Unused: 2, UnusedBytes: 3 * mib}) {
		t.Errorf("the rest: %+v", r)
	}
	if len(u.Items) != min(len(images), dockerMaxItems) {
		t.Errorf("items %d", len(u.Items))
	}
}

func inMiB(v [2]float64) [2]float64 { return [2]float64{v[0] / mib, v[1] / mib} }

func mibString(v float64) string { return strconv.FormatFloat(v/mib, 'f', -1, 64) }

func TestWithoutDockerItsFolderIsWalkedLikeAnyOther(t *testing.T) {
	d := newDiskTree(t)
	d.file(t, "var/lib/docker/overlay2/l/layer", 300*mib)
	proc := writeProc(t, map[string]string{"self/mountinfo": "25 1 259:1 / " + d.root + " rw - ext4 /dev/sda1 rw\n"})
	env := diskEnv{procRoot: proc, lstat: d.lstat, now: time.Now, sleep: sleepContext, docker: fakeDocker{err: os.ErrNotExist},
		maxEntries: diskMaxEntries, maxDuration: time.Minute}
	r := scanDisk(context.Background(), env)
	if r.Docker != nil || len(r.Mounts) != 1 || r.Mounts[0].Bytes != 300*mib {
		t.Fatalf("result: %+v", r)
	}
}

func TestTheWalkKeepsItsPaceAndStopsWhenItsBudgetRunsOut(t *testing.T) {
	d := newDiskTree(t)
	for i := 0; i < 700; i++ {
		d.file(t, filepath.Join("many", strings.Repeat("f", 1+i%5)+string(rune('a'+i%26))+string(rune('a'+i/26))), 1*mib)
	}
	proc := writeProc(t, map[string]string{"self/mountinfo": "25 1 259:1 / " + d.root + " rw - ext4 /dev/sda1 rw\n"})
	clock := time.Unix(1_800_000_000, 0)
	slept := time.Duration(0)
	env := diskEnv{procRoot: proc, lstat: d.lstat, now: func() time.Time { return clock },
		sleep: func(_ context.Context, dur time.Duration) { slept += dur; clock = clock.Add(dur) },
		rate:  1000, maxEntries: 512, maxDuration: time.Hour}
	r := scanDisk(context.Background(), env)
	if len(r.Mounts) != 1 || r.Mounts[0].Complete {
		t.Fatalf("a walk cut short says so: %+v", r.Mounts)
	}
	// Paced at 1000 entries a second: 256 entries in, the walk had waited 0.256 s; at 512 it stopped.
	if slept != 256*time.Millisecond {
		t.Errorf("slept %v", slept)
	}

	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	env.maxEntries, env.rate = diskMaxEntries, 0
	if r := scanDisk(ctx, env); len(r.Mounts) != 1 || r.Mounts[0].Complete {
		t.Errorf("an agent that stops stops the walk: %+v", r.Mounts)
	}
}

func TestDockerDiskReportReadsTheAPI(t *testing.T) {
	dir, err := os.MkdirTemp("/tmp", "xpd")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(dir)
	sock := filepath.Join(dir, "d.sock")
	ln, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	anon := strings.Repeat("ab", 32)
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/info":
			_, _ = w.Write([]byte(`{"DockerRootDir":"/var/lib/docker"}`))
		case "/system/df":
			if got := r.URL.Query()["type"]; strings.Join(got, ",") != "image,container,build-cache" {
				t.Errorf("volumes are measured by the agent, not by Docker: %v", got)
			}
			_, _ = w.Write([]byte(`{"LayersSize":1000,"Images":[{"Id":"sha256:0123456789abcdef","RepoTags":["<none>:<none>"],"Size":400,"SharedSize":-1,"Containers":0},
				{"Id":"sha256:ff","RepoTags":["app:1"],"Size":600,"SharedSize":100,"Containers":2}],
				"Containers":[{"Id":"c1","SizeRw":50}],"BuildCache":[{"Size":30,"InUse":true,"Shared":false}]}`))
		case "/containers/json":
			if r.URL.Query().Get("all") != "1" {
				t.Error("stopped containers' logs take space too")
			}
			_, _ = w.Write([]byte(`[{"Id":"c1","Names":["/billops"],"State":"running","Mounts":[{"Type":"volume","Name":"` + anon + `"},{"Type":"bind","Name":""}]},
				{"Id":"c2","Names":["/job"],"State":"exited","Mounts":[]}]`))
		case "/volumes":
			_, _ = w.Write([]byte(`{"Volumes":[{"Name":"` + anon + `","Driver":"local","Mountpoint":"/var/lib/docker/volumes/` + anon + `/_data"},
				{"Name":"shared","Driver":"nfs","Mountpoint":""}]}`))
		default:
			http.NotFound(w, r)
		}
	})}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()

	rep, err := newDockerClient("unix://" + sock).diskReport(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if rep.Root != "/var/lib/docker" || rep.LayersSize != 1000 || len(rep.Images) != 2 || len(rep.Containers) != 2 || len(rep.Volumes) != 2 {
		t.Fatalf("report: %+v", rep)
	}
	if rep.Images[0].Name != "untagged 0123456789ab" || rep.Images[0].Shared != -1 || rep.Images[1].Name != "app:1" || rep.Images[1].Containers != 2 {
		t.Errorf("images: %+v", rep.Images)
	}
	c := rep.Containers[0]
	if c.Name != "billops" || !c.Running || c.SizeRw != 50 || len(c.Volumes) != 1 || c.Volumes[0] != anon[:12] {
		t.Errorf("container: %+v", c)
	}
	if rep.Containers[1].Running || rep.Containers[1].SizeRw != 0 {
		t.Errorf("stopped container: %+v", rep.Containers[1])
	}
	if v := rep.Volumes[0]; v.Name != anon[:12] || !v.Local || v.Mountpoint != "/var/lib/docker/volumes/"+anon+"/_data" {
		t.Errorf("volume: %+v", v)
	}
	if rep.Volumes[1].Local {
		t.Error("an NFS volume is not on this host's disk")
	}
}

func TestScrapeRunsTheDiskScanInTheBackgroundAndEmitsItOnce(t *testing.T) {
	src := testSources(nil, nil, nil, nil, staticIMDS{})
	runs := 0
	src.disk = func(context.Context) diskResult {
		runs++
		return diskResult{At: time.Unix(1_799_999_990, 0),
			Mounts: []mountUsage{{Point: "/", Bytes: 900, Complete: true, Seconds: 4,
				Entries: []diskEntry{{Path: "/var", Bytes: 600, Kind: "dir"}, {Path: "/var/lib/docker", Bytes: 500, Kind: "docker"}, {Path: "/a,b=c", Bytes: 100, Kind: "file"}}}},
			Docker: &dockerUsage{Totals: map[string][2]float64{"images": {400, 100}}, Items: []dockerItem{{Name: "app:1", Kind: "image", InUse: true, Bytes: 300}},
				Repos: []dockerRepo{{Name: "app", InUse: 1, Unused: 3, InUseBytes: 300, UnusedBytes: 100}, {Name: "untagged", Unused: 2, UnusedBytes: 50}}}}
	}
	cfg := defaultConfig()
	cfg.PSI, cfg.ENA, cfg.IMDS, cfg.Listen, cfg.Connections, cfg.Kernel, cfg.JVM, cfg.Memory = false, false, false, false, false, false, false, false
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	s.diskFirstDelay = 0
	if err := s.begin(context.Background(), componenttest.NewNopHost()); err != nil {
		t.Fatal(err)
	}
	md, _ := s.scrape(context.Background()) // starts the scan; nothing to report yet
	if _, ok := metricsByName(md)[MetricDiskDirUsage]; ok {
		t.Fatal("a scan is reported when it has finished")
	}
	s.diskWG.Wait()
	md, _ = s.scrape(context.Background())
	ms := metricsByName(md)
	dirs := ms[MetricDiskDirUsage].Gauge().DataPoints()
	if dirs.Len() != 4 {
		t.Fatalf("%d folder points", dirs.Len())
	}
	seen := map[string]float64{}
	for i := 0; i < dirs.Len(); i++ {
		dp := dirs.At(i)
		if dp.Timestamp() != pcommon.NewTimestampFromTime(time.Unix(1_799_999_990, 0)) {
			t.Error("stamped with when the scan finished")
		}
		p, _ := dp.Attributes().Get("path")
		k, _ := dp.Attributes().Get("type")
		seen[p.Str()+" "+k.Str()] = dp.DoubleValue()
	}
	if seen["/ dir"] != 900 || seen["/var/lib/docker docker"] != 500 || seen["/a_b_c file"] != 100 {
		t.Errorf("points: %v", seen)
	}
	if d := ms[MetricDiskScanDuration].Gauge().DataPoints().At(0); d.DoubleValue() != 4 {
		t.Errorf("duration %v", d.DoubleValue())
	} else if c, _ := d.Attributes().Get("complete"); c.Str() != "true" {
		t.Error("complete label")
	}
	if dk := ms[MetricDockerDiskUsage].Gauge().DataPoints(); dk.Len() != 2*len(dockerKinds) {
		t.Errorf("every kind, total and reclaimable: %d", dk.Len())
	}
	if it := ms[MetricDockerItemUsage].Gauge().DataPoints(); it.Len() != 1 {
		t.Errorf("items %d", it.Len())
	}
	repos := map[string]float64{}
	for _, name := range []string{MetricDockerRepoUsage, MetricDockerRepoImages} {
		dps := ms[name].Gauge().DataPoints()
		for i := 0; i < dps.Len(); i++ {
			r, _ := dps.At(i).Attributes().Get("repository")
			u, _ := dps.At(i).Attributes().Get("in_use")
			repos[name+" "+r.Str()+" "+u.Str()] = dps.At(i).DoubleValue()
		}
	}
	wantRepos := map[string]float64{
		MetricDockerRepoUsage + " app true": 300, MetricDockerRepoUsage + " app false": 100, MetricDockerRepoUsage + " untagged false": 50,
		MetricDockerRepoImages + " app true": 1, MetricDockerRepoImages + " app false": 3, MetricDockerRepoImages + " untagged false": 2,
	}
	if fmt.Sprint(repos) != fmt.Sprint(wantRepos) {
		t.Errorf("repositories %v, want %v (no point for a state with no images)", repos, wantRepos)
	}

	md, _ = s.scrape(context.Background())
	if _, ok := metricsByName(md)[MetricDiskDirUsage]; ok || runs != 1 {
		t.Errorf("reported once, and not scanned again before the interval (runs %d)", runs)
	}
	if err := s.end(context.Background()); err != nil || s.diskCtx.Err() == nil {
		t.Error("shutdown stops a scan in progress")
	}
}
