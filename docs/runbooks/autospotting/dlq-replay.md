# Runbook: AWS event DLQ replay

Scope: the AutoSpotting AWS events queue `xamops-autospotting-events{suffix}.fifo` and its dead-letter queue `xamops-autospotting-events{suffix}-dlq.fifo` (suffix empty in prod, `-uat` in UAT). Stack: `cloudformation/xamops-autospotting-queue.yaml`. Design: `design-aws.md` section 9.8.

Events are hints. Every decision comes from the reconciler's polling, so a message in the DLQ never loses a conversion, fallback or ledger entry. Replaying only restores analytics rows and, once record-only mode ends (Phase 23), an earlier reconcile.

## When this fires

- Alarm `autospotting-events-dlq-depth-{env}`: a message is in the DLQ for 5 minutes.
- A message reaches the DLQ after 5 receives without being acknowledged. Causes, in order of likelihood:
  1. The body is not a forwarder envelope (unparseable). It will fail again on replay.
  2. The sender could not be verified: the account has no stored forwarder role id and `iam:GetRole` on `xamops-as-events-fwd-role{suffix}` failed (read role broken, or the stack predates rw-2026.11.1).
  3. A database or AWS read failure during processing.

## Look first

1. `/autospotting-admin`, tab **DLQ**. It shows the depth and, for up to ten messages, the detail type, the customer account, the send time and the receive count. Message bodies are never shown.
2. In the logs, search for `AutoSpotting event left for retry`, `forwarder role lookup failed` and `sender mismatch` (WARN, with the message id, the event id and the expected and actual sender role ids) around the send time.
3. For cause 2, run the coverage job for the account (it stores `AutoSpottingForwarderRoleId` from the stack outputs) or ask the customer to update the stack.

## Replay

1. Fix the cause first, or the messages return to the DLQ after 5 more receives.
2. On the DLQ tab, enter a reason and click **Replay**. The API is `POST /api/xamops/autospotting-admin/events/dlq/redrive?provider=aws` with `{"reason": "..."}`, the intent header and an `Idempotency-Key`. Super admin or XamOps admin only; impersonated sessions are refused. Every replay writes an `OPERATOR_EVENTS_DLQ` audit record with the reason.
3. One replay at a time per queue. A second request while one runs returns 409 `REDRIVE_IN_PROGRESS`.
4. Mode `REPLAY`: the service receives each message from the DLQ and processes it there, with the `SenderId` the forwarder gave it, then deletes it from the DLQ once it is applied, a duplicate or otherwise acknowledged. A message that can't be processed yet (for example a sender lookup that fails) stays in the DLQ and the result reports it as `kept`. Nothing is moved or re-sent.
5. Do not use the SQS console's **Start DLQ redrive** (`StartMessageMoveTask`) or re-send messages by hand. SQS gives a moved or re-sent message the `SenderId` of whoever moved it, so the listener's sender check fails, logs `AutoSpotting event dropped, sender mismatch` and drops the event (D-23d-06). While a console move task runs, the XamOps replay returns 409 `REDRIVE_IN_PROGRESS`.
Replays are safe. The inbox (`autospotting_event_inbox`, keyed by the EventBridge event id) turns an event that was already applied into a duplicate, so nothing is recorded twice.

## Do not

- Do not purge the DLQ to silence the alarm. Messages expire after 14 days on their own.
- Do not point a non-prod environment at the prod queue to inspect it. The listener, the policy sync and the DLQ endpoints all refuse a production queue outside the prod profile.
- Do not edit the queue policy by hand. The stack ships a minimal bootstrap policy (`EventsQueuePolicy`) that authorises only the backend; `AutoSpottingQueueAuthorizer` then replaces it with the full customer-authorising policy from the connected accounts within an hour. A stack update reverts the events queue to the bootstrap until the next sync (startup or hourly). The DLQ policy (`EventsDlqPolicy`) is never touched by the authorizer. See `prod-readiness.md` D-23e-01 for the backend-role IAM grant these depend on.

## Verify

- DLQ depth returns to 0 and the alarm returns to OK.
- `autospotting.events{outcome=applied|duplicate}` rises by the number of replayed messages.
