---
title: SRE runbook - Memory pressure and out-of-memory
tags: sre, memory, oom, out of memory, swap, paging, leak, jvm heap, xampulse, incident
---

# SRE runbook - Memory pressure and out-of-memory

## When to use this runbook

A XamPulse incident reports memory utilisation above its threshold or a memory spike, or logs show the
kernel killing processes (OOM killer) or applications failing to allocate memory.

## Common causes

- A memory leak: usage climbs steadily over hours or days and drops only after a restart.
- A sudden load increase or a large request that loads too much data at once.
- Too many processes or containers packed onto one host.
- A JVM heap or container memory limit set above what the host has.
- Page cache counted as used memory by some tools; this is reclaimable and usually not a problem.

## How to check

1. Look at the shape over the window: a steady climb points to a leak, a step change to a deployment or load.
2. Search logs for `Out of memory`, `oom-kill`, `Killed process`, `OutOfMemoryError` or `Cannot allocate memory`.
3. Check whether a process restarted at the same time; a restart right after the peak suggests the OOM killer.
4. On the host, list the top processes by resident memory (`ps aux --sort=-rss` on Linux).
5. Check swap or paging activity; heavy paging makes the host slow even before anything is killed.

## What it usually is not

- High memory with no errors, no paging and stable response times is often cache and needs no action.

## Escalate when

- Processes are being killed, or the host is paging heavily and users see slow responses or errors.
- Memory climbs again after each restart (a leak needs a code fix, not a restart).
