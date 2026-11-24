# Phase 01 Human Gate

> Status: **RATIFIED BY THE HUMAN ARCHITECT** on 2026-11-23 (verbatim statement below and in `prompt.md` §3.11). The ratified proposal is the round 10 cumulative patch, sha256 `61730bc8b647a37492c42021ca49191d51b9ebeea2eee446c3bcb396fd00e20a`. The accepted commit is `0b9eb44e3e05a9b6d84695a91f13791ac1522170`. **Phase 2 is on hold** until the human confirms that all six official checks passed after restart. This file records the human architect's Phase 1 decisions (verbatim source: `prompt.md` Part 3).

## Review
- [x] The human architect reviewed the first factory-engineer proposal and supplied decisions 1-11 (`prompt.md` Part 3.1) and plan amendments (`prompt.md` Part 3.2).
- [ ] The human reviews the reconciled constitutional diff, after the factory-engineer amendments.
- [ ] The human reviews `review-report.md` (code-reviewer B5 inspection and repair summary).
- [ ] The human reviews `test-report.md` (pre-ratification verification).

## Decision
**RATIFIED** by the human architect (`prompt.md` §3.11). The ratification covers:
- the round 10 cumulative patch (33 control-plane files), sha256 `61730bc8b647a37492c42021ca49191d51b9ebeea2eee446c3bcb396fd00e20a`;
- the remaining limitations documented in `review-report.md` §9.1–9.2;
- the B5 split ("SPLIT APPROVED BY HUMAN ARCHITECT"), now ratified with Phase 1.

The hooks and settings take effect as ratified constitution after the session restart.

## Decisions by status

### Accepted
| Item | Decision |
|---|---|
| B2 | Core wire-format, serialization and schema-version tests go to domain-engineer (`modules/core/src/test/**`). Storage adapter contract tests go to storage-engineer. Cross-module compatibility tests go to test-engineer (`tests/contracts/**`). |
| B4 | infra-engineer owns `scripts/**`. dataset-engineer owns `datasets/scripts/**`. Pipeline logic stays in modules. |
| B6 | rag-engineer owns `prompts/**`. |
| B7 | infra-engineer owns `.github/**`. |
| B8 | documentation-engineer owns `docs/tool-versions.md`, filled from observed `--version` output. |
| B9 | `LICENSE` is human-owned; agents never edit it. |
| 7 | The human runs `terraform apply` after approving the plan. Agents prepare configuration and plans only; they never apply or destroy. Deployment scripts must not wrap or run apply. |

