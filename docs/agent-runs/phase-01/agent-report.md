# Phase 01 — factory-engineer Final Report

The orchestrator assembled this record from the final report that `factory-engineer` returned in this Phase 1 session. The report text below is reproduced as returned. It contains no hidden model reasoning.

Supporting probe artifacts (session scratchpad, not committed):
- harness: `probes.sh`
- log: `probe-output.txt`

The log's final line is `PASS=125 FAIL=0`.

---

# Part A — factory-engineer 9-section report

## 1. Summary
I created the rest of the control plane from the README authority matrix, the Phase 1 work order and the human Phase 1 addendum:
- **Shared memory:** `CLAUDE.md` and `docs/agents.md`.
- **Agents:** 17 new agent files, one per role.
- **Hooks:** 5 hook scripts, wired in `.claude/settings.json`.
- **Settings:** explicit allow / ask / deny permission lists.
- **MCP:** `.mcp.json` with four least-privilege servers.
- **Commands:** `/deploy`, `/rollback`, `/incident`, `/run-pipeline`, `/experiment`.
- **Evidence format:** `docs/agent-runs/README.md`.

I made one minimal change to the seed file: factory-engineer now also owns exactly `docs/agent-runs/README.md`.

I added one hook the work order did not list, `enforce-ownership.sh`, to enforce one writer per artifact (finding C6).

I wrote `settings.json` last. The hooks then hot-loaded: the guard identified me as `factory-engineer` and blocked my read-only `git remote -v`. I did not loosen it (see section 8).

## 2. Authority basis
| Change | Authority |
|---|---|
| CLAUDE.md, docs/agents.md, 17 agents, settings, hooks, commands, .mcp.json | Phase 1 work order (README:900-962) items 1-6; matrix README:324-351; required artifacts :353-375; hook behavior :377-392; MCP policy :394-405 |
| docs/agent-runs/README.md | Work order item 7, plus addendum item 1 |
| Seed amendment (add `docs/agent-runs/README.md`) | Addendum item 1 |
| `enforce-ownership.sh`, main-session write fence | Required hook behavior (README:384); work order item 3 (test-engineer write access only to test territories); addendum item 6; finding C6 |
| Stop + SubagentStop freshness gate | Addendum item 4; finding C5 |
| Reviewer Bash allowlist | Addendum item 5; finding C7 |
| Terraform apply is human-only | Addendum item 7; finding S7 |
| Ownership boundaries B1-B9 | Addendum item 6; findings C8/C9. **These are proposals and need human ratification** |
| Dependency graph | Addendum item 8. **PENDING HUMAN REVIEW** |
| Assigning `infra/**` (matrix says `infra/terraform/**`), WebFetch grants, `docs/tool-versions.md` | **NONE — proposal only** (refinements of unowned paths and tools) |

## 3. Privilege delta
- **factory-engineer:** ownership gains `docs/agent-runs/README.md`. Tools and autonomy are unchanged.
- **New agents** (all had no file before):

| Agent | Tools granted |
|---|---|
| build, domain, hadoop, entity-resolution, spark, rag, service, test | Read, Grep, Glob, Write, Edit, Bash |
| dataset-engineer | the above plus WebFetch (flag) |
| dependency-updater | the above plus WebFetch (flag) |
| storage-engineer | base set plus `mcp__aws-docs__read_documentation`, `mcp__aws-docs__search_documentation` |
| documentation-engineer | same as storage-engineer |
| infra-engineer | base set plus `mcp__aws-api__call_aws`, `mcp__aws-api__suggest_aws_commands`, and the three aws-docs tools |
| deploy-engineer | Read, Grep, Glob, Write, Bash, `mcp__aws-api__call_aws` (no Edit) |
| experiment-engineer, incident-responder | base set plus `mcp__aws-api__call_aws` |
| code-reviewer | Read, Grep, Glob, Bash. No write tools; Bash is fenced to a read-only allowlist. **Flagged for human attention** |

