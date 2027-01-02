package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Standard guidance for each kind of XamPulse incident: what it means in plain words, its usual causes, the steps an
 * engineer takes to fix it and how to see that the fix worked. Written by XamOps (trusted text), shown on the incident
 * page at once, before XamAI has run, and given to XamAI as background so its own fix steps are specific.
 *
 * <p>Show only: every step is for a person to run. Nothing here is executed.
 */
public final class IncidentPlaybook {

    /** Guidance for one kind of incident. Steps may hold a command in backticks. */
    public record Playbook(String key, String title, String meaning, List<String> causes, List<String> steps,
                           List<String> verify) {}

    private static final String AUTO_RESOLVE =
            "XamPulse resolves the incident by itself once every condition in it has stayed clear for 15 minutes.";

    private static final Map<String, Playbook> BY_KEY = new LinkedHashMap<>();

    private static void add(String key, String title, String meaning, List<String> causes, List<String> steps,
                            List<String> verify) {
        List<String> v = new ArrayList<>(verify);
        v.add(AUTO_RESOLVE);
        BY_KEY.put(key, new Playbook(key, title, meaning, List.copyOf(causes), List.copyOf(steps), List.copyOf(v)));
    }

    static {
        add(PredefinedAlertCatalog.CPU_USAGE, "High CPU usage",
                "The server's processors are busy nearly all the time. Requests queue for CPU, so the applications on it answer slowly.",
                List.of("One process stuck in a loop or doing far more work than usual",
                        "More traffic than the instance size can handle",
                        "A scheduled job (backup, report, cron) running at the same time as normal traffic"),
                List.of("Find the process using the CPU: `top -o %CPU` (or `ps aux --sort=-%cpu | head`). Note its name and owner.",
                        "If it is a container: `docker stats --no-stream` shows which container.",
                        "If the process is yours and stuck, restart that one service (for example `sudo systemctl restart <service>`), not the server.",
                        "If the load is real traffic: add instances behind the load balancer, or move to a larger instance type.",
                        "If a scheduled job causes it: move the job to a quieter time or limit it (`nice`, or a container --cpus limit)."),
                List.of("CPU on the Signals chart drops back under the alert threshold.",
                        "The application's response time returns to its usual level."));
        add(PredefinedAlertCatalog.CPU_SPIKE, "Unusual CPU spike",
                "CPU use jumped well above this server's normal level for this time of day. It may not be high yet, but something changed.",
                List.of("A new deploy or configuration change", "A traffic surge or a retry storm from a client",
                        "A new job or an unexpected process"),
                List.of("Check \"What changed\" on this incident for a deploy or change just before the spike.",
                        "Find the process: `top -o %CPU`, or `docker stats --no-stream` for containers.",
                        "If a deploy preceded it, compare the new version's behaviour and consider rolling it back.",
                        "If the process is unexpected, check who started it: `ps -o user,pid,lstart,cmd -p <pid>`."),
                List.of("CPU returns to the server's usual pattern on the Signals chart."));
        add(PredefinedAlertCatalog.MEMORY_USAGE, "High memory usage",
                "The server has little free memory left. When it runs out, Linux kills a process (out of memory) or the server starts swapping and slows down.",
                List.of("An application that slowly grows its memory (a leak)", "A Java heap or cache set larger than the server can hold",
                        "More processes or containers than the instance size was chosen for"),
                List.of("Find the biggest memory user: `ps aux --sort=-%mem | head`, or `docker stats --no-stream` for containers.",
                        "Check whether the kernel already killed something: `dmesg -T | grep -i -E 'killed process|out of memory'`.",
                        "If one service keeps growing, restart it to recover now (`sudo systemctl restart <service>`), then look for the leak.",
                        "For Java, set the heap (-Xmx) to leave room for the OS and other processes.",
                        "If the load is simply larger now, move to an instance type with more memory."),
                List.of("Memory used on the Signals chart drops under the threshold and stays flat instead of climbing."));
        add(PredefinedAlertCatalog.MEMORY_SPIKE, "Unusual memory spike",
                "Memory use rose well above this server's normal level. Something started holding much more memory than usual.",
                List.of("A new deploy with a memory regression", "A large request, upload or report loaded into memory",
                        "A new process or container"),
                List.of("Check \"What changed\" on this incident for a deploy just before the rise.",
                        "Find the process: `ps aux --sort=-%mem | head`, or `docker stats --no-stream`.",
                        "If a deploy preceded it, consider rolling back that version while you look for the cause."),
                List.of("Memory returns to its usual level on the Signals chart."));
        add(PredefinedAlertCatalog.DISK_PRESSURE, "Disk almost full",
                "A disk on the server is nearly full. When it fills, applications fail to write logs, files or database data, and many crash.",
                List.of("Log files that are never rotated or deleted", "Old deploy artifacts, Docker images or build caches",
                        "A database or upload folder that has grown", "Core dumps or temporary files left behind"),
                List.of("See which disk is full: `df -h`.",
                        "Find what uses the space: `sudo du -xh --max-depth=2 / | sort -h | tail -20` (use the full mount point instead of /).",
                        "Logs: `sudo journalctl --vacuum-size=500M`, and make sure logrotate covers your app's log folder.",
                        "Docker: `docker system df`, then `docker image prune -a` to remove unused images (check first that nothing needs them).",
                        "If the data is needed, grow the EBS volume in the AWS console, then `sudo growpart` and `sudo resize2fs` (or `xfs_growfs`)."),
                List.of("`df -h` shows the disk under the threshold.", "The Disk chart stops climbing."));
        add(PredefinedAlertCatalog.DISK_FORECAST, "Disk will be full soon",
                "At the current rate, a disk on this server fills within the forecast period. Nothing has failed yet; this is time to act before it does.",
                List.of("Logs or data growing steadily without cleanup", "A backup or export written to the local disk"),
                List.of("Find what is growing: `sudo du -xh --max-depth=2 / | sort -h | tail -20`, and compare again in an hour.",
                        "Set up rotation or retention for what grows (logrotate, database retention, S3 lifecycle for exports).",
                        "If the growth is expected, grow the EBS volume before the forecast date."),
                List.of("The Disk chart flattens, so the forecast moves out or disappears."));
        add(PredefinedAlertCatalog.MEMORY_FORECAST, "Memory will run out soon",
                "Memory use is rising steadily and, at this rate, reaches 100%. A steady rise that never drops is the usual sign of a memory leak.",
                List.of("A memory leak in an application", "A cache with no size limit"),
                List.of("Find the process whose memory grows: run `ps aux --sort=-%mem | head` now and again later.",
                        "Restart that service before it runs out, to buy time.",
                        "Give the owning team the process name and the growth rate from the Signals chart, so they can find the leak."),
                List.of("Memory stops climbing on the Signals chart."));
        add(PredefinedAlertCatalog.HOST_UNREACHABLE, "Server stopped reporting",
                "XamPulse stopped receiving data from this server. Either the server is down or unreachable, or only the XamPulse agent stopped.",
                List.of("The instance was stopped, terminated or replaced (Auto Scaling, Spot interruption)",
                        "The instance is frozen: out of memory, full disk, or a kernel problem",
                        "A network or security group change blocks outbound traffic",
                        "Only the XamPulse agent stopped or crashed"),
                List.of("Read \"EC2 status\" on this incident: it says whether AWS sees the instance running and whether its status checks pass.",
                        "If the instance is stopped or terminated and that was not planned, check its Auto Scaling group activity or Spot interruption history.",
                        "If it runs but fails a status check, view the system log in the EC2 console (Actions › Monitor › Get system log), then reboot it from the console.",
                        "If it runs and passes checks, connect (SSM Session Manager or SSH) and check the agent: `sudo systemctl status xampulse-agent`, and `sudo systemctl restart xampulse-agent` if it stopped.",
                        "Check that your application on it still answers (its health URL or port)."),
                List.of("The server reports again: its metrics reappear on the Signals chart."));
        add(PredefinedAlertCatalog.CONTAINER_DOWN, "Container stopped",
                "A container that was running stopped and did not come back. Whatever it served is down unless another copy is running.",
                List.of("The application crashed on start or during work", "It ran out of memory and was killed",
                        "Someone or a deploy stopped it", "A missing config, secret or dependency after a change"),
                List.of("See how it ended: `docker ps -a --filter name=<container>` (the exit code), then `docker logs --tail 100 <container>`.",
                        "Exit code 137 usually means it was killed for memory: check `docker inspect <container> --format '{{.State.OOMKilled}}'`.",
                        "Fix what the logs show (config, secret, dependency), then start it: `docker start <container>` or redeploy it.",
                        "Give it a restart policy so it recovers on its own next time (`--restart unless-stopped`)."),
                List.of("`docker ps` shows the container running.", "Its service answers requests again."));
        add(PredefinedAlertCatalog.CONTAINER_RESTARTING, "Container keeps restarting",
                "A container crashes and is restarted again and again. Each restart drops its requests, and it may never become healthy.",
                List.of("The application crashes on start (bad config, missing secret, failed migration)",
                        "It is killed for memory soon after starting", "A failing health check restarts it"),
                List.of("Read why it crashes: `docker logs --tail 200 <container>` (the last lines before each restart).",
                        "Check for memory kills: `docker inspect <container> --format '{{.State.OOMKilled}} {{.RestartCount}}'`.",
                        "If a deploy preceded it (see \"What changed\"), roll back to the previous image.",
                        "If it is memory, raise the container's memory limit or lower the app's heap."),
                List.of("The restart count stops rising: `docker inspect <container> --format '{{.RestartCount}}'`."));
        add(PredefinedAlertCatalog.CPU_STEAL, "CPU taken by AWS (steal)",
                "The server waits for CPU that AWS gives to other work. On burstable instances (t2, t3, t4g) this means CPU credits ran out, so the server is throttled.",
                List.of("A t-family instance that used up its CPU credits", "A noisy neighbour on shared hardware (rare)"),
                List.of("In the EC2 console, check the instance's CPUCreditBalance: near zero confirms credits ran out.",
                        "Short term: switch the instance to Unlimited credit mode (costs extra while it bursts).",
                        "Long term: move to a larger or non-burstable instance type (m, c, r families)."),
                List.of("CPU steal on the Signals chart drops to near zero."));
        add(PredefinedAlertCatalog.IO_WAIT, "Disk too slow (I/O wait)",
                "Processes are waiting for the disk. The disk cannot keep up with the reads and writes asked of it, so everything that touches disk slows down.",
                List.of("An EBS volume at its IOPS or throughput limit (gp2 credits, or a small gp3)",
                        "A backup, index rebuild or large copy", "Heavy swapping because memory is short"),
                List.of("See which process does the I/O: `sudo iotop -o` (or `pidstat -d 1`).",
                        "Check the volume's limits in the EC2 console (volume type, IOPS, throughput) and its BurstBalance if it is gp2.",
                        "If swap is busy, fix memory first (see the memory alert steps).",
                        "Raise IOPS and throughput (gp3 settings), or move heavy batch work off peak hours."),
                List.of("I/O wait on the Signals chart drops back to its usual level."));
        add(PredefinedAlertCatalog.NETWORK_ALLOWANCE, "Network limit reached",
                "AWS dropped or delayed this server's network packets because it went over the instance type's network allowance. Connections time out or are slow.",
                List.of("More bandwidth or packets per second than the instance type allows",
                        "Too many tracked connections", "Heavy DNS or metadata-service traffic (link-local limit)"),
                List.of("Check which allowance was exceeded in the incident text (bandwidth, packets per second, connections or link-local).",
                        "For bandwidth or packets: move to an instance type with higher network performance.",
                        "For link-local (DNS): add a local DNS cache, for example systemd-resolved or dnsmasq.",
                        "For connections: reuse connections (keep-alive, pooling) instead of opening new ones."),
                List.of("No new allowance drops in the incident's signals for 15 minutes."));
        add(PredefinedAlertCatalog.CONNTRACK_FULL, "Connection table almost full",
                "Linux tracks every network connection in a table. When it fills, new connections are dropped silently and clients see timeouts.",
                List.of("A traffic surge or many short-lived connections", "Connections not closed by an application",
                        "A table size too small for the traffic"),
                List.of("See the usage: `sudo sysctl net.netfilter.nf_conntrack_count net.netfilter.nf_conntrack_max`.",
                        "Check `dmesg -T | grep conntrack` for \"table full, dropping packet\".",
                        "Raise the limit now: `sudo sysctl -w net.netfilter.nf_conntrack_max=<double the current>` and persist it in /etc/sysctl.d/.",
                        "Reduce new connections: connection pooling and keep-alive in the applications."),
                List.of("nf_conntrack_count stays well under nf_conntrack_max."));
        add(PredefinedAlertCatalog.RESOURCE_PRESSURE, "Tasks stalled (pressure)",
                "Processes on this server spend a lot of time waiting for memory, disk or CPU. The server is overloaded even if no single number looks extreme.",
                List.of("Memory too small (reclaim and swapping)", "Disk too slow", "Too much work for the CPU"),
                List.of("See which resource: `cat /proc/pressure/memory /proc/pressure/io /proc/pressure/cpu`.",
                        "Memory: follow the high memory steps. I/O: follow the disk I/O steps. CPU: follow the high CPU steps.",
                        "If it is overloaded in general, move to a larger instance type or spread the work."),
                List.of("The pressure values in /proc/pressure fall back under the thresholds."));
        add(PredefinedAlertCatalog.FILE_HANDLES, "Too many open files",
                "The server is close to its limit of open files and sockets. When it is reached, applications fail to open files or accept connections (\"Too many open files\").",
                List.of("An application leaking file handles or sockets", "A limit set too low for the load"),
                List.of("See which process holds them: `sudo lsof -n | awk '{print $2, $1}' | sort | uniq -c | sort -rn | head`.",
                        "Restart the leaking service to recover now, then report the leak to its owner.",
                        "If the load really needs more, raise the limit (`fs.file-max` in sysctl, and LimitNOFILE in the service's systemd unit)."),
                List.of("`cat /proc/sys/fs/file-nr` shows usage well under the limit."));
        add(PredefinedAlertCatalog.EC2_EVENT, "AWS event for this instance",
                "AWS announced something that affects this instance: a Spot interruption (about 2 minutes' notice), a rebalance recommendation, or scheduled maintenance.",
                List.of("Spot capacity reclaimed by AWS", "Hardware retirement or scheduled maintenance"),
                List.of("Read the event in the incident text to see which one and when.",
                        "Spot interruption: make sure another instance takes the traffic (Auto Scaling group, load balancer). Nothing to fix on this instance.",
                        "Scheduled maintenance or retirement: stop and start the instance before the date (it moves to new hardware), in a quiet period.",
                        "If this server cannot be interrupted, run it on On-Demand instead of Spot."),
                List.of("The event is gone from the instance's Events in the EC2 console, or the replacement instance reports."));
        add(PredefinedAlertCatalog.LOAD_PER_CORE, "Server overloaded (load)",
                "More tasks want to run than the server has CPU cores, for 10 minutes. Work queues up, so everything is slower.",
                List.of("Too much CPU work for the instance size", "Processes stuck waiting on a slow disk or network share"),
                List.of("Check CPU and I/O wait on the Signals chart: high CPU means too much work, high I/O wait means a slow disk.",
                        "Find the busy processes: `top`, and `ps -eo state,pid,cmd | grep '^D'` for ones stuck on disk.",
                        "Follow the high CPU or disk I/O steps for what you find."),
                List.of("Load per core drops back under the threshold."));
        add(PredefinedAlertCatalog.JVM_HEAP, "Java heap almost full",
                "A Java application's memory stays nearly full even right after garbage collection. It is about to fail with OutOfMemoryError.",
                List.of("A memory leak in the application", "A heap (-Xmx) too small for the current load", "A large query or request loaded into memory"),
                List.of("Take a heap histogram before restarting, for the developers: `jcmd <pid> GC.class_histogram | head -30`.",
                        "Restart the application to recover now.",
                        "If the load grew, raise -Xmx, leaving memory for the OS (the server must have that much free).",
                        "Give the histogram to the owning team to find what grows."),
                List.of("Heap after garbage collection stays well below the maximum on the Signals chart."));
        add(PredefinedAlertCatalog.JVM_GC, "Java spends its time collecting garbage",
                "A Java application spends a large part of its time in garbage collection. Its requests pause during each collection; this usually comes just before OutOfMemoryError.",
                List.of("Heap almost full (see the heap alert)", "Very high allocation from one request type"),
                List.of("Check the heap on the Signals chart: if it is nearly full, follow the Java heap steps.",
                        "Otherwise capture what allocates: `jcmd <pid> GC.class_histogram | head -30` twice, a minute apart.",
                        "Restart the application if it is unresponsive, then raise -Xmx or fix the allocation."),
                List.of("GC time on the Signals chart drops under the threshold."));
        add(PredefinedAlertCatalog.PORT_STOPPED, "Application stopped listening",
                "A port that has been open for the last day stopped accepting connections, while the server itself is still up. The application behind it is probably down.",
                List.of("The application crashed or was stopped", "It failed to start after a deploy or restart", "It listens on a different port after a config change"),
                List.of("Check what listens now: `sudo ss -ltnp | grep :<port>`.",
                        "Find the service and its state: `sudo systemctl status <service>` or `docker ps -a`.",
                        "Read its last log lines: `sudo journalctl -u <service> -n 100` or `docker logs --tail 100 <container>`.",
                        "Fix what the log shows and start it again; if a deploy preceded it, roll back."),
                List.of("`ss -ltnp` shows the port listening again, and the application answers."));
        add(PredefinedAlertCatalog.SERVICE_DOWN, "Service down or crashing",
                "A service that ran all day has no running process, or it keeps crashing and restarting, while the server is still up.",
                List.of("The application crashed (bug, missing dependency, bad config)", "It was killed for memory", "It was stopped by a person or a deploy"),
                List.of("See its state: `sudo systemctl status <service>`.",
                        "Read why it stopped: `sudo journalctl -u <service> -n 200 --no-pager`.",
                        "Check for a memory kill: `dmesg -T | grep -i 'killed process'`.",
                        "Fix the cause and start it: `sudo systemctl start <service>`; if a deploy preceded it, roll back."),
                List.of("`systemctl status <service>` shows active (running) and it stays up."));
        add(PredefinedAlertCatalog.APM_ERROR_SPIKE, "Requests failing",
                "Many more of a service's requests fail than usual. Users of this service are getting errors now.",
                List.of("A bad deploy", "A dependency that is down (database, another API, a queue)", "Expired credentials or certificates"),
                List.of("Check \"What changed\" on this incident: a deploy just before the spike is the usual cause; roll it back if so.",
                        "Open the service in Services to see which endpoints fail and their error messages.",
                        "Check the service's dependencies (database, other APIs) for the same time.",
                        "Read the error logs for the service around the start time."),
                List.of("The service's error rate returns to its usual level."));
        add(PredefinedAlertCatalog.APM_LATENCY_SPIKE, "Requests slow",
                "A service answers much more slowly than it usually does. Users wait longer, and some requests may time out.",
                List.of("A slow database query or missing index", "A dependency that became slow", "A CPU or memory limit on the server or container", "A bad deploy"),
                List.of("Open the service in Services to see which endpoints slowed down.",
                        "Check \"What changed\" for a deploy before the slowdown.",
                        "Check the host CPU, memory and the container CPU limit on the Signals chart.",
                        "Check the database: slow queries and connections for the same time."),
                List.of("The service's 95th percentile response time returns to its usual level."));
        add(PredefinedAlertCatalog.APM_TRAFFIC_STOPPED, "Service receives no requests",
                "A service that normally gets requests every minute received none for 10 minutes, while its servers still report. Users may be unable to reach it.",
                List.of("A load balancer, DNS or routing change", "The service's health check fails, so it was taken out of the load balancer",
                        "An upstream service or client stopped sending"),
                List.of("Call the service's public URL yourself and see what you get.",
                        "Check the load balancer's target group: are the targets healthy?",
                        "Check \"What changed\" for DNS, load balancer or security group changes.",
                        "Check that the application is running and listening on its port."),
                List.of("Requests to the service appear again in Services."));
        add(PredefinedAlertCatalog.LOG_ERROR_BURST, "Burst of errors in logs",
                "An application is writing many more error lines than usual, or a new error message appeared several times. Something in it started failing.",
                List.of("A bad deploy", "A dependency that fails (database, API, disk)", "Bad input or a changed data format"),
                List.of("Read the error lines on this incident (the timeline) and in Logs for the same host and time.",
                        "Check \"What changed\" for a deploy just before the burst.",
                        "If the error names a dependency, check that dependency first."),
                List.of("The error count in Logs drops back to its usual rate."));
        add(PredefinedAlertCatalog.SWAP_USAGE, "High swap usage",
                "The server moved memory to disk (swap) because RAM is short. Everything that needs that memory back waits for the disk, so applications slow down.",
                List.of("Not enough RAM for the processes on the server", "One process using much more memory than usual"),
                List.of("Find the biggest memory users: `ps aux --sort=-%mem | head`.",
                        "Restart or limit the process that grew, then follow the high memory steps.",
                        "If memory is simply too small, move to an instance type with more RAM."),
                List.of("Swap used on the Signals chart drops under the threshold."));
        add(PredefinedAlertCatalog.SWAP_IN, "Memory read back from swap",
                "The server is reading memory back from disk right now, steadily. It is short of memory at this moment, and processes stall while they wait.",
                List.of("Not enough RAM for the current load", "A process that grew (leak or large job)"),
                List.of("Find the biggest memory users: `ps aux --sort=-%mem | head` (or `docker stats --no-stream`).",
                        "Lower that process's memory use (restart, smaller heap or cache), or add RAM by changing the instance type."),
                List.of("Swap-in rate on the Signals chart drops to near zero."));
        add(PredefinedAlertCatalog.CONTAINER_MEMORY_LIMIT, "Container near its memory limit",
                "A container uses almost all the memory it is allowed. When it reaches the limit, the kernel kills it (out of memory) and it restarts.",
                List.of("The container's memory limit is too low for its work", "The application inside leaks memory",
                        "A Java heap larger than the container limit"),
                List.of("Check the container's usage and limit: `docker stats --no-stream <container>`.",
                        "If usage grows steadily, restart it to recover now and report the leak.",
                        "Raise the limit (`docker update --memory <size> <container>`, or the memory setting in your compose or task definition).",
                        "For Java, keep -Xmx about 75% of the container limit."),
                List.of("`docker stats` shows the container well under its limit."));
        add(PredefinedAlertCatalog.CONTAINER_CPU_LIMIT, "Container held back by its CPU limit",
                "A container is throttled: it wants more CPU than its limit allows, so its requests wait even when the server has idle CPU.",
                List.of("A CPU limit (--cpus) set too low for the current load", "More work than usual in the container"),
                List.of("See its CPU use against the limit: `docker stats --no-stream <container>`.",
                        "Raise the limit: `docker update --cpus <n> <container>` (or the CPU setting in compose or the task definition).",
                        "If the work grew, add another copy of the container instead."),
                List.of("The container's throttled share drops under the threshold."));
        add(PredefinedAlertCatalog.CLOUDWATCH_ALARM, "CloudWatch alarm",
                "One of your own CloudWatch alarms went into ALARM. The alarm's name, metric and description on this incident say what it watches.",
                List.of("Whatever the alarm watches crossed its threshold (see the metric and reason in the incident text)"),
                List.of("Read the alarm's reason and metric in the incident text, and the alarm's own notes (its description).",
                        "Open the alarm in the CloudWatch console to see the metric's graph around the alarm time.",
                        "Fix what the metric shows, using the alarm's description or your runbook for it."),
                List.of("The alarm returns to OK in CloudWatch (XamPulse records it)."));
        add(PredefinedAlertCatalog.CRYPTO_MINING, "Possible crypto mining",
                "A process on this server behaves like a crypto miner: it uses a lot of CPU and connects to, or looks up, a mining pool. This usually means the server was broken into.",
                List.of("A weak or leaked password, or an exposed service that was exploited", "A compromised container image or dependency"),
                List.of("Treat it as a security incident: tell your security owner before changing anything.",
                        "Record the process first: `ps -o user,pid,ppid,lstart,cmd -p <pid>` and `sudo ls -l /proc/<pid>/exe`.",
                        "Cut it off: block outbound traffic to the pool in the security group, then stop the process.",
                        "Look for how it got in and how it restarts (crontab -l for every user, systemd units, ~/.ssh/authorized_keys).",
                        "Safest: replace the server from a clean image and rotate the credentials it had."),
                List.of("No miner process runs and the server makes no connections to mining pools."));
    }

