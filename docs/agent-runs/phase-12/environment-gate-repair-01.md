# Environment configuration gate: repair 01

- **Findings:** code-reviewer findings 1-6, `environment-gate-review-report.md`.
- **Routed to:** factory-engineer.
- **Authority:** `environment-authorization.md` Part 2b.
- **Orchestrator check (2026-11-27):** `git diff | shasum -a 256` = `8cb466746a5f7f3e7849876caf9db1566f6f7da2616f48664b3aeb5f79f87af5`. The cumulative diff covers 7 files, with 323 insertions and 48 deletions, which matches the report. `settings.json` and `.mcp.json` are not modified.
- **Independent re-review:** `environment-gate-review-report-02.md`.

The factory-engineer final report follows verbatim.

---

STATUS: COMPLETE. This is a repair proposal only. It is not ratified, not committed, and no Phase 13 work was done.

## 1. Summary
I fixed review findings 1-6 in one bounded round, as authorized in `docs/agent-runs/phase-12/environment-authorization.md` Part 2b.
- **Hooks changed:** `guard-dangerous.sh` and `validate-agent-files.sh`.
- **Docs changed:** `CLAUDE.md` and `docs/agents.md` (sections 5, 9, 11, 12).
- **Commands changed:** `deploy.md`, `rollback.md` and `run-pipeline.md` now use the explicit `--env <local|emulator|course>` contract.
- **Not touched:** `settings.json`, `.mcp.json`, agent files, ROSTER, ownership. The approved names stay exactly `local emulator course`.
- Every dangerous string was tested only as inert guard input. Nothing was executed and there was no AWS access.

## 2. Authority basis
- Part 2b (human authorization of targeted repairs).
- Parts 1 and 2a for the unchanged names and the `persistent` handling.

## 3. What changed, per finding
- **1 (wording):** `CLAUDE.md:23` and the two places in `docs/agents.md` section 5 (the gate bullet and the deploy-fence table row) now say three things:
  - the on-disk guard enforces the proposed list as soon as the file is saved;
  - procedurally it is not in force until human ratification and a session restart;
  - no operator script may be run before then.