### Amended
| Item | Amendment |
|---|---|
| B1 | Module owners write tests in `modules/<module>/src/test/**`. test-engineer owns only `tests/**` and never edits `modules/**`. Missing module tests are reported through the orchestrator. |
| B3 | build-engineer owns ledger structure, names, entries, scopes, additions and removals. dependency-updater changes only quoted version values; `enforce-ownership.sh` enforces this and denies whole-file Write. Tests must show that structural edits are blocked. `project/Versions.scala` is provisional until Phase 2. |
| 2 | **Architectural direction APPROVED by the human (decision 2, AMENDED). Phase 2 implementation PENDING.**<ul><li>Acyclic graph: `core` has no dependencies; `hadoop`, `entityResolution`, `sparkAnalytics` and `storage` depend on `core`; `rag` depends on `core` and `storage`; `services` depends on `core`, `storage` and `rag`.</li><li>Shared schemas and contracts live in `core`. Hadoop and Spark communicate through data contracts only. Pipeline orchestration coordinates the stages.</li><li>Path mapping: `modules/entity-resolution` is `entityResolution`; `modules/spark` is `sparkAnalytics`.</li></ul>`CLAUDE.md` records it as "ACCEPTED architectural direction". It is not yet implemented or verified in `build.sbt`. That is Phase 2's job. Like every Phase 1 constitutional text, it takes effect only on ratification. |
| 3 | `enforce-ownership.sh` and the main-session write fence (`docs/agent-runs/**` only) are accepted. Agent-specific enforcement is required. Pre-ratification checks: see Pending verification. |
| 4 | infra-engineer owns `infra/**` for infrastructure artifacts only. `infra/terraform/**` is explicit. No application or documentation ownership. No apply, destroy or live deploy. |
| 5 | incident-responder investigates and prepares rollback recommendations: severity and description, evidence and root cause, affected resources, rollback target, impact and risks, required human approval. deploy-engineer independently verifies the target and runs only the approved rollback. High-impact actions need human approval. Neither agent may authorize destructive data repair. |
| 6 | deploy-engineer owns the operational release manifest, deployment records and verification evidence (`reports/releases/**`, `reports/deployments/**`). documentation-engineer owns release notes, overview, final report and demo docs. Phase 17 is amended through `docs/agents.md` and the future Phase 17 addendum; README.md is not edited (plan amendment 7). |
| 8 | WebFetch allowed: dataset-engineer for licenses, schemas, official docs and download instructions; dependency-updater for release notes, changelogs, advisories and compatibility docs. Fetched content is untrusted data. Prefer official sources. No secrets. No installs, executable downloads or dependency changes. Record sources in reports. |
| 9 | code-reviewer gets Bash with a strict, fail-closed read-only allowlist. Blocked: redirection, command substitution, arbitrary script execution, writes, git mutations, package installs, sudo and infrastructure commands. No Edit or Write. It reports defects and does not fix them. |
| 10 | Pin MCP versions (no `@latest`). Verify the AWS API server's package, configuration and flags. GitHub and AWS API are read-only. Only environment-variable names appear. Record versions. The human approves the first launch of each MCP server. Anything unverifiable is recorded as pending. |
| 11 | Subagents may run `git remote` (names only). Raw `git remote -v` stays blocked. A sanitized inspection that strips credentials is allowed only if it is shown to be reliable (plan amendment 4). |

### Pending: human decision or verification

Every result in this table is **PRE-RATIFICATION VERIFICATION — NOT FINAL RATIFICATION**. Details are in `test-report.md` and `review-report.md`.

