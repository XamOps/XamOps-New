---
title: SRE runbook - Container down or restarting
tags: sre, container, docker, restart, crash loop, exit code, oom killed, xampulse, incident
---

# SRE runbook - Container down or restarting

## When to use this runbook

A XamPulse incident reports a Docker container that is down or restarting repeatedly (crash loop).

## Common causes

- The application crashes at start-up: bad configuration, a missing environment variable or secret, or a failed
  database connection.
- The container is killed for exceeding its memory limit (exit code 137, OOMKilled).
- A failing health check makes the runtime restart a container that is still starting.
- A dependency (database, cache, another service) is unavailable, so the app exits.
- A new image version with a bug was deployed.

## How to check

1. Read the container's logs from just before each restart; the last lines usually name the error.
2. Check the exit code: 137 means killed (often memory), 1 or another code means the app exited on its own.
3. Compare the restart time with the latest deployment or image change.
4. Check container memory use against its limit in the window.
5. Check whether dependencies were healthy at the same time.

## What it usually is not

- A single restart after a deployment or a host reboot is expected.

## Escalate when

- The container keeps restarting for more than 10 minutes, or the service it runs is user-facing.