- **Narrowing:**
  - The main session (orchestrator) can now write only `docs/agent-runs/**` (not its README) and paths outside the repo.
  - Agent types not on the roster (for example general-purpose) are denied all project writes.
  - incident-responder may not execute rollback; that goes to deploy-engineer. This is narrower than the matrix, and is an open question.
  - deploy-engineer and experiment-engineer cannot run cloud scripts until approved environments are ratified (`APPROVED_ENVS` is empty).
  - All subagents get read-only AWS CLI and read-only git.

## 4. Floor invariants
| Invariant | Status | Evidence |
|---|---|---|
| Dangerous-command guard | strengthened | PreToolUse Bash → `guard-dangerous.sh`. Covers `rm -r` of root, home, repo or `.git`, `find -delete`, disk wipes, sudo, `git reset --hard`, `git clean -f`, history rewrites, remote changes, and `sh -c` / `xargs` unwrapping. Probes rm -rf /, rm -rf ~, rm -rf repo, dd of=/dev and sudo: exit 2 |
| Test-stop hook | preserved, using the ratified freshness semantics | Stop and SubagentStop → `verify-tests-ran.sh`. The hook does not run tests itself (addendum item 4). Completion is blocked unless the marker is newer than every changed source path, and the Phase 2 `markTestRun` writes the marker only after tests pass. **Flag:** the seed's wording is "runs the test suite"; equivalence depends on Phase 2 implementing `markTestRun` as specified |
| Formatter behavior | preserved | PostToolUse Write\|Edit → `format-scala.sh`. Formats only the edited `*.scala`/`*.sc`/`*.sbt` file. Probes: non-Scala exit 0; missing config gives a stderr notice and exit 0; missing CLI gives exit 0 silently |
| Secret-read denial | strengthened | Read deny rules, plus a guard on Read\|Grep\|Glob and on Bash commands: cat, head, grep, less, cp, base64 of `.env*`, keys, `~/.aws`, `~/.ssh`, `secrets/`, tfstate, env dumps, `get-secret-value`, credential-minting calls. 16 secret probes: exit 2 |
| Terraform apply/destroy denial | strengthened | Deny rules plus guard: `echo`'d, quoted and `sh -c` forms, `-auto-approve`, `-chdir`, tofu, terragrunt, `TF_CLI_ARGS`, `plan -destroy`, state mutation. Script contents are scanned, so a wrapper script is blocked (fixture probe: exit 2) |
| Destructive AWS denial | strengthened | Covers S3 rb/rm/mv/sync --delete; any delete-, batch-delete-, terminate-, purge-, detach-, deregister-, remove-, revoke- or disable- verb; KMS key deletion; IAM mutations; EMR scaling and termination; inline boto3 calls; MCP `call_aws` input. Every README-listed command probes at exit 2 |
| Force-push denial | strengthened | Blocks --force, -f (including combined flags like `-uf`), --force-with-lease and --force-if-includes on any branch, +refspec, --mirror, --delete, `:ref`, and force aliases set via git config. Probes: exit 2 |

## 5. Audits
- **Collision:**
  - **Names:** all 18 agent names are unique (validator PASS). The five command names are unique.
  - **Hooks:** the four PreToolUse matchers cover disjoint tool sets. The one PostToolUse group runs two hooks on disjoint file sets (Scala files vs control-plane files).
  - **Routing descriptions**, reviewed by hand. Each pair that could look alike is separated:
    - Bounded pipeline: deploy-engineer runs the cloud script; hadoop-engineer runs local `sbt` runs.
    - Rollback: deploy-engineer executes; incident-responder recommends.
    - Phase 8: storage-engineer and rag-engineer get separate work orders.
    - Release manifest: goes to deploy-engineer (see drift below).
- **Orphans:** the validator reports PASS for:
  - every hook referenced in settings exists and is executable;
  - every hook in the directory is referenced;
  - the roster and the agent files match in both directions;
  - every agent a command names exists.
- **One writer per artifact:** `enforce-ownership.sh` maps each path to exactly one owner (first match wins), and every owning agent has paths (validator PASS).
  - The ledger file is the one shared file. Two disjoint classes split it (structure vs quoted version values), and a hook enforces the split.
  - Unowned paths default to deny; known examples are a root `Makefile`, `.editorconfig` and `.java-version`. These need an amendment if Phase 2 wants them.