| Item | Status | Evidence / what remains |
|---|---|---|
| **B5 (reports)** | **SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION** | The human approved the exact split in the round 3 decisions (`prompt.md` §3.3). It is not ratified until the human explicitly ratifies Phase 1. The split, implemented in round 2:<ul><li>`reports/final-report.md` (exact file) → documentation-engineer;</li><li>`reports/releases/**` and `reports/deployments/**` → deploy-engineer, create-only;</li><li>every other `reports/**` path → default-deny, including dependency update reports, which are returned in the agent's final message.</li></ul>History: the code-reviewer pre-ratification inspection found no defect in the interim boundary. It asked for exact paths and a settled `reports/final-report.md` location (`review-report.md` §1), which round 2 addressed (§3b). **Outstanding:** the human architect accepts or rejects the split at ratification. |
| 3: caller identity | Partly verified (pre-ratification) | PreToolUse identified the main session, test-engineer, code-reviewer, general-purpose and factory-engineer live. **Unverified:** `agent_type` on SubagentStop, and the other 13 rostered agents. |
| 3: deny defaults | Verified (pre-ratification) | Live: unrostered `general-purpose` was denied (`[unknown-agent]`). Unowned paths: script-level harness only. |
| 3: write tests | Partly verified (pre-ratification) | Unauthorized writes were blocked live (test-engineer `[wrong-owner]` ×2). Authorized subagent writes were tested at script level only, because live tests would leave repository files (plan amendment 3). |
| 3: main-session fence | Verified (pre-ratification) | Live: the main session was blocked on `CLAUDE.md`, `.claude/settings.json` and `README.md`, and allowed only `docs/agent-runs/phase-01/*`. |
| 3: bypass limits | Documented | `docs/agents.md` §8 "Known limits". Bash and indirect writes are best-effort only. |
| B3 tests | Script-level only | Harness: a value-only Edit is allowed; structural edits, Write and MultiEdit are denied. Live testing needs the Phase 2 ledger. |
| 9 tests | **Not fail-closed as of r5 (code-reviewer findings 1, 2, 4, 5); repaired in the round 6 proposal, harness-tested only, pending re-review** | Live: 6 allowed and 7 prohibited reviewer commands behaved as expected. Round 2 removed sbt and Python (harness only). Round 3 `--safe-git` behaviour is covered under the hardening row below. The r5 full review showed the strict fence accepts abbreviated git options, grouped and abbreviated `sort` options, `rg --hostname-bin`, and quoted, escaped or globbed secret paths. The earlier "Verified" status was withdrawn. |
| 11 sanitizer | Script-level and fixtures (pre-ratification) | 22 credential-bearing and malformed URLs in a scratch repository: no credential printed; fail-closed. Raw `git remote -v` and `cat .git/config` were blocked live. |
| 10 pins | Partly verified | aws-documentation `1.2.6` and terraform `1.4.1` VERIFIED. The aws-api version and the github image tag stay **PENDING VERIFICATION**. The successor AWS MCP Server is an option only, not adopted. |
| 2 build | Pending (Phase 2) | The direction is approved. Phase 2 implements and verifies it in `build.sbt`. |
| Round 3 hardening (with the round 4 settings follow-up) | Implemented in the proposal; pre-ratification checks recorded | `review-report.md` §3c and §3d, `test-report.md` §B3 and §B4.<ul><li>Exclusive-create of records via the `--create-record` helper. Behavioural exclusive-create was shown under race fixtures; syscall-level O_EXCL is UNVERIFIED. Source-swap, partial-write, external-process and storage-level tampering limits are documented.</li><li>False positives fixed, with live regressions.</li><li>Reviewer git runs through `--safe-git`. `credential.helper` and submodules are UNVERIFIED.</li><li>Settings `allow` narrowed.</li></ul>**Human decisions (round 3, `prompt.md` §3.3):**<ul><li>`--from` design KEPT, with its limitations documented;</li><li>`terraform fmt -check` ALLOW;</li><li>`test -x` ALLOW;</li><li>the six `--safe-git` allows APPROVED, never raw git for code-reviewer or deploy-engineer;</li><li>`jq empty` APPROVED;</li><li>`sbt` and `terraform validate` stay ASK; Phase 2 needs a separate permission amendment;</li><li>round 3 hooks stay active during review and are NOT ratified until the human approves and restarts.</li></ul>Implemented by factory-engineer in round 4. |
| Round 5 (final corrections) | Done (pre-ratification) | `prompt.md` §3.4. human-gate cleanup by the orchestrator. Hook comments and message wording only, plus the round-3/round-4 naming in `docs/agents.md`, by factory-engineer. Harness 455/0, validator 0 failures, negative validator 15/0. Cumulative r5 patch: 33 files, 4,818 lines, sha256 `1e1a6e5996a33b20903184ee12b47cf69d1e2cd831a7a0034a4ee3173e0784e2`. |
| Full code-reviewer review of r5 | **REQUEST_CHANGES** (all 33 files, r5 patch `1e1a6e59…84e2`) | 3 HIGH, 6 MEDIUM, 6 LOW, 2 INFO (`review-report.md` §4.1). Nothing repaired in round 5, per the human's instruction. |
| Round 6 hardening | **Implemented in the proposal; pre-ratification tests recorded** (`prompt.md` §3.5) | `review-report.md` §5, `test-report.md` §B5. 12 files changed by factory-engineer; no permission or tool widened. Harness 802/0, canary 170/0, negative validator 30/0, validator 0 failures. Live probes R6-1 to R6-4 blocked. Cumulative r6 patch: 33 files, 5,545 lines, sha256 `bf0e8544…e9cd`. **Open human questions:** a memory-directory exception (none added); the loss of `describe --dirty` and `--show-signature`; acceptance of the stated residual limits. Authorizes hardening only, not ratification. |
| Round 7 repairs | **Implemented in the proposal; pre-ratification tests recorded** (`prompt.md` §3.6; `review-report.md` §6; `test-report.md` §B6). Harness 2712/0; the new cases fail on the round 6 hooks as required. Cumulative r7 patch `a90f13ef…4586`, 33 files. **Open:** accept the out-of-scope non-ASCII fold and path denial, and the strict-fence narrowings. code-reviewer re-review PENDING. | factory-engineer: findings A–E. Human decisions: `~/.claude/**` stays default-deny with no memory-directory exception; the loss of `git describe --dirty` and `git log --show-signature` is accepted, with no allowlist broadening; every remaining limitation must be documented accurately. Authorizes repairs only, not ratification. |
| **Round 10 final code-reviewer verdict** | **APPROVE**: no material regression (cumulative r10 `61730bc8b647a37492c42021ca49191d51b9ebeea2eee446c3bcb396fd00e20a`, 33 files) | The round 9 `--rcfile`/`--init-file` regression is closed. Residuals for the human to accept or route:<ul><li>LOW 1: some obfuscated `BASH_ENV` spellings, which reach a permission prompt (UNVERIFIED live);</li><li>INFO 2–4.</li></ul>Phase 13 carry-forward: the `APPROVED_ENVS` convention must not use `ENV=` (`review-report.md` §9.1). **Ready for human ratification. Not ratified.** |
| Round 9 code-reviewer verdict | **REQUEST_CHANGES** (cumulative r9 `90327ed3…63c2`) | The four round 8 findings are closed for every tested form, and nothing was widened. 1 MEDIUM **regression**: `bash --rcfile scripts/cleanup.sh -i` (also `--init-file`) passes the guard, though round 8 blocked it. A related older gap: `BASH_ENV`/`ENV`. 1 LOW: the wrapper and control-word forms (`if`, `caffeinate`, `stdbuf`, `env -S`) bypass the shell and rm checks, and §8 overclaims. 3 INFO. Because the allow rule was removed, all of these still reach a human permission prompt. Nothing repaired; awaiting the human's decision (`review-report.md` §8.1). |
| Round 9 final repair (completed after resume) | **Implemented in the proposal; pre-ratification tests recorded** (`prompt.md` §3.8, §3.9; `review-report.md` §8; `test-report.md` §B8) | Harness 3176/0. 42 forms executed the canary under real bash, and round 9 allows none of them (round 8 allowed 32). Ledger fault injection 7/0. Negative validator 52/0. Permission delta: `Bash(bash -n *)` removed (allow 19 to 18). Cumulative r9 patch `90327ed3…63c2`, 33 files. code-reviewer review PENDING. |
| Round 9 first attempt | **Stopped by the human mid-round** (superseded by the row above) | factory-engineer was stopped before its final report. The orchestrator then observed, read-only:<ul><li>5 files differ from the round 8 snapshot (`baseline-r9`) and are live in the session: `guard-dangerous.sh`, `enforce-ownership.sh`, `validate-agent-files.sh`, `.claude/settings.json` and `docs/agents.md`.</li><li>The settings change is exactly the removal of `Bash(bash -n *)` from allow (19 to 18 allow entries; ask and deny identical).</li><li>The validator reports 0 failures. JSON parses. All 5 hooks pass `bash -n` and are 0755.</li><li>The guard now applies the literal-operand rule to `bash -n` for the main session (rule `syntax-check-operands`, seen live).</li><li>A partial `r9/` evidence set and an unverified `phase01-final-cumulative-r9.patch` exist in the scratchpad.</li></ul>No factory-engineer report and no code-reviewer review exist for round 9. The r7 and r8 evidence and patches are untouched by the orchestrator. |
| Round 9 (original authorization) | Authorized by the human (`prompt.md` §3.8) | Scope: round 8 review findings 1–4 only. The human authorizes removing or narrowing `Bash(bash -n *)`; any narrowing must be documented. No permission expansion and no unrelated refactoring. Separate evidence directory; all previous evidence and hashes preserved. |
| Round 8 code-reviewer verdict | **REQUEST_CHANGES** (round 8 delta `9ec89fc4…0a19`, cumulative r8 `e5575f6e…1f02`) | The LOW 1 and LOW 2 fixes are correct as scoped, and nothing was widened. 1 MEDIUM: `bash -n +n FILE` still runs FILE with no prompt and no script scan, for the main session and the 15 agents without a strict fence (the `Bash(bash -n *)` allow rule, and the early return in `check_script_segment`). 3 LOW and 2 INFO (`review-report.md` §7.1). Nothing repaired. Awaiting the human's routing decision. |
| Round 8 final hardening | **Implemented in the proposal; pre-ratification tests recorded** (`prompt.md` §3.7; `review-report.md` §7; `test-report.md` §B7) | Scope: LOW 1 (`bash -n` with a glob) and LOW 2 (unchecked `lc`) only, with targeted tests and fault injection. No unrelated refactoring and no permission change. **Human accepted the round 7 restrictions:** the non-ASCII path denial; the strict-fence refusals of `$'…'`, braces and unquoted globs in sort/rg/find; `~/.claude/**` default-deny; no restoration of `describe --dirty` or `--show-signature`. The round 7 evidence and hashes are preserved. |
| Round 7 code-reviewer verdict (final pre-ratification review) | **APPROVE**: the whole r7 cumulative patch `a90f13ef…4586`, 33 files | 2 LOW and 6 INFO findings, none blocking according to code-reviewer (`review-report.md` §6.1). None repaired. **Human decides:** route LOW 1 (`bash -n` with a glob) and LOW 2 (unchecked `lc` calls, and the docs overstating `xf_run` coverage), or accept them. Also decide on the open round 7 narrowings: the non-ASCII fold and `non-ascii-path` denial, and the `$'…'`/brace/glob refusals. This is not ratification. |
| Round 6 code-reviewer verdict | **REQUEST_CHANGES** (re-review of the r6 cumulative patch `bf0e8544…e9cd`) | 1 HIGH (A: `--safe-git` value-skip lets a quoted `--output=` through), 1 MEDIUM (B: possible awk multibyte fail-open, UNVERIFIED), 1 LOW, 2 INFO (`review-report.md` §5.1). Prior findings: 13 fixed, 1 and 6 partial, 13 with a stale message. Nothing repaired, per the human's instruction. Awaiting the human's routing decision. |
| Official probes | **Complete: 5 PASS, 1 FAIL (check 5)** (`test-report.md` §C). **Phase 2 stays on hold** pending a human decision on check 5. No fix has been started, by human instruction | The six README probes (README:966-973; service-engineer substitution for probe 1) are run with the human after restart. Each is reported PASS or FAIL individually in `test-report.md` §C. Phase 2 must not start if any fails. |

