---
title: SRE runbook - Disk filling up
tags: sre, disk, filesystem, disk full, disk pressure, inodes, logs, forecast, xampulse, incident
---

# SRE runbook - Disk filling up

## When to use this runbook

A XamPulse incident reports filesystem utilisation above its threshold (disk pressure), or a forecast that a
disk will fill soon, or logs show `No space left on device`.

## Common causes

- Application or system logs growing with no rotation or retention.
- Old Docker images, stopped containers and build caches.
- Temporary files, core dumps or crash reports left behind.
- Database files, backups or exports written to the root disk.
- Running out of inodes (many small files) while space still looks free.

## How to check

1. Look at the growth rate in the window: a steady rise gives a time until full; a jump points to one large write.
2. Search logs for `No space left on device` and for the service that failed to write.
3. On the host, find the largest directories (`du -xh / --max-depth=2 | sort -h` on Linux) and check
   `/var/log`, `/var/lib/docker` and `/tmp` first.
4. Check inode use (`df -i`) if space looks free but writes fail.
5. For Docker hosts, check image and volume use (`docker system df`).

## What it usually is not

- A disk at 85% that grows slowly over weeks is a capacity planning item, not an outage.

## Escalate when

- The disk is above 95%, or a forecast shows it full within a day, on a host that serves users or a database.
