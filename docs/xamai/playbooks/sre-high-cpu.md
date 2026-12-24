---
title: SRE runbook - High CPU on a host
tags: sre, cpu, utilisation, load average, runaway process, linux, windows, xampulse, incident
---

# SRE runbook - High CPU on a host

## When to use this runbook

A XamPulse incident reports CPU utilisation above its threshold, a CPU spike, or a high load average on a
host (EC2 instance or Azure VM).

## Common causes

- A runaway or looping process, often after a deployment or a bad input.
- A scheduled job (cron, backup, report, antivirus scan) running at the incident time.
- More traffic than the host can serve, for example a scaling group at its maximum.
- Garbage collection storms in a JVM short of memory, which show as CPU.
- Burstable instances (AWS T family, Azure B series) out of CPU credits, so the host is throttled.
- Noisy neighbours or high steal time on shared hardware.

## How to check

1. Compare CPU and load: CPU at 100% with load far above the core count means work is queueing.
2. Look at when the spike started and whether it lines up with a deployment, a cron schedule or a traffic rise.
3. Read warning and error logs from the same minutes; repeated errors or retries often drive CPU.
4. On the host, find the top processes by CPU (`top` or `htop` on Linux, Task Manager or `Get-Process` on Windows).
5. Check memory at the same time: if memory is also near full, the cause may be swapping or GC, not real work.
6. For burstable sizes, check the CPU credit balance in the cloud console.

## What it usually is not

- A single short spike that recovers within a few minutes is usually a scheduled job, not an outage.
- High CPU with normal response times and no errors may be expected batch work.

## Escalate when

- CPU stays above the threshold for more than 15 minutes and users see errors or timeouts.
- The same host has had the same incident several times in the last month.
