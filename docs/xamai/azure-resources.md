# XamAI Azure resources (hackathon sandbox)

Subscription `c179591b-c152-4d25-a23c-1d186fe9edc5` ("Sandbox AI DS - 1003608"), tenant
`baf5b083-4c53-493a-8af7-a6ae9812014c`. Everything is in resource group `rg-xamai-hackathon`.
No keys exist or are stored. Access is Entra ID only.

| Resource | Name | Region | SKU | Purpose |
|---|---|---|---|---|
| Foundry resource (AIServices) | `xamai-foundry-2500448` | eastus2 | S0, system-assigned identity | Model hosting, Prompt Shields, agents |
| Foundry project | `xamai-project` | eastus2 | | Agents, traces, evaluations |
| Model deployment | `xamai-chat` (`gpt-4.1-mini` 2025-04-14) | eastus2 | **Standard**, 50K TPM (not PTU) | Reasoning and tool calling |
| AI Search | `xamai-search-2500448` | eastus (eastus2 had no capacity) | Free | Grounding over playbooks and runbooks |
| Log Analytics | `xamai-logs` | eastus2 | PerGB2018, 0.5 GB/day cap, 30 days | XamPulse logs, AI SRE |
| Application Insights | `xamai-appinsights` | eastus2 | workspace-based | Traces, token and latency |
| Budget | `xamai-budget` | | $100/month on the group, alerts 50/80/100% | Alerts only; does not stop spend |

Content Safety and Prompt Shields run on the Foundry resource; no separate resource.

## Endpoints

- Model: `https://xamai-foundry-2500448.cognitiveservices.azure.com/` , deployment `xamai-chat`
- Search: `https://xamai-search-2500448.search.windows.net`

## Run the backend against it

```bash
export XAMAI_PROVIDER=azure
export AZURE_OPENAI_ENDPOINT=https://xamai-foundry-2500448.cognitiveservices.azure.com/
export AZURE_OPENAI_DEPLOYMENT=xamai-chat
# no key: sign in with `az login --tenant baf5b083-4c53-493a-8af7-a6ae9812014c --use-device-code`
```

The signed-in user holds "Cognitive Services OpenAI User" and "Cognitive Services User" on the
Foundry resource. An AWS-hosted XamOps needs a service principal with the same two roles and
`AZURE_CLIENT_ID`, `AZURE_TENANT_ID`, `AZURE_CLIENT_SECRET` in AWS Secrets Manager (not created yet).

## Verified

- Model call, keyless: HTTP 200 on `xamai-chat`.
- Prompt Shields, keyless: flags a direct attack in the user prompt, and four injection attempts
  hidden in resource text (name, tag, tool-output JSON, polite long form). A benign resource
  description passes.

## Tear down

`az group delete -n rg-xamai-hackathon --yes` removes everything above.