    private static final Playbook RULE = new Playbook("rule", "Custom alert rule",
            "One of your own XamPulse alert rules fired. The rule's name and the value in the timeline say what crossed its threshold.",
            List.of("Whatever the rule's metric measures went past its threshold"),
            List.of("Read the rule's value and host in the timeline.",
                    "Open the metric on the Signals chart to see when it changed and whether it is still high.",
                    "Check \"What changed\" for a deploy or configuration change just before it."),
            List.of("The rule's metric returns under its threshold.", AUTO_RESOLVE));

    private IncidentPlaybook() {}

    /** The guidance for one condition key, or null when there is none. */
    public static Playbook forKey(String conditionKey) {
        return conditionKey == null ? null : BY_KEY.get(conditionKey);
    }

    /** Every condition key with guidance (for tests). */
    public static Set<String> keys() {
        return BY_KEY.keySet();
    }

    /**
     * The guidance for an incident: one per predefined condition in it, in the order they joined; a rule incident gets
     * the generic rule guidance. Security incidents have their own page section and get none.
     */
    public static List<Playbook> forIncident(String origin, Set<String> conditionKeys) {
        List<Playbook> out = new ArrayList<>();
        if ("RULE".equals(origin)) {
            out.add(RULE);
            return out;
        }
        if (conditionKeys == null || "SECURITY".equals(origin)) {
            return out;
        }
        for (String k : conditionKeys) {
            Playbook p = forKey(k);
            if (p != null && out.size() < 4) {
                out.add(p);
            }
        }
        return out;
    }

