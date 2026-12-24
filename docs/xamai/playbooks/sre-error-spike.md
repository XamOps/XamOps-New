---
title: SRE runbook - Error log spike
tags: sre, errors, exceptions, log spike, log patterns, 5xx, timeouts, connection refused, xampulse, incident
---

# SRE runbook - Error log spike

## When to use this runbook

A XamPulse incident or log pattern shows error or fatal log lines rising well above normal, or a new error
pattern appears.

## Common causes

- A deployment introduced a bug; the new pattern starts at the deployment time.
- A dependency is failing: database connection errors, timeouts, `connection refused`, DNS failures.
- Expired credentials or certificates: authentication and TLS errors.
- Bad input or a traffic change triggering an unhandled path.
- Resource exhaustion on the host (CPU, memory, disk, connection limits) causing timeouts.

## How to check

1. Find the top new or rising patterns and when each first appeared.
2. Compare that time with deployments, configuration changes and certificate expiry dates.
3. Read a few sample lines of the top pattern for the failing dependency or endpoint.
4. Check host CPU, memory and disk at the same time for exhaustion.
5. Check whether other hosts of the same service show the same pattern (one host or all of them).

## What it usually is not

- A steady background level of the same errors, unchanged from the previous period, is usually a known issue,
  not the cause of this incident.

## Escalate when

- Errors affect a user-facing service and keep rising, or a dependency used by many services is failing.
