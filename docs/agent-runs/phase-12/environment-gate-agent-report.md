# Environment configuration gate: factory-engineer report

Recorded by the orchestrator, 2026-11-27. The factory-engineer final report follows verbatim. Orchestrator check: `git diff | shasum -a 256` = `9e883a3e3c6a41434de4802dedaf384c075a1fb401414678d153f3b6778a905c`, which matches the report. `docs/agents.md` contains the Part 2a `persistent` wording, and the phrase "drop or rename" appears 0 times.

---

STATUS: COMPLETE. This is a proposal only and is not ratified. Nothing was committed and no Phase 13 work was done.

## 1. Summary
I made the narrowly scoped environment-gate amendment the human authorized on 2026-11-27, plus the Part 2a decision on `persistent` that you relayed. Changes:
- **List:** `APPROVED_ENVS` is now exactly `local emulator course`.
- **Argument parsing:** the old `env_arg_of` is replaced by `env_arg_parse`. The environment now comes only from one explicit `--env <env>` or `--env=<env>`. Ambiguous forms are denied.
- **New check:** a `local`/`emulator` invocation is denied if the same command names a real AWS profile, credential or role selector, a non-loopback endpoint, or the `aws` CLI.
- **Docs:** `docs/agents.md` (sections 5, 11 and 12) and the `CLAUDE.md` status row are updated. The section 11 `persistent` item uses your wording (inspect and reconcile with `course`, preserve durable data, state, protection and staged cleanup, no blind rename or removal, report conflicts for human approval). The phrase "drop or rename" appears nowhere.
- **Validator:** new assertions for the exact list, the absence of `env_arg_of`, and the new rules.
- **Unchanged:** `settings.json` (scripts stay in `ask`), `.mcp.json`, ROSTER, ownership, agent files and commands.

**`--environment` is removed, as is `-e`.** They are not the approved convention. If they were silently ignored, a script that still honoured them could run in an environment the guard never checked. So both, and every prefix of `--environment` (`--e`, `--en`, `--envi`, …), are refused as `environment-argument-ambiguous` for operator scripts.

## 2. Authority basis
- `docs/agent-runs/phase-12/environment-authorization.md` Part 1: the names, the `--env <env>` convention, and the authorization for factory-engineer to make the `APPROVED_ENVS` change.
- Part 2a (relayed by you): `persistent` is not approved, plus the wording for the reconciliation item.
- Everything else in this amendment is narrowing.

## 3. Privilege delta
- **deploy-engineer** (deploy, rollback, smoke-test, run-bounded-pipeline, archive-evidence) and **experiment-engineer** (run-experiment): widened as authorized. These scripts can now pass the environment gate with `--env local|emulator|course`. Before, every such run was blocked. Every other layer still applies: the `ask` prompt, the strict deploy fence, the script scan, `cleanup-human-only`, the operator policy, and the Terraform and AWS denials.
  - The existing Phase 12 scripts check their argument counts strictly and accept no `--env`, so in practice they fail at their own usage check.
- **Narrowed, for operator scripts:** positional, `-e`, `--environment`, repeated, empty, non-literal, wrong-case, after-`--` and conflicting environment arguments.
- **Narrowed, for every caller including the main session:** `local`/`emulator` invocations that also contain AWS settings.
- **No change to:** tools, ownership, autonomy, or any agent file.

## 4. Floor invariants
- **Dangerous-command guard:** preserved (`rm -rf /`, `rm -rf ~`, `git reset --hard`, `dd` disk wipe are all still blocked).
- **Test-stop hook:** preserved (not touched).
- **Formatter:** preserved (not touched).
- **Secret-read denial:** preserved (`cat .env` and `cat ~/.aws/credentials` blocked).
- **Terraform apply/destroy denial:** preserved, including `scripts/deploy.sh --env course && terraform apply …` and `…; terraform destroy`.
- **Destructive AWS denial:** preserved (`s3 rb`, `iam delete-role`, `ec2 terminate-instances` blocked).
- **Force-push denial:** preserved (`--force`, `+main`, `-f` after a script call).
- Evidence: the floor regression set below, 17/17.