    /** The condition keys in an incident's stored summary JSON; empty when there are none or it cannot be read. */
    public static Set<String> conditionKeys(ObjectMapper mapper, String summaryJson) {
        Set<String> out = new LinkedHashSet<>();
        if (mapper == null || summaryJson == null || summaryJson.isBlank()) {
            return out;
        }
        try {
            JsonNode keys = mapper.readTree(summaryJson).path("conditionKeys");
            for (JsonNode k : keys) {
                if (k.isTextual() && !k.asText().isBlank()) {
                    out.add(k.asText());
                }
            }
        } catch (Exception e) {
            // unreadable summary: no guidance
        }
        return out;
    }

    /** The guidance as plain text for XamAI's instructions. */
    public static String asText(List<Playbook> playbooks) {
        StringBuilder sb = new StringBuilder();
        for (Playbook p : playbooks) {
            sb.append("Standard guidance for \"").append(p.title()).append("\" incidents:\n");
            sb.append("What it means: ").append(p.meaning()).append('\n');
            sb.append("Usual causes:\n");
            p.causes().forEach(c -> sb.append("- ").append(c).append('\n'));
            sb.append("Usual fix steps:\n");
            p.steps().forEach(s -> sb.append("- ").append(s).append('\n'));
            sb.append('\n');
        }
        return sb.toString().strip();
    }
}
