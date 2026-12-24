---
title: Storage spend spike (Azure Storage, Amazon S3, managed disks)
tags: storage, blob, s3, disks, snapshots, transactions, anomaly, spike
---

# Storage spend spike (Azure Storage, Amazon S3, managed disks)

## When to use this playbook

Storage spend (Azure Storage accounts, Amazon S3, managed disks or EBS volumes) rose above its baseline.
XamOps shows this as a cost anomaly on the storage service.

## Common causes

- Data growth: a backup, log export, data pipeline or application started writing much more data.
- Transactions, not capacity: a job reads or lists objects in a tight loop. Storage bills per operation,
  so millions of small requests can cost more than the data itself.
- Data retrieval or early deletion charges after reading or deleting data in a cool, cold or archive tier.
- Snapshots or backups piling up with no retention policy.
- Redundancy changed to a more expensive option (for example from locally redundant to geo-redundant).
- Data egress from storage to the internet or another region, billed as storage or networking.

## How to check

1. Split the storage cost by meter: capacity, transactions (operations), retrieval, and data transfer.
   The meter that grew tells you which cause applies.
2. Find which storage accounts or buckets grew. In Azure, Storage account metrics show used capacity and
   transaction count; in AWS, S3 Storage Lens or bucket metrics show the same.
3. For a transaction spike, find the caller: the application, a scanner, a backup tool, or a sync job.
4. List snapshots and backups older than the retention you need.

## Recommended actions

These are recommendations. XamOps does not change resources.

- Add lifecycle rules: move data that is rarely read to cool or infrequent-access tiers, archive or delete
  it after the retention period. Check minimum storage durations first, or early deletion fees apply.
- Fix the job causing excess transactions (batch requests, cache results, stop polling loops).
- Delete orphaned snapshots and old backups past their retention, after confirming nothing depends on them.
- Use the cheapest redundancy that meets the recovery requirement for each data set.
- Keep compute and the storage it reads in the same region to avoid transfer charges.

## Risks

- Archive tiers can take hours to restore and charge per GB retrieved.
- Deleting a snapshot can break a restore plan. Confirm the owner and retention policy.
