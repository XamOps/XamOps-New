// Package xpec2receiver is the XamPulse EC2 receiver ("xampulse_ec2"): the signals that explain why an EC2 instance
// is slow while CPU looks fine, read on the instance itself at no AWS cost.
//
// Metrics (all names under xp.* so they never collide with upstream semantic conventions):
//
//   - xp.pressure.stall_time (Sum, cumulative, monotonic, seconds; attributes resource=cpu|memory|io,
//     level=some|full). From /proc/pressure/*: the total time tasks were stalled waiting for that resource. Its rate
//     is the fraction of time stalled (0..1), the best single "is this box struggling" signal. Absent when the kernel
//     has PSI disabled.
//   - xp.ena.allowance_exceeded (Sum, cumulative, monotonic, {packet}; attributes device, allowance=bw_in|bw_out|
//     pps|conntrack|linklocal). From the ENA driver's ethtool statistics: packets queued or dropped because the
//     instance went over an AWS network allowance. Any increase means AWS, not the OS, limited the traffic.
//   - xp.ena.conntrack_allowance_available (Gauge, {connection}; attribute device). Tracked connections the
//     instance can still open before hitting its conntrack allowance (Nitro, ENA driver 2.8.1 or later).
//   - xp.ec2.spot.interruption (Gauge 0/1; attributes action, time when 1). The two-minute Spot notice from IMDS.
//   - xp.ec2.rebalance_recommendation (Gauge 0/1; attribute notice_time when 1). Elevated Spot interruption risk.
//   - xp.ec2.maintenance.scheduled (Gauge, {event}). Active scheduled maintenance events from IMDS.
//
// On an Azure VM (azure_events) the same three gauges come from Azure Scheduled Events instead: Preempt (a Spot
// eviction) sets xp.ec2.spot.interruption with action "evict"; Freeze, Reboot, Redeploy and Terminate count as
// scheduled maintenance; xp.ec2.rebalance_recommendation stays 0, since Azure has no such signal.
//   - xp.net.listening (Gauge 1, {socket}; attributes protocol=tcp|udp, port, bind=all|loopback|address, address,
//     and process when connections are read). Listening TCP sockets and bound UDP sockets below 32768 from
//     /proc/net, for the exposure check (what a security group rule could expose) and the process serving each port.
//   - xp.net.connections (Gauge, {connection}; attributes direction=out|in, process, peer, port, peer_process).
//     Established TCP connections of every network namespace (containers included), counted per direction,
//     process, peer and port, at most 300 series, busiest first. out: this host opened it and port is the peer's;
//     in: the peer connected to a port this host listens on and port is the local one. peer is the peer's IP, or
//     "public" for any address outside private, loopback, link-local and 100.64.0.0/10 ranges (internet addresses
//     are never stored), or "local" when the other end is a process on this host, named in peer_process; such a
//     connection is counted once, from the side that opened it. Processes come from /proc/<pid>/fd (needs root).
//   - xp.fs.file_handles (Gauge, {file}; attribute state=allocated|max). From /proc/sys/fs/file-nr: open file
//     handles in the whole system and fs.file-max.
//   - xp.process.open_files (Gauge, {file}; attributes pid, name, limit). Each process holding at least half of its
//     own soft open-file limit (ulimit -n), at most 20, fullest first: the usual cause of "Too many open files".
//   - xp.net.local_ports (Gauge, {port}; attribute state=used|range). Distinct local TCP ports in use inside
//     net.ipv4.ip_local_port_range, and the size of that range: outgoing connections fail when it runs out.
//   - xp.tcp.segments (Sum, cumulative, monotonic, {segment}; attribute type=out|retrans). From /proc/net/snmp:
//     the retransmitted share is packet loss or delay between this host and its peers.
//   - xp.tcp.listen_queue (Sum, cumulative, monotonic, {connection}; attribute event=overflow|drop). From
//     /proc/net/netstat: connections dropped because a listening socket's accept queue was full.
//   - Java (JVM) runtime, from each HotSpot JVM's performance counters (/tmp/hsperfdata_<user>/<pid>, read through
//     /proc/<pid>/root so JVMs in containers are found too; nothing attaches to the JVM). Every point carries jvm (the
//     container's name, else the jar or main class; the pid is added only when two would share a name) and, in a
//     container, container.name:
//   - xp.jvm.heap.used (Gauge, By; attribute generation=young|old). Heap in use per generation.
//   - xp.jvm.heap.committed, xp.jvm.heap.max (Gauge, By). Heap reserved now, and the most it may grow to (-Xmx).
//   - xp.jvm.heap.utilization (Gauge, 1). Heap in use over its maximum, 0..1: near 1 even right after garbage
//     collection, the JVM is about to fail with OutOfMemoryError.
//   - xp.jvm.metaspace.used (Gauge, By). Class metadata, outside the heap.
//   - xp.jvm.gc.time (Sum, cumulative, monotonic, s; attribute collector, as the JVM names it) and xp.jvm.gc.count
//     (Sum, {collection}). Counted from the JVM's start (the start timestamp), so a restart is never a negative rate.
//     The rate of gc.time is the share of time spent collecting.
//   - xp.jvm.safepoint.time (Sum, s). Time every application thread was stopped, GC pauses included.
//   - xp.jvm.threads (Gauge, {thread}; attribute state=live|daemon).
//   - xp.jvm.uptime (Gauge, s), and xp.jvm.info (Gauge 1; attributes pid, version, vm, main). main is only the jar or
//     main class: a command line's arguments often carry passwords and are never read past the first word.
//   - Where the memory goes, every scrape, from /proc/meminfo and each process's /proc/<pid>/status (never its memory):
//   - xp.memory.usage (Gauge, By; attribute kind=apps|shared|file_cache|kernel_cache|kernel|other|free). The RAM split
//     so the kinds add up to MemTotal: apps is AnonPages (heaps and stacks, containers included), shared is Shmem
//     (tmpfs, shared memory), file_cache and kernel_cache are handed back on demand, other is what the kernel does not
//     itemise (huge pages, drivers).
//   - xp.memory.swap (Gauge, By; attribute state=used|free). No points when the host has no swap.
//   - xp.memory.owner.usage (Gauge, By; attributes owner, owner.type=container|process|other, state=resident|swap).
//     Each container (all its processes) and each host program (all processes of that name), with its own allocations
//     (RssAnon, not the files it maps, which are cache) in RAM and in swap: the 15 biggest, the rest as "other". A name
//     the kernel cut at 15 characters is made whole from the program's file name (the command line's first word only).
//   - What fills the disk, measured in the background every disk_usage_interval (15m) and sent once when done, like
//     du -x: allocated blocks, a hard-linked file once, never crossing into another mount, names and sizes only, at
//     most 20,000 entries a second and 5 minutes. Home folders and /tmp, hidden from the agent by its sandbox, are not
//     crossed into: their space is what the filesystem uses beyond what was measured.
//   - xp.disk.dir.usage (Gauge, By; attributes mountpoint, path, type=dir|file|docker). path = mountpoint is all that
//     was measured on the filesystem; then folders and files down to three levels below it, those of at least 64 MiB
//     and 0.5% of it, at most 60, biggest first. type=docker is Docker's data root, as Docker counts it.
//   - xp.disk.scan.duration (Gauge, s; attributes mountpoint, complete=true|false). false: a budget ran out and the
//     sizes are too small.
//   - xp.docker.disk.usage (Gauge, By; attributes kind=images|containers|volumes|build_cache|logs,
//     state=total|reclaimable). As docker system df counts it; reclaimable is what nothing uses (could be deleted).
//     Volumes and each container's folder (its logs) are measured by the agent, at its own pace.
//   - xp.docker.item.usage (Gauge, By; attributes item, kind=image|container|logs|volume, in_use). The 25 biggest:
//     an image's own size (not what it shares), a container's writable layer, its logs, a volume.
//   - xp.docker.repository.usage (Gauge, By) and xp.docker.repository.images (Gauge, {images}); attributes repository
//     (the image name without its tag; "untagged"), in_use. Every image counted, per repository: the 20 biggest
//     repositories, the rest as "other"; a state with no images sends no point.
//
// Every source is optional: a host without PSI, without an ENA interface, or not on EC2 simply produces no points
// for that source (logged once), never an error every interval. ethtool statistics and /proc/pressure are readable
// without privileges; IMDS is read with an IMDSv2 session token.
package xpec2receiver