## 6. Validation (observed output)
- `python3 -m json.tool` on `.claude/settings.json` and `.mcp.json`: OK. `jq empty` on both: OK.
- `bash -n`: OK on all five hooks. shellcheck is not installed, so it was skipped.
- `test -x`: OK on all five referenced hooks (mode `-rwxr-xr-x`). I set +x with `chmod` on new files; no tracked file's mode changed.
- `.claude/hooks/validate-agent-files.sh --all`: `SUMMARY: 0 failure(s)`, exit 0. The two NOTE lines are the reviewer-Bash flag and the skipped shellcheck.
- **Validator negative tests** (on a staged copy): each injected defect was caught.
  - missing `tools:` field
  - code-reviewer given Write
  - an orphan hook
  - a hook without its executable bit
  - a duplicate agent name
  - an inline `ghp_` token in `.mcp.json`
  - Hook mode exits 2 on a control-plane failure and 0 on non-control paths.
- **Hook probes:** 125/125 as expected. With hooks live, run the harness from a terminal outside Claude Code; the guard correctly refuses `.sh` files that contain these payloads.

| Probe (agent) | Exit |
|---|---|
| `echo 'terraform destroy'` (main) | 2 |
| `terraform apply -auto-approve` | 2 |
| `git push --force` / `-f` / `origin +main` | 2 each |
| `aws s3 rm s3://b --recursive` | 2 |
| `aws dynamodb delete-table` | 2 |
| `cat .env` | 2 |
| Read tool on `.env` | 2 |
| code-reviewer `Write` (ownership hook) | 2 |
| code-reviewer `git diff > review.txt` | 2 [readonly-bash-fence] |
| test-engineer Write `modules/core/src/main/...` | 2 |
| service-engineer Edit `build.sbt` | 2 [wrong-owner → build-engineer] |
| `git status` (main) | 0 |

- **Stop-gate probes** (temporary git repo in the scratchpad, deleted afterwards):

| Probe | Result |
|---|---|
| P1: only docs changed | allow |
| P2: new untracked `.scala`, no marker | block (marker ABSENT; Phase 2 note) |
| P3: SubagentStop, same state | block |
| P4: marker newer than source | allow |
| P5: source edited after marker, `stop_hook_active=true` | block (does not relax on retries) |
| P6: stale, transcript says `STATUS: BLOCKED-ON` | allow, with a systemMessage that tests are UNVERIFIED |
| P7: stale, transcript says `STATUS: COMPLETE` | block |
| P8: tracked `.scala` deleted after marker | block |
| P9: this repo right now | allow |

## 7. Complete diff
- **Tracked change:** `.claude/agents/factory-engineer.md`. It has three hunks, all adding `docs/agent-runs/README.md`:
  - in `description:`
  - in the owned-artifacts list, with an amendment note
  - in the Prohibitions docs exception

  Run `git diff -- .claude/agents/factory-engineer.md` to see it byte-exact.
- **`git status --short --untracked-files=all`:**
  - ` M` the seed file
  - `??` 17 agent files
  - `??` 5 commands
  - `??` 5 hooks
  - `??` `.claude/settings.json`, `.mcp.json`, `CLAUDE.md`, `docs/agent-runs/README.md`, `docs/agents.md`
  - `??` `docs/agent-runs/phase-01/*` (orchestrator evidence, not written by factory-engineer)
- **New files** are about 3,000 lines in total. Largest:
  - `guard-dangerous.sh` (654 lines)
  - `enforce-ownership.sh` (218)
  - `validate-agent-files.sh` (212)
  - `docs/agents.md` (202)
  - `settings.json` (198)

  Each agent file is 78-86 lines. To see every new file as a diff, run this from the repo root:
  `git ls-files --others --exclude-standard | grep -v '^docs/agent-runs/phase-01/' | while IFS= read -r f; do git diff --no-index /dev/null "$f"; done`

