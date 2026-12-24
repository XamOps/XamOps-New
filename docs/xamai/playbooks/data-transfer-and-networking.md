---
title: Data transfer and networking costs
tags: data transfer, egress, nat gateway, bandwidth, cross-region, cross-zone, networking
---

# Data transfer and networking costs

## When to use this playbook

Networking or data transfer charges grew: internet egress, cross-region or cross-zone traffic, NAT gateway
processing, or bandwidth. These often hide inside other services' bills.

## Common causes

- Traffic from private subnets to AWS services or the internet going through a NAT gateway, which charges
  per GB processed as well as per hour.
- Services in different regions or availability zones talking to each other constantly.
- Large downloads served straight from storage or VMs instead of a CDN.
- Backups or replication copying data to another region.

## How to check

1. In XamOps Cost Management, open the data transfer view to see transfer by type (internet, inter-region,
   inter-zone, NAT).
2. Match the largest type to the resources that send it: load balancers, NAT gateways, storage accounts or
   buckets, VMs.
3. For NAT gateway cost, find which subnets and destinations send the most traffic.

## Recommended actions

These are recommendations. XamOps does not change network configuration.

- Use gateway or private endpoints for storage and other platform services (AWS VPC endpoints for S3 and
  DynamoDB, Azure private endpoints and service endpoints) so that traffic skips the NAT gateway.
- Keep chatty services in the same region and, where resilience allows, the same zone.
- Put a CDN (Amazon CloudFront, Azure Front Door) in front of public downloads.
- Compress data in transit and avoid repeated full copies; send changes only.

## Risks

- Moving everything into one zone reduces resilience. Keep multi-zone where availability needs it.
- Private endpoints have their own hourly and per-GB charges; compare before switching.
