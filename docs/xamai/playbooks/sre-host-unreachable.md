---
title: SRE runbook - Host unreachable or agent not reporting
tags: sre, host unreachable, agent down, heartbeat, no data, stopped, terminated, network, xampulse, incident
---

# SRE runbook - Host unreachable or agent not reporting

## When to use this runbook

A XamPulse incident reports that a host is unreachable or that its agent stopped reporting (missing heartbeat).

## Common causes

- The instance or VM was stopped, deallocated, terminated, or replaced by a scaling group.
- The host is frozen: out of memory, kernel panic, or a full root disk.
- The XamPulse agent stopped, crashed or was removed, while the host itself is fine.
- Network or security group changes block the agent's outbound connection.
- Planned maintenance or a cloud provider event on the underlying hardware.

## How to check

1. Check whether the instance still exists and is running in the cloud console or in XamOps inventory.
2. Look at the last metrics before data stopped: memory or disk near full points to a frozen host.
3. Search the last logs from the host for kernel errors, OOM kills or shutdown messages.
4. If the host is up, check the agent service on it (`systemctl status` for the XamPulse agent on Linux).
5. Check recent network changes: security groups, network security groups, firewall rules, proxies.

## What it usually is not

- A host removed by a scaling group scale-in is expected; XamPulse resolves those once the host is gone.

## Escalate when

- A production host is down and not replaced automatically, or several hosts stop reporting at once.