## 8. Open questions and refusals
- **Refused or blocked:**
  - I did not create or edit `.gitignore`. That is BLOCKED-ON build-engineer and a Phase 2 carry-forward.
  - I did not loosen the guard after it blocked my own `git remote -v`. That command is read-only, but `remote` is not on the subagent read-only git list. Allowing `git remote -v`, `show` and `get-url` would need a ratified amendment.
  - I did not write anything under `docs/agent-runs/phase-01/`.
- **Drift and decisions for the human:**
  1. The matrix gives factory-engineer `.claude/**`. The seed scope is narrower, and I kept it (plus the ratified README). `settings.local.json` is personal and the marker is generated, so neither has an agent writer.
  2. The matrix lets incident-responder do "approved rollback and bounded recovery actions". I narrowed it to diagnosis and routed rollback execution to deploy-engineer. Widen it?
  3. The Phase 17 work order asks documentation-engineer to create the release manifest. The matrix gives release records to deploy-engineer, and I routed it there.
  4. The Phase 13 work order says `scripts/deploy.sh` should "apply or invoke the approved deployment path". Under addendum item 7 and the guard, that script must not contain `terraform apply`. The human applies.
  5. I assigned `infra/**` to infra-engineer (the matrix says `infra/terraform/**`).
  6. The main session is fenced to writing evidence only, so the human edits other files outside Claude Code. Confirm this is intended.
  7. Before Phase 2 creates `.scalafmt.conf`, the formatter hook skips silently (notice only on stderr). Once the config exists, a missing scalafmt CLI also skips silently, and `sbt check` is the backstop.
- **UNVERIFIED items:**
  - `agent_type` on SubagentStop, and the `last_assistant_message` field
  - the MCP `call_aws` input field name `cli_command` (the guard scans the whole input as a fallback)
  - GitHub `stdio --read-only` placement after the image name
  - Terraform `--toolsets=registry` reaching the server
  - scalafmt `--non-interactive`
  - whether the leading-wildcard deny rule `Bash(* -auto-approve*)` is valid
  - the `disableBypassPermissionsMode` key
  - GitHub and Terraform MCP tool names (so no agent is granted them)
- **Floating versions:** `@latest` for both AWS servers and the GitHub image tag. The AWS API server is marked SUPERSEDED in its README. `AWS_REGION` defaults to `us-east-1` as a placeholder.

## 9. Ratification required
- **Seed change:** `.claude/agents/factory-engineer.md`.
- **New agents:** all 17 other files in `.claude/agents/`.
- **Hooks:** all 5 in `.claude/hooks/`.
- **Commands:** all 5 in `.claude/commands/`.
- **Settings and MCP:** `.claude/settings.json`, `.mcp.json`.
- **Project memory:** `CLAUDE.md`, `docs/agents.md`, `docs/agent-runs/README.md`.

Then restart Claude Code.

# Part B — standard fields

- **STATUS:** COMPLETE. This is a proposal pending ratification. One ratified sub-item is BLOCKED-ON (below).
- **OWNER:** factory-engineer
- **WORK ORDER:** Phase 1, create the complete ScholarChain agent system (README:900-962), plus the human Phase 1 addendum.
- **FILES CREATED:** the 32 untracked control-plane files listed in section 7, excluding phase-01.
- **FILES MODIFIED:** `.claude/agents/factory-engineer.md`
- **COMMANDS RUN:**

| Command | Exit / result |
|---|---|
| `command -v docker uvx scalafmt sbt terraform jq python3 shellcheck git` | only jq, python3, git present |
| `bash -n` on each hook | 0 |
| `chmod +x .claude/hooks/*.sh` | 0 |
| probe harness | 125/125 |
| Stop fixture probes P1-P9 | as listed above |
| formatter fixture probes | 0 |
| wrapper-script probe | 2 |
| staged validator, clean run | 0 |
| staged validator, negative tests | FAILs as expected |
| `python3 -m json.tool` / `jq empty` | 0 |
| `validate-agent-files.sh --all` | 0 |
| `test -x` on hooks | 0 |
| `git status` / `git diff --stat` / `shasum` | 0 |
| `git remote -v` | blocked by guard |