## 5. Audits
- **Collision:** no new agent, command or hook. The three new rule ids are unique.
- **Orphan:** the validator reports 0 failures (wiring, existence and orphan checks included).
- **One-writer-per-artifact:** unchanged; I touched only factory-engineer files.

## 6. Validation
- **Shell syntax:** `bash -n` passes on all 5 hooks. shellcheck is not installed.
- **JSON:** `jq empty` passes for `.claude/settings.json` and `.mcp.json`.
- **Executable bits:** all 5 hooks pass `test -x`. `git diff --summary` is empty, so no mode changed.
- **Validator:** `.claude/hooks/validate-agent-files.sh --all` exits 0 with `SUMMARY: 0 failure(s)` and 263 PASS lines, including the 8 new gate checks. The NOTEs are the pre-existing ones: reviewer Bash flagged, shellcheck skipped, aws-api and github pins pending.
- **Frontmatter:** checked by the validator (name, description, explicit tools); passes.
- **Synthetic PreToolUse cases** (all in scratch, no real AWS, no script executed): **80 cases, 79 PASS, 1 FAIL.**
  - Env policy passes: deploy-engineer `smoke-test.sh --env course …`, `--env=emulator`, `--env local`, `bash scripts/smoke-test.sh --env course`, and `--env emulator --endpoint-url http://localhost:4566`, `127.0.0.1:4566/` and `[::1]:4566`. experiment-engineer `--env course` and `--env=local`.
  - Blocked `environment-not-approved`: `--env persistent`, `--env prod`, `--env staging`, no `--env`, and `deploy.sh --verify plan abc`.
  - Blocked `environment-argument-ambiguous`: positional `local` or `course`, a repeated or conflicting `--env`, `--env $X`, `--env "${X}"`, `--env 'cour*'`, an empty `--env`, `--environment`, `-e`, `--envir`, `--ENV`, `--env=COURSE`, a conflicting `persistent` or `--target=local`, and `-- --env course`.
  - Blocked `local-env-real-aws`:
    - flags: `--profile`, `--credentials-file`, `--role-arn`;
    - endpoints: `s3.amazonaws.com`, `localhost.evil…`, `user@evil`, `127.0.0.1.evil…`, an `AWS_ENDPOINT_URL` set to an evil host, `$U` or `"http://local"host.example.com`, and `AWS_ENDPOINT_URL_S3` set to a real host;
    - variables: `AWS_PROFILE`, `AWS_ACCESS_KEY_ID` via `export`, `AWS_SESSION_TOKEN`, `AWS_SHARED_CREDENTIALS_FILE`, `SCHOLARCHAIN_AWS_READONLY_PROFILE`, quoted `"AWS_PROFILE"=`;
    - a trailing `&& aws sts …`.
    - These are blocked for the main session and infra-engineer too.
  - Unchanged rules: `cleanup.sh --env course` still gets `cleanup-human-only` (deploy-engineer, experiment-engineer, infra-engineer, main). A wrong operator still gets `script-not-approved-for-agent`. code-reviewer still gets `readonly-bash-fence`.
  - Main session is unchanged: `deploy.sh --env course`, a positional smoke-test, `--env persistent` and `check.sh --env local` are all allowed, as before.
  - **The 1 FAIL is case 65:** `sh -c 'AWS_PROFILE=p scripts/run-experiment.sh --env local'` is ALLOWED. It is a pre-existing parser gap (section 8 below), not caused by this change.
- **Negative control** (HEAD guard from `git show HEAD:…`, copied to scratch): 27/80 decisions match the new guard and 53 differ.
  - HEAD blocks every operator-script case with `environment-not-approved` (empty list).
  - HEAD allows the new `local-env-real-aws` main-session and infra-engineer cases (48, 76-78).
  - HEAD also allows case 65.
  - Every ALLOW the new guard adds is an operator script with one explicit approved `--env`.
- **Floor regression:** 17/17 blocked.

