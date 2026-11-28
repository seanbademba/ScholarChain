# Environment configuration gate: code-reviewer brief review of repair 02

This record was made by the orchestrator on 2026-11-27. It is the brief independent review required by `environment-authorization.md` Part 2c.

**Final diff under review:** the cumulative diff against HEAD e6a5dff, covering 7 files with 356 insertions and 48 deletions. Its sha256 is `c4f2154bb616831aab185d482b0baa080917cef0762d81bdf75bc931779d415e`.

**Verdict: APPROVE.** The change is still awaiting human ratification and a session restart.

The code-reviewer final report follows verbatim.

---

VERDICT: APPROVE. Repair 02 closes the two LOW bypasses (newline continuation and `xargs`) and fixes the docs over-claim from my second review. It only adds restrictions; nothing is widened and no existing rule is weakened. I checked this by reading the code; I did not execute anything.

TRACES (guard line numbers are from the working tree):
- **Backslash-newline.** `scripts/run-experiment.sh --env course \` + newline + `--env persistent` is now blocked. `$CMD` contains `\n`, so the new check in `script_policy` (lines 2024-2027) records an environment error. For the operator, that error blocks with `environment-argument-ambiguous` before the approved-list check. The same check catches a newline inside quotes and a carriage return.
- **xargs.** `printf '%s\n' --env persistent | xargs scripts/run-experiment.sh --env course` is now blocked. `set_words` sets `XARGS_SEEN=1` when it unwraps `xargs` (line 688), and `script_policy` then records an error (lines 2028-2029), which blocks with `environment-argument-ambiguous`. As a fallback, the lowercased text with quotes and backslashes removed is searched for `xargs` (lines 2031-2033), so `xa''rgs` and `x\args` are caught too.
- **Endpoint split by a quoted newline.** `--endpoint-url 'http://localhost:4566` + newline + `@s3.amazonaws.com'` is now blocked. `check_local_isolation` refuses any local or emulator command that spans more than one line (lines 1732-1734), for every caller, including the main session. For operators, the `script_policy` newline check catches it first.

XARGS_SEEN:
- It is a global set to `XARGS_SEEN=0` at line 56, outside any function. Each hook call is a fresh process, so the flag covers one command only and cannot carry over to the next.
- It is assigned outright, not defaulted, so a value inherited from the environment is overwritten.
- The only writer is the `xargs` branch of `set_words`. Once set, it stays set for the rest of the command, which errs on the side of blocking.
- An `xargs` reached by absolute path is matched by its basename. ANSI-C escape spellings are already refused by `obfuscated-exec`.
- `xargs` behind a wrapper that `set_words` does not unwrap (for example `caffeinate`) never reaches `script_policy`. That is the existing round 10 known limit, not something this repair introduced (INFO).

NO WEAKENING OR WIDENING:
- The delta only adds conditions that record an environment error or a local-isolation block.
- `--safe-git diff --stat HEAD` shows no change to `settings.json`, `.mcp.json`, `.claude/agents` or `enforce-ownership.sh`.
- `APPROVED_ENVS="local emulator course"` appears exactly once.
- The rules for `cleanup-human-only` (cleanup stays human-only) and the operator policy are untouched. The report's controls show `echo x | xargs scripts/cleanup.sh` is still `cleanup-human-only`; I took that from the report and did not re-run it.
- One new false positive: any multi-line operator-script or local/emulator command is now refused. That is expected and blocks rather than allows.

DOCS (item 3): accurate.
- `deploy.md:12`, `rollback.md:14`, `run-pipeline.md:12` and `docs/agents.md:160` say the guard covers a repeated `--env` on one line, across lines, through `xargs` and through a command substitution, which matches the code.
- They state that other indirect means (`find -exec`, `parallel`, wrapper scripts) are not covered and must be handled by the Phase 13 scripts.
- The section 12 row (line 576) describes repair 02 correctly.
- INFO: the "through `xargs`" claim holds only where `set_words` unwraps the wrapper; the round 10 wrapper limit in section 8 covers the rest. No change needed.

VALIDATOR: `SUMMARY: 0 failure(s)`, 277 PASS. Guard `bash -n` passes.

FINDINGS: no defects. INFO only: `xargs` behind wrappers that are not unwrapped (`caffeinate`, `if`, ...) is an existing, already documented limit -> factory-engineer, no action required.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Brief independent review of environment-gate repair 02 (Part 2c): review-02 items 1-3 only, diff sha256 c4f2154b...415e.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `.claude/hooks/guard-dangerous.sh --safe-git diff | shasum -a 256` (exit 0; matches c4f2154bb616831aab185d482b0baa080917cef0762d81bdf75bc931779d415e) and `--safe-git diff --stat` (7 files, 356 insertions, 48 deletions)
- `grep -n` on the guard, `environment-authorization.md`, `environment-gate-repair-02.md`, the three command files and `docs/agents.md` (exit 0). One grep with backquotes in its pattern was blocked by my fence (`readonly-bash-fence`); I reran it without them.
- `.claude/hooks/validate-agent-files.sh --all | tail -n 1` and `| grep -c '^PASS'` (0 failures, 277)
- `--safe-git diff --stat HEAD -- .claude/settings.json .mcp.json .claude/agents .claude/hooks/enforce-ownership.sh` (empty)
- `grep -c` for the `APPROVED_ENVS` line (1); `bash -n` on the guard (passes)
TEST RESULTS: not run (I cannot run tests). Only control-plane files changed, so the test-marker gate does not apply. The focused regression results come from the factory-engineer repair-02 report only.
VALIDATION RESULTS: validator 0 failures, 277 PASS; guard syntax OK; checksum matches.
ASSUMPTIONS: The traces come from reading the code; I executed nothing.
RISKS: The on-disk guard is already live before ratification (documented). The wrapper limits from round 10 still apply.
MANUAL ACTION REQUIRED: Human ratification of the environment configuration gate, then a session restart.
NEXT GATE: Human ratification and restart.
