# Environment configuration gate: code-reviewer re-review (after repair 01)

Recorded by the orchestrator, 2026-11-27. This is the mandatory independent review of the repaired cumulative diff, sha256 `8cb466746a5f7f3e7849876caf9db1566f6f7da2616f48664b3aeb5f79f87af5`, required by `environment-authorization.md` Part 2b. The code-reviewer final report follows verbatim.

---

VERDICT: REQUEST_CHANGES (minor). All six original findings are resolved: I traced each of your examples through the repaired code and every one is now blocked. The `set_words` / `-c` change does not weaken any rule, and nothing is widened. Two new LOW issues remain, both found by reading the code (I did not run anything). They are the same kind of problem as old finding 2: script arguments the guard never sees, so a non-approved environment can still get past the guard. Both affect only experiment-engineer, because deploy-engineer's strict fence refuses multi-line commands and `xargs`. If you would rather not run another round, ratifying with both recorded as known limits is reasonable: the `ask` prompt, the existing scripts' strict argument counts, and the section 11 rule that Phase 13 scripts must refuse a repeated `--env` still stand behind them.

NEW FINDINGS
1. LOW `.claude/hooks/guard-dangerous.sh:544-548` (`segments`), `:553-567` (`tokenize`) and `script_policy` (around `:1988-2005`). A newline hides script arguments from the environment check.
   - **Cause.** Commands are split into segments line by line, and the tokenizer starts each line with no open quote. Nothing handles a backslash-newline or a newline inside quotes.
   - **Example (experiment-engineer):** `scripts/run-experiment.sh --env course \` followed by a newline and `--env persistent`. The guard's segment 1 has the arguments `--env course \` (a plain `\` word, so no error), so it is allowed. Segment 2 starts with `--env`, which is not a script, so nothing checks it. bash joins the lines and the script receives `--env course --env persistent`.
   - **Same cause in the isolation check.** It reads words line by line, so in `--endpoint-url 'http://localhost:4566` + newline + `@s3.amazonaws.com'` only the first line is checked. The second line has no `://` and no `endpoint`, so it passes. Whether a client then treats the newline URL as host `s3.amazonaws.com` is UNVERIFIED (Python's `urlsplit` strips `\n`).
   - **Fix:** in `script_policy`, treat any newline in `$CMD` as ambiguous, the same way the new substitution check does. -> factory-engineer
2. LOW `.claude/hooks/guard-dangerous.sh:683-690` (`set_words` `xargs` branch) with `script_policy`. `xargs` adds arguments from stdin that the guard never sees.
   - **Example (experiment-engineer):** `printf '%s\n' --env persistent | xargs scripts/run-experiment.sh --env course`. `set_words` drops the `xargs` wrapper, so `env_arg_parse` sees only `--env course` and the command is allowed.
   - **Fix:** set a flag when `xargs` is unwrapped, and have `script_policy` treat the environment as ambiguous when it is set. -> factory-engineer
3. INFO. The command files (`deploy.md`, `rollback.md`, `run-pipeline.md`) and section 5 say the guard refuses a "repeated ... environment argument". That claim does not hold for items 1-2. Fix the code or state these forms as limits. -> factory-engineer

(a) ORIGINAL FINDINGS, TRACED THROUGH THE REPAIRED CODE
- **F1 (docs): resolved.**
  - `CLAUDE.md:23` and both places in section 5 now say the on-disk guard enforces the list as soon as the file is saved, the list is procedurally not in force until ratification and restart, and no operator script may be run before then.
  - All existing operator scripts still reject `--env` at their own argument-count check.
- **F2 (`env_arg_parse`): resolved for every example you named.**
  - `{--env,persistent}`, `$X` and a planted glob (`*`): the new case on each word catches `$`, backquote, `*`, `?`, `[`, `]`, `{`, `}`, and `env_err` blocks with `environment-argument-ambiguous`.
  - Backquote and `$(...)` substitution: the new `case "$CMD"` check in `script_policy` catches them.
  - Errors now accumulate, and the `--env` value is checked with shell patterns instead of a regex.
  - The newline and `xargs` gaps are new items 1-2 above.
- **F3: resolved.**
  - `'http://localhost:4566 @s3.amazonaws.com'` is one tokenized word. `li_url_ok` is anchored and its path class is `[a-z0-9._~/-]`, so the space and `@` fail.
  - `{--profile,prod}`: the `profile` substring rule catches it, and so does the brace-word rule.
