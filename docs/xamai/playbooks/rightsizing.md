---
title: Rightsizing virtual machines and instances
tags: rightsizing, ec2, virtual machines, cpu, memory, instance type, sku
---

# Rightsizing virtual machines and instances

## When to use this playbook

An instance or VM is larger than its workload needs, so it is paying for unused CPU or memory. XamOps
Rightsizing lists these with a suggested smaller size and the monthly saving.

## How to decide

1. Look at at least 14 days of utilisation, including the busiest days. Peak matters more than average for
   user-facing services.
2. CPU alone is not enough. Check memory, disk throughput and network. AWS needs the CloudWatch agent for
   memory metrics; Azure needs VM Insights or the Azure Monitor agent.
3. Prefer staying in the same family one size down, which keeps the same characteristics.
4. Consider newer generations: they often give the same performance for less.
5. Burstable sizes (AWS T family, Azure B series) suit workloads that are mostly idle with short peaks.

## Recommended actions

These are recommendations. XamOps does not resize anything on Azure.

- Resize during a maintenance window. A resize restarts the VM or instance.
- Change one size step at a time and watch utilisation for a week before going further.
- For scaling groups, change the launch template or scale set model, then roll instances.
- After resizing, recheck commitments: a Reservation tied to the old size may no longer apply.

## Expected savings

One size down in the same family is typically close to half the price of the original size, because sizes
usually double in CPU and memory. The exact saving is shown per recommendation in XamOps.

## Risks

- Resizing causes downtime unless the workload runs behind a load balancer with more than one instance.
- Under-sizing a memory-bound workload causes swapping and slow responses, which CPU charts do not show.
