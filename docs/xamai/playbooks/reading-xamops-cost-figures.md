---
title: Reading XamOps cost figures
tags: month to date, forecast, last month, anomaly, baseline, currency, savings, xamops
---

# Reading XamOps cost figures

## When to use this playbook

To explain what a figure in XamOps means before acting on it.

## Month to date, forecast and last month

- **Month to date** is spend from the first of the current month up to the latest billing data. Cloud
  billing data usually lags by several hours to a day.
- **Forecast** is the expected total for the whole current month. For AWS accounts on the XamOps dashboard
  it is month to date projected in a straight line to the end of the month, so early in a month, or after
  a one-off charge, it can be far off.
- **Last month** is the closed total for the previous calendar month.

## Cost anomalies

- XamOps compares each service's daily spend with its own recent baseline. **Unexpected spend** is the amount
  above that baseline, not the total for the day.
- When detection says it is **unavailable**, there was not enough history to set a baseline (common for new
  accounts or new services). It does not mean spend is normal.

## Currency

Azure subscriptions are billed in the billing account's currency, which may not be US dollars. XamOps
reports each figure in its billing currency.

## Savings

Waste and rightsizing savings are estimates per month at current prices. A saving shown as zero means the
resource costs almost nothing (for example a rarely used serverless function), not that the estimate failed.
XamOps shows recommendations only; a person makes the change.
