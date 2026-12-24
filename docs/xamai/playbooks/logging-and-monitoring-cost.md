---
title: Logging and monitoring costs (CloudWatch, Azure Monitor, Log Analytics)
tags: cloudwatch, log analytics, azure monitor, logs, ingestion, retention, metrics
---

# Logging and monitoring costs (CloudWatch, Azure Monitor, Log Analytics)

## When to use this playbook

Monitoring spend rose: Amazon CloudWatch, Azure Monitor or Log Analytics. Log ingestion is billed per GB,
so a noisy service or a debug log level can multiply cost quickly.

## Common causes

- Debug or verbose logging left on after an incident.
- A new service, agent or diagnostic setting sending everything to the workspace.
- Long retention on high-volume logs.
- Many custom metrics or high-resolution metrics.

## How to check

1. Find the largest log sources by volume: in Log Analytics, the Usage table shows ingested GB by data
   type; in CloudWatch, log group stored and ingested bytes.
2. Compare against the anomaly start date to find what changed.
3. Check retention settings on the largest log groups or tables.

## Recommended actions

These are recommendations. XamOps does not change logging settings.

- Lower log levels to info or warning in production; keep debug for short, targeted periods.
- Filter at the source: drop health-check and repetitive logs before they are ingested.
- Set retention to what you need; archive older logs to cheaper storage.
- In Azure, set a daily cap on Log Analytics workspaces that must not overrun, and use the Basic logs plan
  for high-volume logs that are rarely queried.

## Risks

- A daily cap stops ingestion once reached, which can hide the data you need during an incident.
- Dropping logs you later need for audit or security can breach a compliance requirement.