- **F4: resolved.** `LI_AWSCLI_RE` now accepts `/` before `aws`, so `/opt/homebrew/bin/aws ` matches.
- **F5: resolved.** Every `[[ =~ ]]` goes through `li_re`, where status 2 blocks with `tokenizer-failure`. The "cannot fail open" comment is gone; the validator asserts this.
- **F6: resolved.** With `sw_c=1` after a `-c` unwrap, `set_words` stops instead of dropping the payload word as an assignment. So `W=("X=1 rm -rf /")` is no longer empty, `check_script_segment` gets a non-empty W_SH, `check_shell_payload` splits the payload, and `check_rm_segment` blocks it. The same path catches:
  - `sh -c 'X=1 scripts/cleanup.sh'` (`cleanup-human-only`);
  - `sh -c 'env X=1 scripts/cleanup.sh'`. The whole payload word matched `[A-Za-z_]*=*`, which is why it used to be dropped.

(b) THE `set_words` / `-c` CHANGE
- `sw_c` is local to each call and only changes the case where the payload begins with an assignment.
- Nested `-c` works: the inner `sh -c` sets `sw_c` again in the recursive call.
- An assignment-only payload (`sh -c 'X=1'`) is harmless: the inner W is empty and nothing runs.
- `W_ASSIGN` has no readers, so no rule depended on it.
- The new "or W_SH" condition on the skip only matters when W is empty, and then `check_script_segment` returns at `n=0` anyway. It is harmless and creates no new empty-W path.
- Passing a multi-word W[0] to the other checks was already the HEAD behaviour for `sh -c 'rm -rf /'`.
- I found no new bypass.

(c) NO WIDENING
- `--safe-git diff --stat HEAD` shows no changes to `settings.json`, `.mcp.json`, `.claude/agents`, or `enforce-ownership.sh`.
- `scripts/*` stays in `ask` (`settings.json:37-39`).
- `cleanup-human-only`, `script-not-approved-for-agent` and the operator `case` are unchanged.
- `APPROVED_ENVS="local emulator course"` appears exactly once, and `persistent` is not approved.

(d) COMMAND FILES
- All three use `argument-hint: --env <local|emulator|course>`.
- All three state that the list is pending ratification, that approving a name authorizes nothing else, and that `persistent` reconciliation stays in Phase 13.
- All three still end `BLOCKED-ON` until the Phase 13 scripts accept `--env` and the gate is ratified. Routing is unchanged.

(e) DOCS
- Section 5 (argument convention and isolation), section 9 (AWS MCP migration deferred, per Part 2b), section 11 and the section 12 repair row match the code.
- The first 12-13 gate row still says the `X=1` gap is "found, not fixed". That is historical, and the next row records the fix.
- The one over-claim is new item 3.

(f) VALIDATOR
- `SUMMARY: 0 failure(s)`, 275 PASS, 0 FAIL.
- The 12 new checks only confirm the code is present, apart from the skip-loop regex and the "cannot fail open" check, which are meaningful.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Bounded independent re-review of the cumulative environment-gate diff (sha256 8cb46674...7af5; 7 files) against review findings 1-6 and `environment-authorization.md` Part 2b.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `--safe-git diff | shasum -a 256` (exit 0; checksum matches), `--safe-git diff --stat`, `--safe-git status --porcelain` (exit 0)
- `--safe-git diff --` for the guard, the commands, the validator, `CLAUDE.md` and `docs/agents.md` (exit 0)
- `grep -n` on Part 2b and on the guard (exit 0)
- `.claude/hooks/validate-agent-files.sh --all` piped to `tail` and to `grep -c` (0 failures; 275 PASS)
- `--safe-git diff --stat HEAD --` for `settings.json`, `.mcp.json`, agents and `enforce-ownership.sh` (empty)
- `bash -n guard-dangerous.sh` (passes)
TEST RESULTS: not run; the reviewer cannot run tests. No relevant source changed (control plane only), so the test-marker gate does not apply. The factory-engineer harness results (focused 46/46, prior 80/80, floor 17/17, fault injection 5/6) come from its report only and were not re-run.
VALIDATION RESULTS: validator 0 failures and 275 PASS; guard syntax OK; diff checksum matches.
ASSUMPTIONS: New items 1-2 come from reading the code, not from running it. Whether a client treats a newline URL as a real host is UNVERIFIED.
RISKS: The on-disk guard is already live. Items 1-2 are guard-layer bypasses for experiment-engineer only, with the `ask` prompt as the backstop (UNVERIFIED live).
MANUAL ACTION REQUIRED: Human decides between one small fix (treat a newline in `$CMD` and an unwrapped `xargs` as ambiguous for operator scripts) and accepting items 1-2 as documented limits. Then ratification and a session restart.
NEXT GATE: Human decision on items 1-2 (factory-engineer fix or accepted limits), then ratification of the environment configuration gate and a session restart.