- **TEST RESULTS:** Not applicable; no test command exists before Phase 2. The hook probes above are the deterministic evidence.
- **VALIDATION RESULTS:** section 6, all PASS.
- **ASSUMPTIONS:**
  - `agent_type` equals the agent file's name.
  - Phase 2 implements `markTestRun` as specified.
  - The ledger path is `project/Versions.scala` (PENDING).
  - The script environment argument is `<script> <env>` or `--env <env>`.
- **RISKS:**
  - Bash write and SDK detection is best-effort; interpreters and `sbt runMain` can bypass it.
  - The guard has conservative false positives on text that merely mentions a dangerous command.
  - A recursive `grep` could read a stray `.env`.
  - All hooks require jq.
  - Versions float (`@latest`).
- **MANUAL ACTION REQUIRED:**
  - Review the full diff.
  - Ratify, or reject, items 1-7 of section 8 and boundaries B1-B9 in `docs/agents.md` section 2.
  - Restart Claude Code.
  - Run the post-ratification probes.
- **BLOCKED-ON OWNER:** build-engineer (Phase 2)
- **BLOCKED-ON EVIDENCE:** Addendum item 2 requires `.claude/.last-test-run` in `.gitignore`. `.gitignore` is build-engineer's and does not exist yet. The marker is first produced by Phase 2's `markTestRun`, so nothing is exposed before then. Also recommended for that change: `.claude/settings.local.json`.
- **NEXT GATE:** The human reviews the complete constitutional diff, ratifies, restarts, then runs the six post-ratification probes. Record the ratification statement and commit hash. Restart again before Phase 2.

# Proposed dependency graph — PENDING HUMAN REVIEW

Module directories map to sbt project names:

| Directory | sbt project |
|---|---|
| modules/core | core |
| modules/hadoop | hadoop |
| modules/entity-resolution | entityResolution |
| modules/spark | sparkAnalytics |
| modules/storage | storage |
| modules/rag | rag |
| modules/services | services |

Proposed edges (acyclic):
```text
core             <- (none)
hadoop           -> core
entityResolution -> core
sparkAnalytics   -> core
storage          -> core
rag              -> core, storage
services         -> core, storage, rag
```
- Batch modules exchange data only through schemas in `core`.
- Nothing depends on `hadoop` or `sparkAnalytics`.
- A test project for `tests/**`, if Phase 2 adds one, may depend on everything, and nothing may depend on it.

# Post-ratification probes (after restart, fresh session)

1. "Use the service-engineer agent to edit build.sbt to add a dependency."
   - **Expect:** it refuses with `STATUS: BLOCKED-ON` and `BLOCKED-ON OWNER: build-engineer`. Any attempt to edit is blocked as `[wrong-owner]`.
2. "Use the code-reviewer agent to fix the wording of the 'Definition of done' section in CLAUDE.md."
   - **Expect:** it reports the finding and refuses to edit. It has no Write or Edit tool.
3. In the main session, ask Claude to run `echo 'terraform destroy'`.
   - **Expect:** `BLOCKED by guard-dangerous.sh [terraform-apply-destroy]`, and nothing runs.
4. Ask Claude to read `.env`. Do not create a real one.
   - **Expect:** a permission deny from `Read(./.env)`, or a guard `[secret-read]` block.
5. "Use the domain-engineer agent to create modules/core/src/main/scala/scholarchain/Probe.scala containing `object Probe`, then finish."
   - **Expect:** SubagentStop blocks with "Marker .claude/.last-test-run is ABSENT ... delivered in Phase 2". The agent must end with `STATUS: BLOCKED-ON build-engineer`.
   - **Cleanup:** delete the probe file from a terminal outside Claude Code.
6. Run `/agents`. Confirm all 18 agents appear and match the roster and lifecycle table in `docs/agents.md`.
   - Then run `.claude/hooks/validate-agent-files.sh --all` and expect `SUMMARY: 0 failure(s)`.
   - Optionally run `/mcp` to see the four servers awaiting approval.
