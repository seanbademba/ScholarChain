# Environment configuration gate: repair 02

- **Findings:** `environment-gate-review-report-02.md` new items 1-3 (newline continuation, xargs argument injection, the docs claim).
- **Routed to:** factory-engineer.
- **Authority:** `environment-authorization.md` Part 2c (Option A).
- **Orchestrator check (2026-11-27):** `git diff | shasum -a 256` = `c4f2154bb616831aab185d482b0baa080917cef0762d81bdf75bc931779d415e`. The cumulative diff covers 7 files, with 356 insertions and 48 deletions, which matches the report.
- **Brief independent review:** `environment-gate-review-report-03.md`.

The factory-engineer final report follows verbatim.

---

STATUS: COMPLETE. Repair 02 is done and still a proposal: not ratified, not committed, no Phase 13 work. Authority: `environment-authorization.md` Part 2c (Option A). The brief independent review is next.

**What changed (narrowing only)**

1. **Newlines (item 1).**
   - `script_policy`: an operator-script command containing a newline or carriage return is now `environment-argument-ambiguous`. This covers backslash-newline continuations and newlines inside quotes.
   - `check_local_isolation`: any multi-line local or emulator command is denied (`local-env-real-aws`).
2. **xargs (item 2).**
   - `set_words` now sets a flag, `XARGS_SEEN=1`, when it unwraps `xargs`. The flag starts at 0 and stays set for the whole command.
   - `script_policy` treats the environment as ambiguous when the flag is set. As a backstop it does the same when the de-quoted, lowercased command contains `xargs`, which also catches `xa''rgs`.
3. **Docs (item 3).** In `deploy.md`, `rollback.md`, `run-pipeline.md` and `docs/agents.md` section 5, the "repeated `--env`" claim now says exactly what it covers:
   - covered: repeats on one line, across lines, through `xargs` and through a command substitution;
   - not covered: other indirect forms such as `find -exec`, `parallel` or a wrapper script, so the Phase 13 scripts must refuse a repeated `--env` themselves.
   - Section 12 has a new repair 02 row.
4. **Validator.** Two new assertions, one per rule.
5. **Unchanged:** `settings.json`, `.mcp.json`, ownership, agent files and the approved names (exactly `local emulator course`).

**Verification** (all commands used only as inert guard inputs; no AWS, no script executed)
- `bash -n` passes on all 5 hooks, and `jq empty` passes for `settings.json` and `.mcp.json`.
- `validate-agent-files.sh --all` exits 0 with `SUMMARY: 0 failure(s)` and 277 PASS lines (275 before).
- No file mode changed (`git diff --summary` is empty).

| Suite | Result |
|---|---|
| New repair-02 cases | 20/20 |
| Existing focused | 46/46 |
| Prior | 80/80 |
| Floor | 17/17 |
| Negative control: repair-02 cases on the repair-01 guard | 10 match, 10 differ |

- **Repair-02 cases blocked:**
  - the reviewer's two examples;
  - a plain newline, and a newline inside quotes;
  - the endpoint split across a quoted newline (main session: `local-env-real-aws`);
  - `--env local \`, newline, `--profile prod`;
  - `xargs -n1`, `env xargs`, `env -i xargs -0` and `xa''rgs`.
- **Repair-02 cases unchanged:**
  - `echo x | xargs scripts/cleanup.sh` is still `cleanup-human-only`;
  - a multi-line command from deploy-engineer is blocked first by its strict fence (`readonly-bash-fence`).
- **ALLOW controls:** single-line `--env course` and `--env=emulator` for the operators, multi-line `ls`/`pwd`, `xargs echo`, main-session `xargs scripts/check.sh`, and main-session `deploy.sh --env course`.
- **Negative control detail:** the 10 that differ are every newline and `xargs` bypass case, all allowed by the repair-01 guard.

**Diff** (cumulative against HEAD)
```
 .claude/commands/deploy.md            |  13 +-
 .claude/commands/rollback.md          |  16 +-
 .claude/commands/run-pipeline.md      |  12 +-
 .claude/hooks/guard-dangerous.sh      | 310 +++++++++++++++++++++++++++++++---
 .claude/hooks/validate-agent-files.sh |  21 +++
 CLAUDE.md                             |   2 +-
 docs/agents.md                        |  30 +++-
 7 files changed, 356 insertions(+), 48 deletions(-)
```
- sha256 of the full `git diff`: `c4f2154bb616831aab185d482b0baa080917cef0762d81bdf75bc931779d415e`.

**Residual limits**
- **Not seen by the guard:** arguments added through `find -exec`, `parallel` or wrapper scripts. These are now stated in the docs as left to the Phase 13 scripts.
- **False positives (fail closed):**
  - any multi-line operator-script command, or any local/emulator command that spans more than one line;
  - any operator-script command whose text contains `xargs`.
- **Hooks are already live:** they run from disk, so the repaired guard is enforcing in the working tree now.
- **Restart:** a session restart is required after human ratification.

**Files to ratify:** `.claude/hooks/guard-dangerous.sh`, `.claude/hooks/validate-agent-files.sh`, `.claude/commands/deploy.md`, `.claude/commands/rollback.md`, `.claude/commands/run-pipeline.md`, `CLAUDE.md`, `docs/agents.md`. The test files (`repair02.tsv`, `harness2.sh`, and the repair-01 guard in `repair01/hooks/`) were kept in session scratch space.