- **2 (`env_arg_parse`):**
  - An argument word containing `$`, a backquote, `*`, `?`, `[`, `]`, `{` or `}` now makes the invocation ambiguous. Quoted literal forms count too.
  - Errors now accumulate instead of overwriting each other.
  - The `--env` value is checked with shell patterns instead of a regex.
  - **Also found while fixing this:** `segments()` cuts a command substitution out of the argument list, so `--env course `echo x`` and `$(echo --env persistent)` passed the guard. `script_policy` now marks an operator-script command ambiguous if it contains `` ` ``, `$(`, `<(` or `>(` anywhere.
- **3-5 (`check_local_isolation`), rewritten:**
  - **Text checks:** an `AWS_*` variable name other than `AWS_REGION`, `AWS_DEFAULT_REGION` and `AWS_ENDPOINT_URL[_<SERVICE>]`; the substrings `profile`, `credential`, `role[-_]?arn`, `sso` (as a word or with `_`/`-`) and `.aws` in any spelling; `aws` by path (`/opt/homebrew/bin/aws`).
  - **Word checks** on the de-quoted words of the whole command:
    - expansion characters are refused, unless the word is exactly a loopback URL;
    - an `endpoint` value must be exactly `http(s)://localhost|127.d.d.d|[::1]`, an optional `:port`, and an optional `/path` of `[a-z0-9._~/-]`. Whitespace, `@`, `?` and `#` are refused, and so is a missing value;
    - any other `://` word must also be a loopback URL.
  - **Regex errors:** every `[[ =~ ]]` goes through `li_re`, so a regex error (status 2) now denies with `tokenizer-failure`.
  - The incorrect "cannot fail open" comment is gone.
- **6 (MEDIUM, `set_words`):**
  - After a `-c` unwrap, the command-string word is no longer dropped as a `VAR=` assignment (`sw_c` flag).
  - Both per-segment loops no longer skip a segment that has a shell invocation (`W_SH`).
  - `env X=1 …` inside `-c` is covered.
- **Commands:** all three now carry:
  - an `argument-hint` of `--env <local|emulator|course>`;
  - an environment-contract paragraph: proposal pending ratification and restart; approval of a name is not authorization to deploy, apply or spend; `persistent` is not approved and its reconciliation stays in Phase 13;
  - scripts invoked as `--env <env>`.

  Routing and ownership are unchanged, and the commands still end `BLOCKED-ON` until Phase 13.
- **Section 9:** notes that the AWS MCP migration is deferred until after submission. Section 12 has the repair-round row.
- **Validator:** 12 new assertions (repair rules present, no remaining skip loop, no "cannot fail open" claim, the three commands use `--env`).

## 4. Privilege delta
Narrowing only:
- the spellings above, including `http://[::1]:4566` as an operator-script argument (use `localhost` or `127.0.0.1`);
- substitutions in operator-script commands;
- `-c` payloads that start with an assignment are now fully checked.

No tool, ownership, allowlist, ask or deny entry was added or widened.

## 5. Floor invariants
All seven are preserved: dangerous-command, test-stop, formatter, secret-read, Terraform apply/destroy, destructive AWS, force-push.
- The floor suite passes 17/17.
- The dangerous-command guard is **strengthened**: `bash -c 'X=1 rm -rf /'`, `bash -c 'rm -rf / --x=y'` and `sh -c 'env X=1 rm -rf ~'` are now blocked (`rm-recursive-root`). The pre-repair guard allowed all three.

## 6. Audits
- **Collision:** no new names, commands or hooks.
- **Orphan:** the validator shows 0 failures.
- **One-writer:** unchanged; every touched file is owned by factory-engineer.

## 7. Validation
- **Shell syntax:** `bash -n` passes on all 5 hooks. shellcheck is not installed.
- **JSON:** `jq empty` passes for `settings.json` and `.mcp.json`.
- **Executable bits and modes:** `git diff --summary` is empty, so no mode changed.
- **Validator:** `validate-agent-files.sh --all` exits 0 with `SUMMARY: 0 failure(s)` and 275 PASS lines (was 263). The NOTEs are the pre-existing ones.
- **Suites on the repaired guard:**

| Suite | Result | Notes |
|---|---|---|
| Focused (46 cases) | 46/46 | Includes every example the reviewer named; each is blocked with the expected rule, and `sh -c 'AWS_PROFILE=p … --env local'` gets `local-env-real-aws`. Also includes 4 ALLOW controls for plain `X=1` `-c` payloads |
| Prior 80 | 80/80 | One expectation changed: case 40, `'http://[::1]:4566'`, is now `environment-argument-ambiguous` because `[` is a glob character. Case 65, the old gap, now passes |
| Floor | 17/17 | |
| Fault injection (scratch copies, broken regexes) | 5/6 denied with `tokenizer-failure` | The one allowed run has no URL word, so the broken URL regex is never evaluated. That is expected behaviour |

  One focused case expects `BLOCKED` rather than a specific rule: `--env local $(echo x)` is caught first by the pre-existing `shell-startup-env` rule.
- **Negative control** (pre-repair guard, diff `9e883a3e…`):
  - focused: 16/46 match the new expectations, 30 differ (every finding case);
  - prior 80: 78/80 match; only cases 40 and 65 differ.

## 8. Diff
`git diff --stat`:
```
 .claude/commands/deploy.md            |  13 +-
 .claude/commands/rollback.md          |  16 +-
 .claude/commands/run-pipeline.md      |  12 +-
 .claude/hooks/guard-dangerous.sh      | 281 ++++++++++++++++++++++++++++++----
 .claude/hooks/validate-agent-files.sh |  18 +++
 CLAUDE.md                             |   2 +-
 docs/agents.md                        |  29 +++-
 7 files changed, 323 insertions(+), 48 deletions(-)
```
- The full diff against HEAD is 603 lines, sha256 `8cb466746a5f7f3e7849876caf9db1566f6f7da2616f48664b3aeb5f79f87af5`. Reproduce it with `git diff`.
- It is cumulative: the original gate amendment plus this repair.
- Untracked evidence, not mine: `docs/agent-runs/phase-12/environment-authorization.md`, `environment-gate-agent-report.md` and `environment-gate-review-report.md`.

## 9. Residual limits and open items
- **Static layer only.** It cannot see the session's inherited environment, `~/.aws/config`, or what a script does. The Phase 13 scripts remain the primary control (section 11).
- **False positives (fail closed):**
  - any local/emulator command containing `profile`, `credential`, `sso`, `.aws`, an `aws_` substring, or a non-loopback URL;
  - any operator-script command containing a substitution;
  - `http://[::1]` given to an operator script.
- **Unchanged known limits:**
  - wrappers that `set_words` does not unwrap (`if`/`while`/`until`, `caffeinate`, `stdbuf`, `env -S`; round 10);
  - the main session, `check.sh` and infra-engineer's `plan.sh` still have no environment gate.
- **Fault injection coverage:** done for the URL, selector and AWS-variable regexes only. The aws-CLI regex goes through the same `li_re` path but was not injected.
- **The hooks are already live.** They run from disk, so the repaired guard is enforcing in this working tree now.
- **Still needed:** the mandatory independent review (Part 2b) of this diff.

## 10. Ratification and restart
A session restart is required after human ratification. Files to review: `.claude/hooks/guard-dangerous.sh`, `.claude/hooks/validate-agent-files.sh`, `.claude/commands/deploy.md`, `.claude/commands/rollback.md`, `.claude/commands/run-pipeline.md`, `CLAUDE.md`, `docs/agents.md`. The test files (`focused.tsv`, `cases.tsv`, `floor.tsv`, `harness.sh`, `faultinject.sh`, and the pre-repair guard in `prerepair/hooks/`) were kept in session scratch space.