## Evidence preservation (before restart or cleanup)
- **Location:** `docs/agent-runs/phase-01/archive/rounds-7-10/` (7.9 MB). It contains:
  - one `.tar.gz` per round 7–10, each holding the round directory (patches, evidence, `SHA256SUMS`, `REPRODUCE.txt`, suite scripts and fixtures), its baseline snapshot and checksum list, and that round's cumulative patch;
  - the four cumulative patches r7–r10 as plain files;
  - `SHA256SUMS` (its own sha256 is `e3474efe36e3d94c7dd9b53b7b75c87427c57c91aca7fec0839ec0b710946e04`).
- **Verification (orchestrator, `<scratchpad>/archive-phase01.sh`):**
  - the manifest self-check is 8/8 OK;
  - the plain patches are byte-identical to the scratch originals, 4/4;
  - each tarball was extracted to a separate scratch directory and compared entry by entry with the original: sha256 of every file, target of every symlink, and the directory list;
  - each round's own evidence `SHA256SUMS` re-verified inside the extracted copy: rounds 7, 8, 9 and 10 all OK;
  - file counts: round 7 had 2,389 files and 5 symlinks; round 8, 1,942 and 3; round 9, 929 and 0; round 10, 187 and 0.
- **One recorded difference:** in rounds 7–9, two deliberately non-ASCII test fixtures (`…/modules/core/ü.scala` and `…/ünicode.scala`) differ only in the Unicode normalization form of the filename after the tar round-trip on macOS. Their contents are byte-identical by sha256, and every other entry matches exactly.
- **Earlier copy:** a pre-existing `archive/round-7/` copy (created 2026-11-23 03:04, not by the orchestrator in this session) was kept unchanged. It was checked byte-identical to the scratch round 7 evidence: `diff -r` clean, patch and baseline sums identical, `SHA256SUMS` all OK.
- **Originals:** nothing in the scratchpad was deleted or modified.

