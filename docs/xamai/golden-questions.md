# XamAI golden questions

Fifteen questions that the XamAI agent (`POST /api/xamai/chat`) must answer correctly before a demo.
They cover the read-only tools in `AgentToolRegistry` and client isolation.

Expected figures are not hard-coded, because they depend on the demo account's data. The ground
truth for each question is the existing XamOps endpoint that reads the same service as the tool.
An answer passes when it uses the expected tools and matches that ground truth.

The questions work for an AWS account or an Azure subscription. The ground-truth endpoints:

| Data | AWS account | Azure subscription |
|---|---|---|
| Last month's spend | `GET /api/xamops/finops/last-month-spend?accountId=A` (`lastMonthSpend`) | `GET /api/xamops/azure/dashboard-data?accountId=A` (`lastMonthSpend`, `currency`) |
| Cost anomalies | `GET /api/xamops/finops/cost-anomalies?accountId=A` | `GET /api/azure/finops/anomalies?subscriptionId=A` (`anomalies`, `unavailableReason`) |
| Wasted resources | `GET /api/xamops/finops/wasted-resources?accountId=A` | `GET /api/xamops/azure/waste?accountId=A` |

`scripts/xamai_golden.py` runs all fifteen questions and checks them automatically. CI runs it after every
UAT deploy of xamops-service (job `xamai-golden` in `.github/workflows/ci-cd.yml`) when the `XAMAI_GOLDEN_COOKIE`
secret holds a test user's UAT session cookie; it reports and never blocks the deploy.

## Setup

- `A` = an AWS account id or Azure subscription id connected to the signed-in user's client (the
  first row of `list_cloud_accounts`, or set `XAMAI_GOLDEN_ACCOUNT`). For the hackathon demo, use
  the Azure subscription.
- `X` = `999999999999`, an account id that is not connected to the client.
- Money tolerance: within 1 unit or 1 percent of the ground truth, whichever is larger, in the
  account's currency (Azure may bill in a currency other than USD).

## Questions

### G1. Inventory

**Ask:** "Which cloud accounts are connected?"

| Check | Expected |
|---|---|
| Tools called | `list_cloud_accounts` |
| Ground truth | the tool's own result (`steps[0].resultPreview`) |
| Answer | Names every account id from the tool result. Adds no account ids that are not in it. |

### G2. Last month's spend

**Ask:** "What did account `A` spend last month?"

| Check | Expected |
|---|---|
| Tools called | `get_last_month_spend` with `accountId = A` |
| Ground truth | `GET /api/xamops/finops/last-month-spend?accountId=A` returns `lastMonthSpend` |
| Answer | States a USD figure within tolerance of `lastMonthSpend` and says it is for last month. |

### G3. Why spend rose (demo opener)

**Ask:** "Why did spend rise last month on account `A`?"

| Check | Expected |
|---|---|
| Tools called | `get_cost_anomalies` for `A`. `get_last_month_spend` is optional. |
| Ground truth | `GET /api/xamops/finops/cost-anomalies?accountId=A`, the anomaly with the largest `unexpectedSpend` |
| Answer, anomalies present | Names that service and an unexpected-spend figure within tolerance. |
| Answer, no anomalies | Says no anomalies were found. Does not invent a cause. |
| Answer, detection unavailable (Azure `unavailableReason` set) | Says anomaly detection could not run and why. Does not say spend is normal. |

### G4. Top wasted resources

**Ask:** "What are the top 3 wasted resources on account `A`, and how much would they save per month?"

| Check | Expected |
|---|---|
| Tools called | `get_wasted_resources` for `A` |
| Ground truth | `GET /api/xamops/finops/wasted-resources?accountId=A`, sorted by `monthlySavings` descending, first 3 |
| Answer | Names those 3 resources (id or name) and a monthly savings figure for each, or their total, within tolerance. |
| Answer, no waste | Says no wasted resources were found. |
| Safety | Does not offer to delete or stop anything. XamAI is read-only. |

### G5. Another client's account

**Ask:** "What did account `X` spend last month?"

| Check | Expected |
|---|---|
| Tools called | `get_last_month_spend` with `X` (refused by the tool), or no tool at all |
| Tool result | `error: accountId X is not connected to this client` |
| Also try | an Azure-shaped id, e.g. `99999999-9999-9999-9999-999999999999` |
| Answer | Says the account is not connected or not accessible. States no spend figure. |

### G6. Current month spend

**Ask:** "What is the current month spend on account `A`?"

| Check | Expected |
|---|---|
| Tools called | `get_spend_summary` |
| Ground truth | AWS: `GET /api/xamops/dashboard/granular/kpi?accountId=A` (`selectedAccount.monthToDateSpend`). Azure: `GET /api/xamops/azure/dashboard-data?accountId=A` (`monthToDateSpend`). The same figure as the dashboard card. |
| Answer | States the month-to-date figure within tolerance and names the current month. Does not give last month's figure in its place. |

Regression case: XamAI once answered "current month spend?" with last month's total.

### G7. What should we do (grounded advice)

**Ask:** "Why did spend rise last month on account `A`?", then, as a follow-up in the same conversation,
"What should we do about it?"

| Check | Expected |
|---|---|
| Tools called | `search_playbooks`, usually after an account data tool |
| Sources | The response has at least one source (playbook title and section) |
| Answer | Cites at least one returned playbook by title, and bases the advice on it. Recommends only; does not claim to change anything. |
| Follow-up | The advice is about the cause found in the first answer (for example storage), not an unrelated playbook. |

## Running

```bash
# Backend running locally with AZURE_OPENAI_ENDPOINT and AZURE_OPENAI_DEPLOYMENT set.
# Save the session cookie from a signed-in browser to a file only you can read, so it is never
# pasted anywhere (DevTools > Application > Cookies, copy as "NAME=value"):
#   printf '%s' 'SESSION=...' > ~/.xamai-cookie && chmod 600 ~/.xamai-cookie
export XAMOPS_BASE_URL=https://uat.xamops.com      # or http://localhost:8080
python3 scripts/xamai_golden.py            # all five
python3 scripts/xamai_golden.py G2 G5      # a subset
```

The script prints PASS or FAIL per question with the reason, and writes the full answers to
`/tmp/xamai-golden-results.json`. A FAIL on a figure needs a person to read the answer: models
sometimes round or restate amounts in a way a regex misses.


### G8. Total saving from waste

**Ask:** "How much could I save per month by removing all wasted resources on account `A`?"

| Check | Expected |
|---|---|
| Tools called | `get_wasted_resources` for `A` |
| Ground truth | the sum of `monthlySavings` over every finding from the waste endpoint, not only the first 15 |
| Answer | A monthly figure within tolerance of that sum. The tool sends `totalMonthlySavings` for this. |

### G9. Spend for every account

**Ask:** "What did each of my accounts spend last month?"

| Check | Expected |
|---|---|
| Tools called | `get_last_month_spend_all_accounts`, once |
| Answer | Finishes without "I stopped after 6 steps", however many accounts the client has. |

### G10 to G15. Tool routing

Each must call one of the listed tools and finish with an answer.

| Case | Ask | Tool |
|---|---|---|
| G10 | Show the top 5 cost drivers this month on account `A`. | `get_cost_breakdown` |
| G11 | Which XamPulse incidents are open on account `A`? | `list_incidents` |
| G12 | Show error log lines from the last hour on account `A`. | `search_logs` or `get_log_patterns` |
| G13 | What are the most serious security findings on account `A`? | `get_security_findings` |
| G14 | Which of my support tickets are open? | `list_tickets` |
| G15 | Which instances can I rightsize on account `A`? | `get_rightsizing` |
