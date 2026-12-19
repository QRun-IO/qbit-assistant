# QBit Assistant threat model

Release candidate 0.4.0 · [Release checklist](https://git.kof22.com/QRun-IO/qbit-assistant/issues/130)

## What needs protection

QBit Assistant helps a signed-in user discover data and propose work. The host
chooses the available providers, models, tools, budgets and permissions. Model
output and retrieved content can influence a proposal. Only the authenticated
person can authorize a protected change through the host's confirmation flow.

## Actors and data flow

```mermaid
flowchart LR
    Client[Signed-in client] --> API[Assistant API and turn engine]
    API --> Conversation[(Conversations, actions and usage)]
    API --> Router[Policy, budget and model routing]
    Router <--> Provider[External model provider]
    API --> Tools[Registered tools and approval checks]
    Tools --> QQQ[QQQ UI API and host services]
```

Users control prompts and context identifiers. Other users can influence retrieved
records and files. Providers and external tools are outside the application's
trust boundary. Only trusted host code may register extensions or configure
credentials. Protect provider keys, private prompts, returned values, tool
parameters, proposed actions and spending reservations.

## External interfaces

- The Assistant JSON and event-stream routes accept messages, context, review
  requests and decisions. History, stream reconnection and attachments need
  the same ownership checks as the original request.
- Outbound provider requests can carry live authorized values. Select providers
  for the data classification, restrict network egress and keep credentials in
  approved environment variables. Stored transcript redaction cannot recall
  content that was already sent.
- Tools call the QQQ UI API or trusted in-process extensions. Check the schema
  seen by the caller and execution privileges independently. Review
  [action boundaries](../actions-and-mcp.md) before enabling external tools.

## Threats by trust boundary

| Boundary | STRIDE category | Failure and impact | Control or verification |
| --- | --- | --- | --- |
| Client to API | Spoofing | A second user replays an action ID. High. | Validate ownership and active session on read, stream and decision requests. |
| Proposal to execution | Tampering | A different process revision or record set runs after review. Critical. | Bind review to the specific change. Revalidate the current definition before executing. Require a new review for changed work. |
| Decision to history | Repudiation | A lost reply looks like a failed write. High. | Keep action IDs and decision state. Reconcile unknown results before retrying. Preserve per-record outcomes for [sets](../one-card-for-a-set.md). |
| Stream to storage | Information disclosure | A protected value spans stream chunks. High. | Test fragmented and repeated values with the [redaction checks](fuzzing.md). Restrict access to logs, stored messages and historical data. |
| Turn to provider | Denial of service | Repeated tool calls consume the budget. High. | Apply provider and user budgets, turn limits and the kill switch. Retain unresolved reservations until reconciled. |
| Content to tool | Elevation of privilege | An instruction embedded in a record induces an unauthorized write. Critical. | Keep policy checks outside model output. Filter available tools, enforce effective QQQ access on execution and require explicit confirmation for protected actions. |

## Residual risk and evidence

A plausible description can still persuade a user to approve the wrong change.
Show the exact scope, sample values and impact before confirming a batch. A user
must be able to decline without writing. Exercise revocation, stale revisions,
stream replay and duplicate decisions with synthetic data. Keep real provider
acceptance separate from fixture tests. Document any accepted risk in the
release checklist. This review grants none.

## Review log

| Date | Candidate | Reviewer | Scope |
| --- | --- | --- | --- |
| 2026-12-19 | [cb3b4b0f](https://git.kof22.com/QRun-IO/qbit-assistant/commit/cb3b4b0f0dabf230c45dedef991107e1726d4bb5) | OpenAI Codex, automated review | Tool discovery, delayed review, approval scope and transcript handling. Maintainer assessment tracked in #130. |