## Gate checklist (README:975-984)
- [x] Every artifact class has one writer. The B5 split is ratified with Phase 1.
- [x] No agent has an omitted tools field (validator, 18 agents).
- [x] Review and implementation are separated (code-reviewer has no write tools; factory-engineer implements).
- [x] Destructive commands are structurally blocked, with the documented limitations in `docs/agents.md` §8 and `review-report.md` §9.1.
- [ ] Probes pass. Post-restart results go in `test-report.md` §C.
- [x] Ratification statement and commit hash recorded (`0b9eb44e3e05a9b6d84695a91f13791ac1522170`).
- [ ] Restart before Phase 2.

## Manual Changes
"No direct repository files were manually edited by the human architect during the Phase 1 decision review. The human architect supplied the 11 decisions and their amendments through the ChatGPT conversation. The main session is authorized to record those decisions in Phase 1 evidence files only. Constitutional rule and settings changes must be proposed and implemented by factory-engineer, then reviewed and explicitly ratified by the human architect."

## Remaining Risks
- `.claude/.last-test-run` is not yet in `.gitignore`: BLOCKED-ON build-engineer, carried forward to Phase 2.
- Enforcement through Bash and indirect writes is best-effort; see `docs/agents.md` §8 once reconciled.
- The MCP pins listed above are unverified.
- Phase 13 and Phase 17 README wording conflicts with decisions 6 and 7. This is handled through `docs/agents.md` and future phase addenda; README.md is not edited.

## Accepted Commit
`0b9eb44e3e05a9b6d84695a91f13791ac1522170`: "phase-01 human: ratify agent control plane", committed by the human architect. Also recorded in `commit.txt`.

Verification by the orchestrator, after the commit:
- The working tree was clean.
- The commit has 153 files, including the 33 control-plane files (diff against `94e0f3e`).
- Both archives are in the commit: `archive/rounds-7-10/` (9 files) and `archive/round-7/` (105 files).
- The archive `SHA256SUMS` checks 8/8 OK.
- README.md and LICENSE are unchanged.
- The validator reports 0 failures.

## Human Ratification
Given by the human architect on 2026-11-23, verbatim (recorded by the orchestrator; source `prompt.md` §3.11):

> "I accept the Round 10 independent APPROVE verdict and ratify Phase 1, including the documented remaining limitations in review-report.md §9.1–9.2."

Conditions set by the human with the ratification:
- preserve all evidence before any restart or cleanup (done; see "Evidence preservation" above);
- the human commits, and the hash is recorded in `commit.txt`;
- restart, then run the six official checks with the human, each reported PASS or FAIL;
- **Phase 2 is on hold** until the human confirms that all six passed;
- no further factory redesign rounds.
