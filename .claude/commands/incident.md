---
description: Route ScholarChain incident investigation to incident-responder (read-only diagnosis and a rollback recommendation; the human approves; deploy-engineer executes)
argument-hint: <incident-id> <symptom / detection source>
---

# /incident

**Responsible agent:** `incident-responder` (investigation and recommendation only).

**Flow:** `incident-responder` recommends, the **human approves**, and `deploy-engineer` independently verifies the target and executes the approved rollback through `/rollback`.

**Arguments:** `$ARGUMENTS` (incident ID, symptom or detection source, approximate start time).

## Gates

1. Investigation is read-only: logs, traces, metrics, describe/list/get calls.
2. Any action that changes cloud state is a recommendation, not an execution. incident-responder never executes rollback.
3. **Human approval is mandatory** for the rollback target and for every high-impact action. Human escalation is also required for data repair or deletion, security changes (IAM, KMS, secrets, exposure), destructive actions, and expensive scale changes. Neither incident-responder nor deploy-engineer may independently authorize destructive data repair.
4. Never manufacture a destructive incident in the shared course account.

## Work order to issue

Use the incident-responder agent to investigate incident `<incident-id>`: `<symptom>`. It must:
- collect trace and run IDs, logs, and metrics read-only;
- build a timeline and identify the likely root cause;
- assess data integrity;
- write `docs/incidents/<incident-id>.md` with: incident ID, start and end time, detection source, user-visible impact, trace and run IDs, timeline, root cause, recommendation, data-integrity assessment, follow-up owner, and preventive test or control;
- if a rollback or recovery is warranted, prepare a recommendation without executing anything. It must give:
  1. severity and incident description;
  2. evidence and likely root cause;
  3. affected resources;
  4. proposed rollback target;
  5. expected impact and risks;
  6. required human approval;
- return the standard report plus the `ROLLBACK RECOMMENDATION` block. Set `BLOCKED-ON OWNER` to the human architect when approval is needed.

**Post-gate:** the human reviews the incident report and approves or rejects the recommendation. If approved, the orchestrator issues `/rollback` to `deploy-engineer` with the approved target.
