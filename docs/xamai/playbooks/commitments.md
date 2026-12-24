---
title: Commitments (Reserved Instances, Savings Plans, Azure Reservations)
tags: reservations, savings plans, reserved instances, commitment, coverage, utilisation, expiry
---

# Commitments (Reserved Instances, Savings Plans, Azure Reservations)

## When to use this playbook

Steady usage is billed at on-demand rates, or existing commitments are expiring or underused. XamOps
Reservations shows coverage, utilisation and purchase recommendations.

## Key terms

- **Coverage**: the share of eligible usage paid for by commitments. Low coverage on steady usage means
  paying on-demand rates you could reduce.
- **Utilisation**: the share of purchased commitment actually used. Low utilisation means paying for
  capacity nobody uses.
- **Term**: one or three years. Three years saves more but locks in longer.

## How to decide

1. Commit only to the baseline: usage that has been steady for months and will continue. Leave spiky or
   uncertain usage on demand or Spot.
2. Prefer flexible options when the workload may change: AWS Compute Savings Plans and Azure savings plans
   for compute apply across instance families and regions; Reserved Instances and Azure Reservations are
   cheaper but narrower.
3. Check expiry dates. When a commitment ends, the same usage silently returns to on-demand prices, which
   appears as a cost spike with no change in usage.

## Recommended actions

These are recommendations. Purchases are made by a person with billing access.

- Renew expiring commitments that are well utilised.
- For underused commitments, move matching workloads onto them, or exchange them where the provider allows
  (AWS Convertible Reserved Instances, Azure Reservation exchanges).
- Buy in stages: cover part of the baseline, check utilisation, then cover more.

## Risks

- Commitments are paid whether or not you use them. Overbuying turns savings into waste.
- Rightsize first, then commit. Committing to an oversized fleet locks in the waste.