## 7. Complete diff
`git diff --stat`:
```
 .claude/hooks/guard-dangerous.sh      | 195 ++++++++++++++++++++++++++++++----
 .claude/hooks/validate-agent-files.sh |   9 ++
 CLAUDE.md                             |   2 +-
 docs/agents.md                        |  18 +++-
 4 files changed, 197 insertions(+), 27 deletions(-)
```
The full diff is 324 lines, sha256 `9e883a3e3c6a41434de4802dedaf384c075a1fb401414678d153f3b6778a905c`. Reproduce it with `git diff`. The hunks:
- **guard, line 40:** the `APPROVED_ENVS` comment and value.
- **guard, line 1557:** `env_arg_of` replaced by `env_arg_parse`, plus the new `check_local_isolation` with the regexes `LI_AWSVAR_RE`, `LI_SELECTOR_RE`, `LI_LOOPBACK_RE` and `LI_AWSCLI_RE`.
- **guard, `script_policy`:** parses in the calling shell. The new blocks are `environment-argument-ambiguous`, `environment-not-approved` for a missing `--env`, and the `local-env-real-aws` call for every caller allowed to run the script.
- **guard, strict-fence comment:** updated.
- **validator:** one block of assertions.
- **`CLAUDE.md`:** the status row.
- **`docs/agents.md`:** section 5 (deployment paragraph and deploy-fence table row), section 11 (Phase 13/14 item), section 12 (new log row).

## 8. Open questions, refusals and residual limits
- **Pre-existing gap you should know about (found, not fixed).** When a `sh -c`/`bash -c` payload starts with `VAR=value`, `set_words` treats the whole payload as one assignment word and drops it. All per-segment checks for that payload are then skipped.
  - Reproduced with both the HEAD and the new guard (experiment-engineer): `bash -c 'X=1 rm -rf /'`, `sh -c 'X=1 scripts/cleanup.sh'` and `sh -c 'env X=1 scripts/cleanup.sh'` are all allowed. `X=1 scripts/cleanup.sh` at top level is blocked.
  - It also causes case 65.
  - I did not fix it, because the work order forbids other rule changes. No `permissions.allow` entry matches these commands, so they are expected to reach a human prompt (UNVERIFIED).
  - I recommend a separately authorized repair round. It touches the dangerous-command floor.
- **Guard limits.** The guard layer is static and best-effort.
  - It cannot see the session's inherited `AWS_*` environment, `~/.aws/config`, or the script's own behaviour.
  - Only `localhost`, `127.x` and `[::1]` count as loopback. An emulator reached as `host.docker.internal` or by a container name would be blocked and would need an amendment.
  - Combined short options containing `e` (for example `-xe`) are not treated as environment selectors.
  - The primary control is the Phase 13 script requirements in section 11.
- **Callers with no env check are unchanged.** The main session, `check.sh` and infra-engineer `plan.sh` still have no environment check, so `plan.sh … course …` positional and main-session `--env persistent` are still allowed. This is not widened.
- **Drift, not edited (to keep scope minimal).** `.claude/commands/deploy.md`, `rollback.md` and `run-pipeline.md` still say `APPROVED_ENVS` is empty, and use a positional `<environment>`. This is recorded in section 11 for a later amendment.
- **The working-tree guard is already live.** Hooks are executed from disk on every tool call, so the modified guard is already enforcing in this working tree, before ratification. The new rules only narrow, except the authorized env allow-path, and that still hits `ask`. If the human rejects the change, the human can restore HEAD with `git checkout -- .claude/hooks/guard-dangerous.sh .claude/hooks/validate-agent-files.sh CLAUDE.md docs/agents.md`.
- **AWS MCP deprecation.** The aws-api MCP server says it is reaching end of development and recommends the managed AWS MCP Server (migration guide: https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md). This is already a human-only successor option in section 9; nothing was changed here.

## 9. Ratification required
A session restart is required after ratification so that `CLAUDE.md` and `docs/agents.md` are re-read and the amendment is formally in force. Files to review: `.claude/hooks/guard-dangerous.sh`, `.claude/hooks/validate-agent-files.sh`, `CLAUDE.md`, `docs/agents.md`. The case files and harness (`cases.tsv`, `floor.tsv`, `harness.sh`, HEAD copy in `pre/hooks/`) were kept in session scratch space.
