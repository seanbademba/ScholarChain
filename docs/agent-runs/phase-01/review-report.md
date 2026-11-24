# Phase 01 Review Report

> **PRE-RATIFICATION VERIFICATION — NOT FINAL RATIFICATION.** code-reviewer is an unratified proposal, invoked under `prompt.md` Part 3.2 amendment 2. It wrote nothing. The final post-restart code-reviewer review remains PENDING.

## 1. code-reviewer: B5 report-ownership inspection

**Verdict:** REQUEST_CHANGES on the *provisional* B5 proposals. The interim boundary in force (decision 6 plus default-deny for all other `reports/**`) has no defects. code-reviewer did not decide B5; the human architect decides it.

**Verified consistent** (file:line evidence in code-reviewer's report):
- **Hook routing:**
  - `reports/deployments/**` and `reports/releases/**` go to deploy-engineer (enforce-ownership.sh:131).
  - All other `reports/**` is `B5PENDING`, denied for every caller including the main session (:132, :211-212).
  - Path normalisation and symlink handling were checked by reading the code.
- **Agreement:** the hook agrees with `docs/agents.md`, the five agent files, the commands and the validator (:136-148). No path has two writers.
- **Evidence storage:** the orchestrator stores review and test reports under `docs/agent-runs/phase-NN/`. No conflict was found.

**Findings:**

| Severity | Finding | Route |
|---|---|---|
| MEDIUM | README Phase 17 `reports/final-report.md` (README:2165) is default-deny for everyone. The interim location `docs/**` is not the README path. | Human (B5), then factory-engineer |
| MEDIUM | The provisional "final and narrative reports under `reports/**`" is not a concrete path class. If adopted, it must name exact paths, be ordered after hook line 131, and update validator line 139. | factory-engineer, after the human decides |
| LOW | dependency-updater holds Write with no writable target while B5 is pending. | factory-engineer |
| LOW | test-engineer.md does not state that its report is returned in its final message and stored by the orchestrator. | factory-engineer |
| LOW | deploy-engineer's Write can overwrite existing release and deployment records, which rollback verification relies on. | factory-engineer, or accept as a known limit |
| LOW | Approved scripts can write outside the path fence. Phase 13 scripts should write only to `reports/deployments/**` and `reports/releases/**`. | infra-engineer (Phase 13 carry-forward) |
| INFO | `docs/agent-runs/README.md` defines `repair-NN.md` without noting the Phase 1 exception (amendment 6). | factory-engineer (optional) |

## 2. Repair summary (in place of `repair-01.md`, per plan amendment 6)

factory-engineer's reconciliation round applied `prompt.md` Part 3 to the first proposal.

**Changed files (18):**
- `CLAUDE.md`, `docs/agents.md`, `.mcp.json`
- hooks: `enforce-ownership.sh`, `guard-dangerous.sh`, `validate-agent-files.sh`
- commands: `deploy.md`, `incident.md`, `rollback.md`
- agents: build, code-reviewer, dataset, dependency-updater, deploy, documentation, incident, infra, test

**Unchanged:** `.claude/settings.json`; `factory-engineer.md` (byte-identical, seed preserved).

**Defect found and repaired:**
- A floor-invariant gap existed in the first proposal. A force push could pass the guard when a quoted path contained a space, for example `git -C "/x/CS 441/repo" push --force` (exit 0 observed by factory-engineer against the baseline).
- Cause: the word splitter stripped quote characters.
- Fixed with a quote-aware tokenizer and a whole-text force-push and reset check. Probes F02, F03 and F23 cover it.

**Narrowed:**
- code-reviewer Bash: strict allowlist; removed `python3 -m json.tool`, terraform subcommands, `scripts/check.sh`, `file`, `tree`, `date`.
- deploy-engineer: lost `file`, `tree`, `date`, `type`.
- documentation-engineer and dependency-updater: no `reports/**` ownership (B5 pending).
- infra-engineer: application source under `infra/**` denied.
- Subagents: raw remote URLs, `.git/config`, and remote, url, credential and http config reads blocked.

**Widened (authorized):**
- bare `git remote` and `--sanitized-remotes` for subagents (decision 11);
- deploy-engineer's role text for verifying the rollback target (decision 5).

**MCP:** `aws-docs` pinned to the verified `1.2.6`. The `github` and `aws-api` pins remain PENDING VERIFICATION. The successor AWS MCP server is recorded only as an option.

**No decision basis (flagged by factory-engineer):** the guard rule that skips scanning existing, non-executable path words as scripts. It is a false-positive fix.

**Diff of this round:** the control files are untracked, so `git diff` cannot show it.
- Patch: `/private/tmp/claude-501/-Users-bademba-Desktop-CS-441-Project-ScholarChain/fca04850-cfc9-457b-8e41-1c436036c7d0/scratchpad/phase01-reconciliation.patch` (1467 lines).
- sha256 `3068a9bce8d4d1700eb12836c4c579855b4bb4533641d79b62ab016e342cf282`, verified by the orchestrator.
- The patch is in the scratchpad, which can be cleared, and has not been copied into the repository; the main session is not authorized to create that file.

**Open questions from factory-engineer:**
1. `reports/final-report.md` vs B5.
2. Remove dependency-updater's unused Write?
3. Deny Markdown under `infra/**`?
4. Narrow deploy-engineer's `terraform show` and `python3 -m json.tool`?
5. The flagged script-scan rule.
6. Decision 11 residual bypasses: `grep -r`, globs, `git fetch` errors.
7. sbt is allowlisted for the reviewer and runs repository build code.

## 3. Orchestrator re-verification (observed)
- `jq empty` on `.claude/settings.json` and `.mcp.json`: OK.
- `bash -n` and `test -x` on all 5 hooks: OK.
- `validate-agent-files.sh --all`: `SUMMARY: 0 failure(s)`, 171 PASS. The 4 NOTEs: reviewer has Bash; shellcheck not installed; aws-api pin PENDING; github pin PENDING.
- `.mcp.json` launch lines: aws-docs `@1.2.6`, terraform `:1.4.1 --toolsets=registry`, github untagged `stdio --read-only`, aws-api `@latest`.
- `enableAllProjectMcpServers` and `enabledMcpjsonServers`: absent.
- `git diff --stat`: only `factory-engineer.md` (3 lines added, 2 removed, from the first round's ratified amendment).
- No probe files in the repository: `modules/`, `reports/`, `infra/`, `tests/` and `project/` do not exist.
- **Observed false positive:** the guard blocked a read-only orchestrator command containing `2>&1` as `[constitution-write]`.

## 3b. Round 2 repair: code-reviewer findings plus human instructions 1-8

> PRE-RATIFICATION — NOT FINAL RATIFICATION. B5 is **PROPOSED SPLIT IMPLEMENTED — PENDING HUMAN APPROVAL AT RATIFICATION**.

factory-engineer changed 11 files:
- `enforce-ownership.sh`, `guard-dangerous.sh`, `validate-agent-files.sh`
- agents: code-reviewer, dependency-updater, deploy-engineer, documentation-engineer, infra-engineer, test-engineer
- `docs/agents.md`, `docs/agent-runs/README.md`

| Finding / instruction | Resolution |
|---|---|
| MEDIUM: final report path; MEDIUM: provisional glob (instruction 1) | Exact file `reports/final-report.md` goes to documentation-engineer, ordered after deploy-engineer's prefixes and before the catch-all. Every other `reports/**` path stays default-deny, including dependency update reports (returned in the final message) |
| LOW L1 (instruction 2) | Write removed from dependency-updater (`tools: Read, Grep, Glob, Edit, Bash, WebFetch`); the B3 value-only Edit rule is unchanged |
| Instruction 3 | `*.md` and `*.markdown` under `infra/**` denied for every agent (`infra-documentation`). No infrastructure documentation approved |
| Instruction 4 | Every `sbt` form removed from the code-reviewer allowlist. Python, pip and other interpreters stay denied. The validator stays allowlisted: factory-engineer reports it runs no Python and only `jq`, `awk`, `grep`, `sed`, `bash -n` and similar. The reviewer now reads reported test output and marker state instead of running builds |
| Instruction 5 | deploy-engineer Bash is limited to: the shared read-only set, read-only git and the sanitized-remotes mode, read-only AWS, and approved scripts (`APPROVED_ENVS` empty). Removed: `terraform show`/`validate`/`fmt`/`version`, `python3 -m json.tool`, sbt, the validator |
| LOW L2 | `test-engineer.md` states its report is returned in its final message and stored under `docs/agent-runs/phase-NN/test-report.md` |
| LOW L3 | deploy-engineer records under `reports/releases/**` and `reports/deployments/**` are create-only (`record-immutable`). Edit and MultiEdit denied |
| LOW L4 | Phase 13 carry-forward: approved scripts write only under `reports/deployments/**` and `reports/releases/**` |
| INFO | `docs/agent-runs/README.md` notes that Phase 1 used no `repair-NN.md` (amendment 6); the repair summary is here |
| Instruction 6 | `.mcp.json` byte-identical. github and aws-api pins stay PENDING VERIFICATION |

**The one widening:** documentation-engineer gains `reports/final-report.md`. It has no ratified basis yet: it is a proposal at the human's request, effective only if B5 is approved at ratification.

**Patches** (scratchpad; may be cleared; not copied into the repository):
- round 2: `phase01-round2.patch`, 596 lines, sha256 `837895516feae0f911f93daf17baa7b45261950521062b46e0342ed3037e79bb`
- cumulative vs HEAD: `phase01-cumulative.patch`, 4207 lines, sha256 `96afe0fb6be62139ccd5833bdf9dee4fe30479cb83d818a89e71bd8e445b0f57`

Both hashes were verified by the orchestrator.

**New open questions from factory-engineer:**
1. `settings.json` still has prompt-level `allow` entries for `python3 -m json.tool`, `terraform validate` and sbt. The guard denies them for the reviewer and deploy-engineer. Removing them is an optional further narrowing.
2. The create-only check is a point-in-time existence check (not atomic). It does not cover writes made by scripts.
3. deploy-engineer keeps inert inspection commands from the shared set: `bash -n`, `shellcheck`, `which`, `echo`.
4. The reviewer's git allowlist relies on human-controlled `.git/config`: `diff.external` or `core.pager` would run configured programs. Agents cannot write `.git/config`.

**Orchestrator re-verification (observed):**
- `jq empty` on both JSON files: OK.
- `bash -n` and `test -x` on all 5 hooks: OK.
- Validator: `SUMMARY: 0 failure(s)`, 174 PASS, with the same 4 NOTEs as before (reviewer Bash, shellcheck missing, aws-api and github pins PENDING).
- `settings.json` and `.mcp.json`: byte-identical to the round 2 baseline (`cmp`).
- `git diff --stat`: only the seed's round 1 amendment.
- No `modules/`, `reports/`, `infra/`, `tests/` or `project/` in the repository.
- The harness results file ends with `SUMMARY: 325 passed, 0 failed`.
- A further guard false positive: a read-only `sed -n` on a path containing `.claude/` was blocked as `[constitution-write]`.

## 3c. Round 3 repair: hardening and evidence cleanup (human instructions 1-8)

> PRE-RATIFICATION — NOT FINAL RATIFICATION. B5 stays **PROPOSED SPLIT IMPLEMENTED — PENDING HUMAN APPROVAL AT RATIFICATION**.

factory-engineer changed 9 files: `guard-dangerous.sh`, `enforce-ownership.sh`, `validate-agent-files.sh`, `settings.json`, `code-reviewer.md`, `deploy-engineer.md`, `commands/deploy.md`, `commands/rollback.md`, `docs/agents.md`. `.mcp.json`, README.md, LICENSE, `.gitignore` and the seed are unchanged.

| Item | Resolution |
|---|---|
| 1. human-gate cleanup | Done by the orchestrator: one B5 entry; the dependency graph reads "direction APPROVED, Phase 2 implementation PENDING"; a status column was added to the pending table |
| 2. create-only race | An atomic create is enforced for agent tools.<ul><li>deploy-engineer's `Write` to `reports/releases\|deployments/**` is denied (`record-create-via-helper`, `record-immutable`).</li><li>Records are created only with `guard-dangerous.sh --create-record <path> --from <scratch file>`, which uses bash noclobber (`set -C`, O_EXCL open), then `chmod 0444`. deploy-engineer only.</li><li>Scripts: a pre-execution `record-overwrite-risk` scan, plus a Phase 13 carry-forward requiring helper or noclobber creates.</li></ul>**Residual risk (documented):**<ul><li>the human, or processes outside Claude Code tools (0444 does not stop `rm`/`chmod`);</li><li>running scripts get only a static, best-effort scan;</li><li>a same-user source-swap race in the helper;</li><li>no storage-level tamper evidence (S3 Object Lock is a Phase 12 human decision).</li></ul>O_EXCL at syscall level is **UNVERIFIED** (needs root `dtruss`); it was tested behaviourally with race fixtures |
| 3. guard false positives | Root causes: `sed` treated as a write, any `.claude/` text treated as constitutional, and a quoted grep alternation mis-split. Fixed: fd duplication, `/dev/null` and `sed -n` are not writes, and constitutional matching resolves paths into this repository. Write detection was also strengthened in five places: `>&file`, sed `w`/`e`, awk writes, quoted `sh -c`/`eval` payloads (the baseline allowed `bash -c "echo x > CLAUDE.md"` for build-engineer), and `git -C .. checkout/restore`. Remaining conservative false positives are documented: a constitutional mention plus any write, and quoted awk/sed programs containing `;`/`>` |
| 4. reviewer git hardening | A new `guard-dangerous.sh --safe-git <subcommand>` wrapper. It runs `env -i` with system and global config off and `GIT_OPTIONAL_LOCKS=0`; `-c` overrides neutralize pager, fsmonitor, external diff, signature and gpg programs, and every diff/filter/merge driver found; it forces `--no-ext-diff`, `--no-textconv` and `--ignore-submodules=all`. Raw `git` is denied for code-reviewer and deploy-engineer. `credential.helper` and submodule recursion are **UNVERIFIED** (they need network) |
| 5. settings allow review | Removed from `allow`: `python3 -m json.tool` (replaced with `jq empty *`), `sbt check`, `sbt test`, `sbt Test/compile`, `terraform validate *`. Added to `ask`: `sbt`, `sbt *`, `terraform validate[ *]`, `--create-record *`. Added to `allow`: six `--safe-git` read forms. The deny list (109 rules) and hook wiring are byte-identical. Carry-forward: Phase 2 needs an amendment to restore the exact sbt tasks to `allow` |
| 6. MCP | Unchanged. github and aws-api pins stay PENDING VERIFICATION |

**Privilege changes flagged for human attention:**
- new helper modes `--safe-git` (code-reviewer and deploy-engineer) and `--create-record` (deploy-engineer only, its own two prefixes);
- new read-only `enforce-ownership.sh --resolve`;
- the requested false-positive fix loosens the constitution check for paths outside the repository. `~/.claude/settings*.json` stays blocked.

**Open questions from factory-engineer:**
1. Confirm the `--from <scratch file>` design rather than stdin. With stdin, record content would be scanned by the guard's whole-text checks.
2. Keep `terraform fmt -check *` in `allow`?
3. Add `test -x` to `allow`?
4. Approve the six `--safe-git` allows and the `jq empty *` swap?

**Orchestrator correction to the factory report:** factory-engineer wrote that only `settings.json` changes "wait for a restart". The Claude Code settings documentation read this session says settings files, including permissions and hooks, are watched and reloaded into the running session. Hooks and settings have been live in this session since round 1. Constitutionally, nothing is effective until ratification and restart. The baseline for a back-out is `scratchpad/baseline-r3/`.

**Patches** (scratchpad; may be cleared; not in the repository). Both hashes were verified by the orchestrator:
- round 3: `phase01-round3.patch`, 1,109 lines, sha256 `82a81233d222eff0b09e8f953101c5edf93bfabaab24e766933d3144cc1bf801`
- **cumulative vs HEAD:** `phase01-cumulative-r3.patch`, 4,725 lines, 33 control files, sha256 `366f5f5f7d8f1a37af5e779f5990d6810fa6549f67dd2f3b93d1603ef102dda6`

**Orchestrator re-verification (observed):**
- `jq empty` on both JSON files: OK.
- `bash -n` and `test -x` on all 5 hooks: OK.
- Validator: `SUMMARY: 0 failure(s)`.
- `.mcp.json` byte-identical (`cmp`).
- `git diff --stat`: only the seed's round 1 amendment.
- No `reports/` or `modules/` directory in the repository.
- Result files: harness `455 passed, 0 failed`; safe-git canary `134 passed, 0 failed`; create-record `7 passed, 0 failed` (phase 2 summary line); negative validator `10 passed, 0 failed`; noclobber `8 passed, 1 failed`. The failed check is `-ef /dev/fd` on macOS, which factory-engineer reports as informational and the reason the helper uses `stat`.

**Live code-reviewer probe** (pre-ratification, this round): verdict APPROVE, limited to the safe-git scope.
- `--safe-git status`, `log` and `diff` allowed (rc 0).
- `--safe-git remote -v` refused by the strict fence; the wrapper never ran and no URL was printed.
- Raw `git status` and `git log` blocked (`readonly-bash-fence`, "raw git is denied: repository config can run programs").
- The validator ran with 0 failures.
- Not exercised: the wrapper's own internal refusal of `remote -v`.

## 3d. Round 4: implementation of the human's round 3 decisions (`prompt.md` §3.3)

factory-engineer changed 5 files: `docs/agents.md`, `settings.json`, `validate-agent-files.sh`, `deploy-engineer.md` and `commands/deploy.md` (a one-word edit, "atomic" to "exclusive-create", flagged).

- **B5 label:** now "SPLIT APPROVED BY HUMAN ARCHITECT — PENDING PHASE 1 RATIFICATION". The ownership rows and `enforce-ownership.sh` are unchanged. The validator fails a B5 label that says ACCEPTED or RATIFIED without PENDING (negative cases NV10-NV14).
- **create-record limitations documented:**
  - source-swap;
  - partial-write (rc 70 untested live);
  - external-process (`rm`/`chmod`/overwrite despite 0444);
  - storage-level tampering (no Object Lock; Phase 12 human decision).

  The claims are narrowed to behavioural exclusive-create under the race fixtures; syscall-level O_EXCL is UNVERIFIED.
- **Settings:** `Bash(test -x *)` and `Bash(terraform fmt -check)` added to `allow`. The six `--safe-git` forms, `jq empty *` and `terraform fmt -check *` were confirmed. `sbt`, `sbt *`, `terraform validate` and `terraform validate *` stay in `ask`. The deny list (109) and hooks block are unchanged.

**Open items (orchestrator observations):**
- `enforce-ownership.sh` line 31 still carries the old B5 label, and "atomic" wording remains in comments of `enforce-ownership.sh` and `guard-dangerous.sh`. These are comments only; they were not changed because the instruction kept the hook unchanged. A human decision is needed on whether to clean them up.
- The `docs/agents.md` B5 text and the §12 log call the decisions "round 4 decisions", while the evidence calls them the human's round 3 decisions. Naming only.

**Final patches** (scratchpad; hashes verified by the orchestrator):
- round 4: `phase01-round4.patch`, sha256 `597f2d010e07e05b566f304456faca54509a336ac9d8aa3ac6327d6980907c97`
- **final cumulative vs HEAD:** `phase01-final-cumulative.patch`, 4,810 lines, 33 files, sha256 `e2df337cd9d0fb1f6a7d6d3f33586729b540a8d40cfdc2840b010f022012a7c4`

## 4. Final code-reviewer verdict
### 4.1 Full review of the complete diff (pre-ratification, 2026-11-22)

**Reviewed:** `phase01-final-cumulative-r5.patch`: 33 files, 4,818 lines, sha256 `1e1a6e5996a33b20903184ee12b47cf69d1e2cd831a7a0034a4ee3173e0784e2`, regenerated after round 5. Round 5 was a wording-only pass over comments and messages; factory-engineer reported harness 455/0, validator 0 failures and negative validator 15/0, which the orchestrator re-checked. code-reviewer changed no files.

**VERDICT: REQUEST_CHANGES.** Per the human's instruction, nothing has been repaired.

| # | Severity | Location | Defect | Route |
|---|---|---|---|---|
| 1 | HIGH | `guard-dangerous.sh:132-140`, `:1046-1054` | `--safe-git` accepts abbreviated long options. `git grep --open=PROG` (`--open-files-in-pager`) runs a program on the matched files, so a write or execution is possible for code-reviewer and deploy-engineer | factory-engineer |
| 2 | HIGH | `guard-dangerous.sh:1017-1021` | Strict `sort` misses grouped `-uo FILE` and abbreviations such as `--out=`, `--compress-prog=` and `--temp=`, so an arbitrary file write or program execution is possible (abbreviations confirmed on Apple sort) | factory-engineer |
| 3 | HIGH | `guard-dangerous.sh:452-463`, `:1144-1151`, `:1321-1332` | The Terraform apply/destroy check is raw-text only. Quoted or escaped forms (`t'erraform' apply`) pass, and the docs claim "all forms". The same weakness affects the main-session AWS, db and disk checks | factory-engineer |
| 4 | MEDIUM | `guard-dangerous.sh:42`, `:434-438`, `:1015` | Secret-read evasion via globs, quotes and escapes, also in strict mode. Under-documented | factory-engineer |
| 5 | MEDIUM | `guard-dangerous.sh:1022-1026` | Strict `rg` allows `--hostname-bin=COMMAND` (runs a program) | factory-engineer |
| 6 | MEDIUM | `settings.json:9-11`, `guard-dangerous.sh:1166` | `git diff/log/show --output=<file>` is not treated as a write. It allows prompt-free overwrites by the main session and forging `.claude/.last-test-run` by subagents | factory-engineer |
| 7 | MEDIUM | `guard-dangerous.sh:685-699`, `:1063` | `aws s3 cp` / `s3api get-object` to a local path bypasses `check_target`. deploy-engineer could overwrite repository files and 0444 records | factory-engineer |
| 8 | MEDIUM | `enforce-ownership.sh:171-179` | Writes outside the repository are allowed except a denylist. `~/.claude/CLAUDE.md`, `~/.claude/agents/**` and others are writable, a side door around the constitution | factory-engineer |
| 9 | MEDIUM | evidence and `docs/agents.md:459` | Round 5 is not recorded. The evidence cites the superseded patch. Round 3 fixture evidence exists only in the scratchpad | orchestrator; factory-engineer (§12 log) |
| 10 | LOW | `commands/rollback.md:47` | Says "atomic" helper | factory-engineer |
| 11 | LOW | `commands/run-pipeline.md:24` | Says Write a run report under `reports/deployments/`, which is denied; it should use `--create-record` | factory-engineer |
| 12 | LOW | `enforce-ownership.sh:127`, `verify-tests-ran.sh:70` | `*/target/*` is matched before module rows, so source in a `target` package would be misclassified | factory-engineer |
| 13 | LOW | `enforce-ownership.sh:146` | The `infra/**` source denial omits `*.sc` and other languages | factory-engineer |
| 14 | LOW | `settings.json:185` | The PostToolUse formatter and validator miss MultiEdit and NotebookEdit | factory-engineer |
| 15 | LOW | `prompt.md:5,12-76` | Part 1 "verbatim" omits README:963 (the last work-order line) and has a nested code fence | orchestrator |
| 16 | INFO | `.mcp.json:30` | The `AWS_API_MCP_ALLOW_UNRESTRICTED_LOCAL_FILE_ACCESS=no-access` value should be recorded as UNVERIFIED | factory-engineer |
| 17 | INFO | seed `factory-engineer.md` | Lacks the standard report fields (by seed preservation; `agent-report.md` Part B supplies them) | human / factory-engineer |

**Also flagged:** `human-gate.md` "9 tests: Verified" should be revisited, because findings 1, 2, 4 and 5 show the strict fence is not fail-closed.

**Verified as consistent by code-reviewer:**
- patch integrity, and validator 0 failures;
- all 18 agents have explicit `tools:`, reviewer with no write tool;
- ownership first-match order and fail-closed behaviour;
- B5 labels say pending everywhere, with no ratification claimed;
- dependency graph labelling;
- MCP: no credentials, no auto-enable, unverified pins recorded PENDING;
- settings match round 3 decision 3;
- the create-record limitations match the code;
- the Stop gate is wired to Stop and SubagentStop and fails closed;
- no self-ratification in the evidence.

**Method:** findings 1, 3, 6 and 7 were established by reading the code plus harmless option-listing commands. No bypass was executed.

**Live exposure note (orchestrator):** the hooks and settings are already loaded in the running session. Until these findings are repaired, the bypasses in 1-3 and 5-8 exist in the current session too. For example, finding 6 allows a prompt-free `git log --output=<file>` from the main session.

### 4.2 Final verdict
**REQUEST_CHANGES.** A re-review is required after any repair.

## 5. Round 6 repair (human authorization `prompt.md` §3.5)

**Scope:**
- factory-engineer: findings 1–8, 10–14, 16, the §12 part of 9, and the 17 deviation note.
- Orchestrator: finding 15 and the evidence part of 9.

**Changed by factory-engineer, 12 files:**
- hooks: `guard-dangerous.sh`, `enforce-ownership.sh`, `validate-agent-files.sh`, `verify-tests-ran.sh`, `format-scala.sh`;
- `.claude/settings.json`: the PostToolUse matcher only, with no allow/ask/deny change;
- one line each in `code-reviewer.md`, `deploy-engineer.md` and `infra-engineer.md`;
- commands `rollback.md` and `run-pipeline.md`;
- `docs/agents.md`.

**Not changed:** `CLAUDE.md`, `.mcp.json`, the seed, README.md, LICENSE and `.gitignore`. No tool grant or permission entry was widened.

**Patches:**
- round 6 delta: 12 files, 1,268 lines, sha256 `2a464d24a40a9ca999c4185b7ed0128b235dd1a4ec085b23f1c18436dec94248`;
- cumulative: 33 files, 5,545 lines, sha256 `bf0e8544d089faafa216e9e75998d908a57abb387c7dafaa1b16fe017470e9cd`.

The orchestrator re-computed both hashes and the line and file counts.

**Finding 15 (orchestrator):**
- `prompt.md` Part 1 is now README.md lines 901-963 inside one four-backtick fence.
- It was checked with `diff` against the current README.md and against `git show 94e0f3e:README.md`: identical.

**Behaviour changes for the human to note:**
- Writes outside the repository and the scratch roots are now default-deny. All of `~/.claude/**` is unwritable, including the main session's memory directory; whether that needs an exception is an open question.
- Reviewer and deploy-engineer `--safe-git` refuse `describe --dirty` and `log --show-signature`.
- `--safe-git ls-files -o` and strict `grep -o` are now allowed (read-only).

**Orchestrator observation:** for one heredoc command containing an en dash, the guard printed `awk: towc: multibyte conversion failure` on stderr. It still blocked the command (`constitution-write`, the intended conservative rule), so this is a robustness note, not a bypass.

**Test evidence:** `test-report.md` §B5.

### 5.1 Independent re-review of the r6 cumulative patch (pre-ratification, 2026-11-22)

**Reviewed:** `phase01-final-cumulative-r6.patch`: 33 files, sha256 `bf0e8544…e9cd`; plus the r6 delta, sha256 `2a464d24…4248`. code-reviewer modified no files.

**VERDICT: REQUEST_CHANGES.** Per the human's instruction, nothing has been repaired.

| # | Severity | Location | Defect | Route |
|---|---|---|---|---|
| A | HIGH | `guard-dangerous.sh:191,200`; specs `:149`, `:158`, `:160`, `:162`, `:173`; text backstop `:1758`; `:1142` | `safe_git_args_ok` treats every `--x=` option as consuming the next word and skips that word unchecked. git takes `--format` (log/show/diff-tree/shortlog) only in attached form, and likely `--unified` too, so a quoted next word such as `'--output=<path>'` is parsed by git as a real option. The quoted span is stripped before `WRITEISH` runs, and `check_git_output_targets` only runs when the first word is `git`. Result: code-reviewer and deploy-engineer can create or truncate files, including forging `.claude/.last-test-run` or emptying constitutional files. Established by code reading and the man pages (`git-shortlog.1:62`, `git-log.1:1662`); not executed. No probe covers it | factory-engineer |
| B | MEDIUM | `guard-dangerous.sh:418-476`, `:702`, `:1606-1631`, `:1896-1907` | The awk tokenizers run in the inherited locale and their exit status is not checked. If awk aborts on multibyte input (the `towc` error was seen live), the strict fence gets zero segments and allows the command. UNVERIFIED: no non-ASCII probe exists. Suggested: `LC_ALL=C`, and fail closed on empty tokenizer output or a non-zero exit | factory-engineer |
| C | LOW | `enforce-ownership.sh:317` | The `infra-application-source` message still lists 3 extensions; the rule at `:195` covers 27. Enforcement is correct | factory-engineer |
| D | INFO | `docs/agents.md` §8 | Recommends `2>&1 \| tail` as a workaround, which the strict fence rejects for code-reviewer and deploy-engineer | factory-engineer |
| E | INFO | `docs/agents.md` §5/§8, `code-reviewer.md:27` | Claims that `--safe-git` refuses output-writing options; finding A shows this is not yet true | factory-engineer |

**Prior findings 1–17:**
- **Fixed:** 2, 3, 4, 5, 7, 8, 9, 10, 11, 12, 14, 16 and 17.
- **Partial:** 1 and 6, both through finding A.
- **13:** fixed, but its block message is stale (finding C).
- **15:** recorded as fixed on the orchestrator's evidence; code-reviewer did not re-diff it.

**Verified as sound by code-reviewer:**
- **Patch and tree:**
  - both patch hashes match;
  - exactly 12 files changed against the r6 baseline, and the other 21 are byte-identical;
  - new-file content was not compared to the patch byte for byte, because blob ids cannot be recomputed inside its fence.
- **Unchanged as required:**
  - `CLAUDE.md`, `.mcp.json`, the dependency graph and B5;
  - no settings widening (only the PostToolUse matcher changed).
- **Agents and enforcement:**
  - all 18 agent tool fences;
  - the ownership fence;
  - the create-record limitations, stated honestly.
- **Validation and results:**
  - validator 0 failures;
  - the suite outputs match the evidence claims.

**Live exposure note (orchestrator):** the round 6 hooks are loaded in the running session. Finding A therefore exists now, for code-reviewer and deploy-engineer subagents. The main session's raw git `--output` path is blocked (live probe R6-2).

### 5.2 Verdict
**REQUEST_CHANGES.** A further repair round and re-review are required before ratification. That needs the human's routing decision.

## 6. Round 7 repair, findings A–E (human authorization `prompt.md` §3.6)

**Changed by factory-engineer, 8 files:**
- the five hooks;
- `code-reviewer.md` and `deploy-engineer.md`;
- `docs/agents.md`.

**Unchanged:** `CLAUDE.md`, `settings.json`, `.mcp.json`, the seed, B5, the dependency graph, README.md, LICENSE and `.gitignore`. No grant, permission, allow entry or allowlist was widened.

**Patches:**
- round 7 delta: 8 files, 963 lines, sha256 `48f42d41dfd5aac9e6d0fed00f898f84b4d7ca04e644363bd56adbb96f5fdfdc`;
- cumulative: 33 files, 5,843 lines, sha256 `a90f13ef2649831bb68d8420aee79acda1a5e41391d5c9be17fa14f0bddd4586`.

The orchestrator re-computed both hashes and the counts.

**Fixes:**
- **A:** `safe_git_args_ok` never skips a word. A separate value beginning with `-`, or a `-` word after `--`, is refused. Attached-only option classes were added. A de-quoted `safe-git-output` backstop applies to every caller.
- **B:** `LC_ALL=C` in all five hooks. Every tokenizer is checked for exit status, an end marker, and non-empty output, and fails closed (`tokenizer-failure`). The test-stop hook treats a failed `git status` as stale.
- **C:** a single extension list drives both the `infra/**` rule and its message.
- **D, E:** the documentation workaround is given per mode, and the safe-git claims are narrowed to what is tested.

**Human decisions applied** (recorded in `docs/agents.md` §11):
- `~/.claude/**` stays default-deny, with no memory exception;
- the loss of `describe --dirty` and `--show-signature` is accepted.

**Outside the A–E scope** (factory-engineer found it; the human must accept or reject it):
- folding of the filesystem's case-insensitive non-ASCII characters before matching;
- a `non-ascii-path` write denial;
- the strict-fence narrowings (`$'…'`, brace expansion, unquoted globs in sort/rg/find).

**Factory-engineer note on §5.1, not adopted:** factory-engineer described probe R6-2 as originally blocked by `constitution-write`. The orchestrator's observation stands: R6-2 used the outside-repository path `/dev/null/zz-probe` and was blocked live by `[outside-repo-write]` (`test-report.md` §B5).

**Test evidence:** `test-report.md` §B6.

### 6.1 Independent re-review of the r7 cumulative patch (pre-ratification, 2026-11-23)

**Reviewed:** cumulative r7 patch (33 files, sha256 `a90f13ef…4586`) and the r7 delta (8 files, sha256 `48f42d41…dfdc`).
- Exactly 8 files differ from round 6. The other 25, including `CLAUDE.md`, `settings.json`, `.mcp.json` and the seed, are byte-identical.
- code-reviewer modified no files.

**VERDICT: APPROVE**, with 2 LOW and 6 INFO findings. code-reviewer states that none of them blocks ratification. Per the human's instruction, none has been repaired.

| # | Severity | Location | Defect | Route |
|---|---|---|---|---|
| 1 | LOW | `guard-dangerous.sh:1661-1665`, `:1754-1760`; `docs/agents.md:392` | Unquoted globs are refused only for sort/rg/find. If a file named `-i` is planted in the working directory, the glob in `bash -n *` expands to `-i`, which turns off syntax-check-only mode, so a following script would run. The docs claim no other allowlisted command can execute a program. Established from code and the bash manual; not executed | factory-engineer |
| 2 | LOW | `guard-dangerous.sh:1645` (and `:1433`, `:2051`, `:1975-2016`); `docs/agents.md:322` | About 30 `$(lc …)` calls do not go through `xf_run`. That includes the input to the strict find `-delete`/`-exec` and jq `env` checks. If `lc` failed, those checks would fail open. No trigger is known under `LC_ALL=C`. The docs overstate the `xf_run` coverage | factory-engineer |
| 3 | INFO | `test-report.md` §B6 | The negative-control "1521 failed" includes 820 cases that round 6 already denied under a different rule id. Only 701 are allow-versus-deny differences | orchestrator (annotated in §B6, the original number kept) |
| 4 | INFO | `guard-dangerous.sh:245-260` | Attached values are accepted without inspection. That is correct under git's parsing, but no real-git probe tested an attached `--output` | factory-engineer (optional test) |
| 5 | INFO | `guard-dangerous.sh:443-458` | The tokenizer end marker is a fixed string, so input could contain it | factory-engineer (optional nonce) |
| 6 | INFO | `guard-dangerous.sh:1602-1625` | `opts_ok` (sort/rg) still skips the value word, relying on measured arity, the pattern finding A removed from `--safe-git` | factory-engineer |
| 7 | INFO | `enforce-ownership.sh:246` | A non-ASCII repository or `$TMPDIR` path would deny every write. That is a lockout, not a bypass | factory-engineer (document) |
| 8 | INFO | live session | False positive: a read-only `grep -E 'BASH\|bash ' FILE \| head` was blocked as `obfuscated-exec` | none |

**Status of earlier findings:**
- A–E: all fixed. B has a residual, LOW 2.
- 1–17: all fixed. 15 rests on the orchestrator's evidence.

**Verified as sound by code-reviewer:**
- **safe-git:** every dash-led word is checked, with no unchecked skip. Forced flags are inserted before the user's arguments. The `safe-git-output` backstop applies to every caller.
- **Locale:** `LC_ALL=C` is set before any tokenizer in all five hooks, and no `tok_run`/`xf_run` call runs in a subshell. Restoring the locale in `format-scala.sh` reopens nothing.
- **Human decisions honoured:** `~/.claude/**` has no memory exception, and the allowlist has no `describe --dirty` or `--show-signature`.
- **Unchanged:** B5, the dependency graph and the MCP pins; no tool or permission widening anywhere in the cumulative diff.
- **Agents, validator and suites:** all 18 agent tool lines match §1, the validator reports 0 failures, and every suite total in §B6 matches the result files.
- **Live identity:** as code-reviewer, under the round 7 hooks, the normal `--safe-git` reads worked and the hook named the caller "code-reviewer". That is a live observation of `agent_type` for this agent.

**Rests only on reported output:**
- factory-engineer ran the suites; code-reviewer read their result files but did not re-run them;
- git versions other than 2.54.0 are UNVERIFIED;
- blob ids could not be compared byte for byte inside the reviewer's fence.

### 6.2 Verdict
**APPROVE** (pre-ratification; not ratification). The human decides whether to route LOW 1–2 and the INFO items before ratifying, or to accept them as stated.

## 7. Round 8 final hardening, LOW 1 and LOW 2 (human authorization `prompt.md` §3.7)

**Changed by factory-engineer, 3 files:** `guard-dangerous.sh`, `enforce-ownership.sh` and `docs/agents.md` (§8 coverage wording and a §12 Round 8 row). The other 30 files are byte-identical to round 7.

**Patches:**
- round 8 delta: 3 files, 518 lines, sha256 `9ec89fc451b7a56de3ed1ffab383b562191d5b0718bc6f5f05c466f372be0a19`;
- cumulative: 33 files, 5,923 lines, sha256 `e5575f6eb04286075edc175c7c5d957a01dcc1a49757092754957351e74c1f02`.

The orchestrator re-computed both hashes and the counts.

**Fixes:**
- **LOW 1:** in the strict fence, every `bash -n` operand must be a literal path. Operands that begin with `-`, `+` or `~`, or contain `$`, a backquote or `* ? [ ] { }`, are refused. Unquoted globs are also refused for `aws` in deploy mode.
  - This closed a direct bypass: under round 7, the real `/bin/bash` ran a script given as `bash -n +n FILE`, which the hook allowed.
- **LOW 2:** every `lc` call in both hooks now goes through the failure check (`lc_ok`/`lcx`).
  - `enforce-ownership.sh` was included because, with its own `lc` failing, round 7 let a write outside the repository through (fault-injection case L19).

**Privilege delta:** narrowing only.
- `bash -n "$CLAUDE_PROJECT_DIR/…"` no longer works; literal paths still work.
- No permission, tool, ownership or allowlist entry changed.

**Test evidence:** `test-report.md` §B7.

### 7.1 Independent review of the round 8 changes and the cumulative r8 patch (pre-ratification)

**Reviewed:** round 8 delta `9ec89fc4…0a19` and cumulative r8 `e5575f6e…1f02`.
- Exactly 3 files differ from round 7, and the other 30 are byte-identical.
- The r7 patch `a90f13ef…4586` is unchanged.
- code-reviewer modified no files.

The review was interrupted twice, by the usage limit and by the computer sleeping, and was resumed each time from where it stopped.

**VERDICT: REQUEST_CHANGES.** The round 8 fixes are correct as scoped: LOW 1 is complete in both strict fences, LOW 2 is complete and fails closed in both hooks, and nothing was widened. Approval is withheld because of finding 1. Per the human's instruction, nothing has been repaired.

| # | Severity | Location | Defect | Route |
|---|---|---|---|---|
| 1 | MEDIUM | `settings.json:19` (`Bash(bash -n *)` in allow); `guard-dangerous.sh:1510` (`check_script_segment` returns early on `bash -n`) | The `bash -n +n FILE` execution path is closed only in the strict fences. For the main session and the other 15 agents, `bash -n +n file.sh`, or `bash -n *` with a planted `+n` file, runs the file. It gets no permission prompt (it matches the allow rule) and no pre-execution script scan. `bash -n +n scripts/cleanup.sh` would get past the settings deny, `cleanup-human-only` and the `APPROVED_ENVS` gate. `bash -n +n -c '<cmd>'` runs a command with no prompt, although the guard still checks the payload for dangerous commands. Established from code, real `/bin/bash` 3.2 (`realbash-low1-r8.txt` C03/C04) and probes B8067/B8068, which expect and get allow. The prompt matcher's handling of `+n` was not executed. Predates round 8 | factory-engineer |
| 2 | LOW | `guard-dangerous.sh:1512` | `check_script_segment` takes the first word without a leading `-` as the script, so `bash +x scripts/X.sh` or `bash -o posix scripts/X.sh` skips the script scan and the operator and environment policy. Such a command is still prompted, because it is not on the allow list. Predates round 8 | factory-engineer |
| 3 | LOW | `docs/agents.md` §8 "Strict globs (round 8)"; `review-report.md` §7; `test-report.md` §B7 | The wording does not say that callers outside the strict fences remain exposed. "Closed a direct bypass" is broader than the fix | factory-engineer (docs); orchestrator (evidence; annotation below) |
| 4 | LOW | `enforce-ownership.sh:393-394` (`norm()` for the ledger rule) | An unchecked `sed` step. If it produced empty output, a structural ledger Edit by dependency-updater would pass. Fault injection only; the ledger does not exist before Phase 2. Not in the open-item list. Predates round 8 | factory-engineer |
| 5 | INFO | `enforce-ownership.sh:417` | An empty `OWNER` matches the main session's empty `AGENT`. Unreachable today: `owner_of` always prints a token | factory-engineer (optional) |
| 6 | INFO | `guard-dangerous.sh:70-77`, `enforce-ownership.sh:109-111` | For non-ASCII input, `lc_ok` checks only that the output is non-empty. Documented and accepted | none |

**factory-engineer's open items, as assessed by code-reviewer:**
- jq `-f`/`-L` is characterised correctly and rated LOW.
- The `has` helper and the other unchecked steps are characterised correctly but incompletely; finding 4 adds one.
- The validator not asserting the round 8 rules is a regression risk, not a hole.
- `aws` being unverified by a real binary is acceptable, because the change only narrows.
- `bash -n -i` with a terminal is refused regardless.

None of these blocks ratification on its own.

**Verified:**
- integrity: hashes, the blob-id chain and the 3-file delta;
- no widening: settings, MCP, `CLAUDE.md`, agents, commands, B5 and the graph are unchanged;
- the §B7 numbers match the result files;
- the test gate does not apply, because no source has changed and the marker is absent.

**Orchestrator annotation (finding 3, evidence wording):** in §7 above and in `test-report.md` §B7, "closed a direct bypass" means closed **for code-reviewer and deploy-engineer only**. As of round 8, the same `bash -n +n` path remains open for the main session and every other agent (finding 1). The original wording is kept for the record.

### 7.2 Verdict
**REQUEST_CHANGES.** A human routing decision is required: either factory-engineer repairs findings 1–4 and code-reviewer does a focused re-check, or the human explicitly accepts the findings. Phase 1 is not ratified.

## 8. Round 9 final repair, round 8 findings 1–4 (`prompt.md` §3.8, §3.9)

**Changed vs round 8, 5 files:**
- `guard-dangerous.sh`: findings 1 and 2;
- `enforce-ownership.sh`: finding 4;
- `validate-agent-files.sh`: assertions for the round 9 rules;
- `settings.json`: removes `Bash(bash -n *)`;
- `docs/agents.md`: finding 3 and the §12 row.

The other 28 files are unchanged since round 8.

**Patches:**
- round 9 delta: 5 files, 672 lines, sha256 `a48b9e2898c3f868eb59a6f4d4c68e60e5dee1ec66124d365b102eec2c58168a`;
- cumulative: 33 files, 6,293 lines, sha256 `90327ed30f7a3254e9ea59dfb138f1854fca120ee00100b8da52ad020a4d63c2`.

The orchestrator re-computed both hashes and the counts. factory-engineer reports that each patch reproduces the live files when applied to its base (`patch-verification-r9.txt`).

**Fixes:**
- **1:** literal-operand rule for `SHELL -n` for every caller (`check_shell_invocation`, `lit_operand_ok`); the early return is removed; the allow rule is removed.
- **2:** a shared shell-option parser (`sh_parse`); ambiguous operands are denied (`shell-operand-ambiguous`); the script policy now applies to the `+x`, `-o NAME` and `--` forms.
- **3:** the scope is stated exactly, and the prompt-level effect is labelled UNVERIFIED.
- **4:** the ledger normalisation fails closed (pipefail, end markers, a line-count check). A second unchecked `jq -r` step was also fixed.

**Side effect, from factory-engineer:** the dangerous-command guard now also blocks `sh -c 'rm -rf /'`, `env -i rm -rf /` and `nice -n 5 rm -rf /`, which round 8 allowed.

**Test evidence:** `test-report.md` §B8.

### 8.1 Independent review of the final cumulative r9 patch (pre-ratification)

**Reviewed:** cumulative r9 `90327ed3…63c2` and the round 9 delta `a48b9e28…168a`.
- Exactly 5 files changed from round 8; the other 28 are byte-identical.
- No widening.
- code-reviewer modified no files.

It was interrupted once by the usage limit and resumed without repeating its integrity checks.

**VERDICT: REQUEST_CHANGES.** Per the human's instruction, nothing has been repaired.

| # | Severity | Location | Defect | Route |
|---|---|---|---|---|
| 1 | MEDIUM (regression from round 8) | `guard-dangerous.sh:1659-1662` (`sh_parse`, `--rcfile`/`--init-file`), `:1733` | The parser skips the value of `--rcfile`/`--init-file` and never passes that file to the script policy. With `-i`, bash runs it. `bash --rcfile scripts/cleanup.sh -i` passes the guard for the main session and the 15 non-strict agents, bypassing `cleanup-human-only`, the script scan and `APPROVED_ENVS`. Round 8 blocked this spelling. The same pre-existing gap: `BASH_ENV=F bash -c true` and `ENV=F sh -i` (no `BASH_ENV`/`ENV` handling). The prompt layer still asks, because no allow entry matches. Established by code trace; the rcfile execution comes from bash(1) and is UNVERIFIED here, since the evidence cases R28/R29 had no `-i` | factory-engineer |
| 2 | LOW (pre-existing; the docs overclaim) | `guard-dangerous.sh:635` (`set_words`) vs `:918-927` (`resolve_segment`); `docs/agents.md:395` | `set_words` does not unwrap `if`, `while`, `until`, `caffeinate`, `stdbuf` or `env -S`. As a result `if bash -n +n scripts/cleanup.sh; then …`, `caffeinate bash -n +n F`, `stdbuf -o0 bash +x scripts/cleanup.sh`, `caffeinate rm -rf /` and `if rm -rf ~; then :; fi` pass the guard; the prompt layer still asks. §8 says "for every caller … parses each invocation" and lists none of these as limits. None of these forms was in the round 9 tests | factory-engineer |
| 3 | INFO | `docs/agents.md:443`, `:447` | The UNVERIFIED prompt sentence appears twice, and one copy ends in ";" | factory-engineer |
| 4 | INFO | `enforce-ownership.sh:413-414` | The line-count pipe has no pipefail. It does not fail open, because the sed end marker is already checked | factory-engineer |
| 5 | INFO (narrowing) | changed expectation F01 | A loop such as `for f in .claude/hooks/*.sh; do bash -n "$f"` is now denied for every caller; files must be named literally | human acceptance |

**Status of the round 8 findings:**
- 1 (MEDIUM): closed for every form tested; finding 2 above is a residual.
- 2 (LOW): mostly closed; finding 1 above is a regression.
- 3 (LOW): closed; the "every caller" sentence overclaims (finding 2).
- 4 (LOW): closed.

**Verified:**
- integrity (hashes, the 5-file delta, 28 files byte-identical);
- no widening (settings: a removal only; B5, the graph, MCP, CLAUDE.md, agents, commands and the seed unchanged; round 7 restrictions intact);
- legitimate work still flows: the orchestrator's scratch scripts, literal `bash -n`, and deploy-engineer's approved scripts;
- the §B8 numbers match the result files.

**Orchestrator annotation:** in `test-report.md` §B8, "the round 9 guard allows 0 of their cleanup variants" holds **only for the 74 forms tested**. The `--rcfile`/`--init-file` with `-i` forms, the `BASH_ENV`/`ENV` forms, and the wrapper and control-word forms in findings 1–2 were not tested and are allowed by the guard. Likewise, the side-effect claim in §8 (`env -i`/`nice`/`sh -c` now blocked) is accurate for those spellings only. The original wording is kept for the record.

**Live exposure note:** the round 9 hooks are loaded in this session. Because `Bash(bash -n *)` was removed, the forms in findings 1–2 reach a human permission prompt rather than running silently.

### 8.2 Verdict
**REQUEST_CHANGES.** The human decides whether to route findings 1–2 to factory-engineer or to accept them as documented residuals. Phase 1 is not ratified.

## 9. Round 10: final targeted changes (`prompt.md` §3.10)

**Changed, 2 files:** `guard-dangerous.sh` and `docs/agents.md`. Nothing else changed.

**Patches:**
- round 10 delta: 190 lines, sha256 `e2dd1a70ab63514ce1af35aeab167b5da07ef80b55a251ac0ba90dcdc8a069c4`;
- cumulative: 33 files, 6,362 lines, sha256 `61730bc8b647a37492c42021ca49191d51b9ebeea2eee446c3bcb396fd00e20a`.

The orchestrator re-computed both hashes. The r9 cumulative `90327ed3…63c2` is unchanged.

**Changes:**
- **Finding 1:** `--rcfile`, `--init-file` and their `=` forms are denied for every caller (`shell-startup-file`), and `resolve_segment` denies them inside wrappers too. Any command that sets `BASH_ENV` or `ENV`, or sets an unreadable variable name, is denied (`shell-startup-env`).
- **Finding 2:** documentation only. The wrapper and control-word limits are listed and the overclaim is removed.
- **Finding 3:** the duplicate sentence is removed.
- Findings 4 and 5 are unchanged.

**Privilege delta:** narrowing only.

**Tests** (`<scratchpad>/r10/evidence/`; the orchestrator verified `SHA256SUMS`, 0 mismatches):
- regression harness: `3488 passed, 0 failed`;
- real shells: 24 forms ran the canary under raw bash/sh. The round 10 hooks allow 0 of them; the round 9 hooks allowed 23;
- new cases on the round 9 hooks: `210 passed, 102 failed`;
- validator: 0 failures; negative validator: 52/0.

**Live probe (orchestrator):** `bash --rcfile <scratch>/r10/nonexistent.sh -c true` was BLOCKED `[shell-startup-file]`.

**Known limits:**
- Startup variables set inside scripts or programs are not detected.
- `HOME`/`ZDOTDIR` with `-l`/`-i`, `PS4` with `SHELLOPTS=xtrace`, and `PROMPT_COMMAND` are UNVERIFIED and not handled.
- zsh, dash and ksh are UNVERIFIED.
- New false positive: any command containing `BASH_ENV=` or `ENV=` is denied.

### 9.1 Focused independent review of the cumulative r10 patch (pre-ratification, code-reviewer on Opus)

**VERDICT: APPROVE.** No finding is a material regression. The round 9 regression (`--rcfile`/`--init-file`) is closed.
- Integrity verified: only the two file sections changed between the r9 and r10 cumulatives.
- No widening.
- Legitimate work still flows.

| # | Severity | Location | Defect |
|---|---|---|---|
| 1 | LOW (pre-existing residual, not a regression) | `guard-dangerous.sh:2427-2431`, `:629/:633`, `:937` | Some `BASH_ENV` spellings still pass the guard for non-strict callers, and the file would run before `bash`: a name split by an expansion (`env BASH_EN${x}V=F bash -c true`), brace expansion (`env {BASH,X}_ENV=F …`) or `$''`. `env` and `export` match no allow entry, so a human prompt is expected (UNVERIFIED live). The strict fences deny these forms. `docs/agents.md:431` admits the class but names no spelling. Suggested rule: with a setter word, deny any assignment whose name contains characters other than `[A-Za-z0-9_]`. Established from code and bash(1); not executed |
| 2 | INFO | `guard-dangerous.sh:1672` | Single-dash `-rcfile F` is covered only by accident, as combined letters including `c`; whether bash 3.2 accepts it is UNVERIFIED. Suggested: deny `-rcfile`/`-init-file` explicitly |
| 3 | INFO | `docs/agents.md:435` | The false-positive note is narrower than the regex. **Phase 13 carry-forward:** the `APPROVED_ENVS` invocation convention must not use `ENV=` |
| 4 | INFO | `guard-dangerous.sh:1832` | A code comment still says every shell invocation goes through `check_shell_invocation` |

**Status of the §8.1 findings:**
- 1: fixed and fails closed; residuals are findings 1–2 above.
- 2: documentation corrected.
- 3: duplicate removed.
- 4 and 5: unchanged, as instructed.

### 9.2 Verdict
**APPROVE** (pre-ratification; this is not ratification).
- Per the human's §3.10 condition, the reviewer approved and found no material regression, so Phase 1 is ready for the human's ratification decision.
- LOW 1 and INFO 2–4 are recorded as accepted-or-route items for the human.
