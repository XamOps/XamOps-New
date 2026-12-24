---
title: Compute spend spike (EC2, Azure Virtual Machines)
tags: compute, ec2, virtual machines, anomaly, spike, autoscaling
---

# Compute spend spike (EC2, Azure Virtual Machines)

## When to use this playbook

Compute spend (Amazon EC2, Azure Virtual Machines, VM scale sets) rose well above its baseline for a day
or more. XamOps shows this as a cost anomaly on the compute service.

## Common causes

- New instances or VMs were launched and left running after a test, load run or migration.
- An Auto Scaling group or VM scale set scaled out and did not scale back in, often because the scale-in
  policy is missing or the metric it watches stays high.
- Instances moved to a larger or newer type, or from Spot to On-Demand after Spot capacity was reclaimed.
- Reserved Instance, Savings Plan or Azure Reservation coverage expired, so the same usage is now billed at
  on-demand rates. Spend rises with no change in usage.
- Usage moved into a more expensive region, or Windows or licensed images replaced Linux.

## How to check

1. Compare the anomaly start date with recent deployments and changes in the account.
2. In XamOps, open Cost Management and group the compute service by resource to find which instances grew.
3. Check instance count over the anomaly window, not only cost: more instances points to scaling or
   launches; the same count points to pricing (commitment expiry, instance type, licence).
4. For a scaling group, check its desired, minimum and maximum capacity and the scale-in policy.
5. Check the Reservations page for commitments that ended near the anomaly start date.

## Recommended actions

These are recommendations. XamOps does not change resources; a person with access to the account acts on them.

- Stop or terminate instances that are no longer needed, after confirming the owner.
- Add or fix scale-in policies so capacity follows demand, and set a sensible maximum.
- Rightsize instances with sustained low CPU and memory (see the Rightsizing playbook).
- Renew or replace expired commitments if the usage is steady (see the Commitments playbook).
- Schedule non-production instances to stop outside working hours (XamOps CloudSitter).

## Risks

- Terminating an instance deletes its local instance-store data. Check for attached volumes and backups.
- Lowering a scaling group maximum can cause throttling during real peaks.
