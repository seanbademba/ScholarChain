# Phase Evidence Format

`docs/agent-runs/` is the audit trail of the ScholarChain agentic workflow. Reports, repository artifacts, and committed contracts are the only memory that carries across sessions. This directory is how a grader replays and verifies each phase.

**Ownership.** factory-engineer owns this README (human-ratified Phase 1 amendment). Everything else under `docs/agent-runs/**` is human/orchestrator evidence. The orchestrator (main session) assembles agent final reports here, and the human writes gate decisions. No subagent writes or rewrites evidence, and `enforce-ownership.sh` blocks subagent writes here. No agent may rewrite a human decision.

## Hidden reasoning is not stored

Model hidden reasoning, chain-of-thought, scratch notes, and conversation transcripts are **not** stored here. A phase record stores only the work order, the agent's final report, deterministic command output, review and test findings, the human decision, and the commit hash.

## Directory layout

```text
docs/agent-runs/
  README.md                 this format definition (factory-engineer)
  phase-NN/                 one directory per phase, NN = two digits (00, 01, ...)
    prompt.md               exact work order, verbatim; any human addendum recorded as a separate, labelled part
    agent-report.md         the owning agent's final report, verbatim
    review-report.md        code-reviewer verdict and findings, verbatim (or a "not required" note with reason)
    test-report.md          test-engineer report or exact test-command output (or "not applicable" with reason)
    repair-NN.md            one file per repair loop: finding, owner routed to, fix report, re-validation
    human-gate.md           human decision: APPROVED / REJECTED / CHANGES REQUESTED, ratification statement, date, reviewer
    commit.txt              the accepted commit hash (written after the human commits)
```

## Record contents

- **prompt.md**: the work order exactly as issued. Copy README phase prompts byte-for-byte and cite their source lines. Human addenda are separate sections marked as human-authored.
- **agent-report.md**: the final report with both the agent's own contract (if it has one, such as factory-engineer's 9-section report) and the standard fields `STATUS`, `OWNER`, `WORK ORDER`, `FILES CREATED`, `FILES MODIFIED`, `COMMANDS RUN`, `TEST RESULTS`, `VALIDATION RESULTS`, `ASSUMPTIONS`, `RISKS`, `MANUAL ACTION REQUIRED`, `BLOCKED-ON OWNER`, `BLOCKED-ON EVIDENCE`, `NEXT GATE`.
- **Command output**: deterministic output only (validators, tests, `git diff --stat`, plan summaries), never secrets. Cut long output to the relevant part and give the exact command to regenerate it.
- **review-report.md**: `VERDICT` plus findings as `<severity> <file:line> <finding> -> <owning agent>`.
- **human-gate.md**: what was reviewed (for example the complete diff and probe results), the decision, conditions, manual interventions (reported honestly), and the restart requirement for constitutional changes.
- **commit.txt**: one line with the full commit hash, optionally followed by the tag.

## Rules

1. One phase means one fresh orchestrator session and normally one commit, made by the human after the gate.
2. Evidence is append-only. Corrections go in a new `repair-NN.md` or a dated note. Earlier records are never rewritten.
   - **Phase 1 exception.** `repair-NN.md` was not used in Phase 1, by human decision (`docs/agent-runs/phase-01/prompt.md` Part 3.2, amendment 6: "repair-01.md: Not approved. Do not create it."). The Phase 1 repair summary is in that phase's `review-report.md` (`docs/agent-runs/phase-01/review-report.md`). Any other phase uses `repair-NN.md` unless the human decides otherwise.
3. Never record a command as successful unless its successful output was observed.
4. Constitutional changes are effective only after human ratification **and** a session restart. The gate record states both.
