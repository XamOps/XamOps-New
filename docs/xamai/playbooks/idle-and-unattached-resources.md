---
title: Idle and unattached resources
tags: waste, idle, unattached disks, ebs, public ip, elastic ip, snapshots, load balancer, stopped vm
---

# Idle and unattached resources

## When to use this playbook

XamOps Waste Management lists resources that cost money but do no work. This playbook explains each type
and what to do about it.

## Types of waste

- **Unattached disks** (Azure managed disks, Amazon EBS volumes): billed for provisioned size whether or not
  a VM uses them. Often left behind when a VM is deleted.
- **Stopped VMs that still cost money**: in Azure, a VM that is stopped but not deallocated still bills
  compute; deallocated VMs bill only for their disks. In AWS, a stopped EC2 instance bills only for EBS.
- **Unused public IP addresses**: Azure public IPs and AWS Elastic IPs that are not attached are billed.
  AWS also bills every public IPv4 address, attached or not.
- **Idle load balancers and NAT gateways**: billed per hour even with no traffic.
- **Old snapshots**: snapshots of disks that no longer exist, or older than any retention need.
- **Low-use serverless functions**: AWS Lambda or Azure Functions with very few invocations usually cost
  close to nothing. They appear for tidiness, not savings; XamOps shows their savings as zero.

## How to check

1. Confirm the resource is truly unused: no attachment, no traffic, no recent activity, for at least the
   period XamOps reports.
2. Find the owner from tags (owner, team, project) or the resource group or account it belongs to.
3. For a disk or snapshot, check whether it is the only copy of data someone needs.

## Recommended actions

These are recommendations. XamOps shows waste findings and takes no action itself.

- Snapshot, then delete unattached disks that the owner confirms are not needed. A snapshot costs less than
  the disk and allows recovery.
- Deallocate (Azure) or stop (AWS) VMs that are not needed now; delete them when the owner agrees.
- Release unattached public IPs. Note the address cannot be recovered after release.
- Delete idle load balancers and NAT gateways after checking no route or DNS record points to them.
- Set a snapshot retention policy so old snapshots expire automatically.
- Tag resources with an owner so future waste has someone to ask.

## Risks

- A released public IP may be allow-listed by a customer or partner. Check before releasing.
- A disk that looks unattached may belong to a VM that is being rebuilt.
