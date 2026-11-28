# Environment configuration gate: code-reviewer report

Recorded by the orchestrator, 2026-11-27. The code-reviewer final report follows verbatim. It reviewed the uncommitted diff with sha256 `9e883a3e3c6a41434de4802dedaf384c075a1fb401414678d153f3b6778a905c`.

---

VERDICT: REQUEST_CHANGES (minor). The core change matches the authorization and is correct. I found no HIGH or MEDIUM defect in the diff itself, but three LOW issues should be fixed or explicitly accepted by the human. One is wording in the constitutional text that is untrue right now. The other two are guard-layer bypasses in the new parsing and isolation code. Separately, the pre-existing gap that factory-engineer reported is real and is MEDIUM.

FINDINGS (ranked; every line reference is in the working tree):

1. LOW `CLAUDE.md:23` and `docs/agents.md:288` (and the matching wording in `docs/agents.md:300`). These lines say that until ratification "the ratified state is an empty list and every deployment-script execution is blocked". That is not true of what is actually enforced. Hooks run from disk, so the modified guard already applies `APPROVED_ENVS="local emulator course"` in this working tree. factory-engineer's report §8 admits this, but the constitutional text does not. In practice there is no current exposure: every existing operator script (`deploy.sh:5`, `rollback.sh:5`, `smoke-test.sh:5`, `run-bounded-pipeline.sh:5`) has a strict argument-count check and rejects any `--env`, and `scripts/*` stays in the `ask` list (`settings.json:37-39`). Fix: say that the on-disk guard enforces the proposed list as soon as it is saved, that it is procedurally not in force until ratification and restart, and that no operator script may be run before then. -> factory-engineer

2. LOW `.claude/hooks/guard-dangerous.sh:1586-1650` (`env_arg_parse`). It does not fail closed on extra argument words that the shell would expand after the guard has looked at them. Only the `--env` value is checked against `^[a-z][a-z0-9-]*$`. Other words with brace, glob or `$` expansion fall into the `*)` branch with no name match. Example, traced through the code but not run: as experiment-engineer, `scripts/run-experiment.sh --env course {--env,persistent}` passes the guard, and bash then gives the script `--env course --env persistent`. The same happens with `$X` when X is set earlier in the same command, or with a glob that matches a planted file named `--env=persistent`.
   - For deploy-engineer the strict fence mostly covers this: it refuses unquoted braces, and it rejects any standalone `X=` segment.
   - Fix: mark the invocation ambiguous (`ENV_ERR`) when any argument word contains `$`, a backquote, `*`, `?`, `[`, `{` or `}`, the same way `shell-operand-ambiguous` works. Until then, the section 11 requirement that Phase 13 scripts refuse a repeated `--env` is the real control. -> factory-engineer

3. LOW `.claude/hooks/guard-dangerous.sh:1672-1698` (`check_local_isolation`). Two ways around it, both traced in the code, not run:
   - **Endpoint check.** It runs only on the de-quoted text (`CMD_DEOB`), and a space counts as the end of the URL. So `--endpoint-url 'http://localhost:4566 @s3.amazonaws.com'` passes. The script receives a single argument whose userinfo-style host, by common URL parsing, is the real AWS host. The docs' claim that "userinfo is refused" fails for this spelling.
   - **Selector check.** `LI_SELECTOR_RE` needs `=`, a space or the end of the text after `--profile`, so the brace form `{--profile,prod}` gets past it.
   - Both need deliberate obfuscation, not an accident, and section 5 states the layer is best-effort.
   - Fix: check endpoint values per tokenized word, rejecting whitespace or `@` inside the word, and refuse brace, glob and `$` words in a local or emulator invocation (this pairs with finding 2). -> factory-engineer

4. INFO `.claude/hooks/guard-dangerous.sh:1682` (`LI_AWSCLI_RE`). An aws CLI called by absolute path (`/opt/homebrew/bin/aws sts ...`) is missed because a `/` comes before `aws`. The impact is small: that call does not make the local script itself target AWS. -> factory-engineer

5. INFO `.claude/hooks/guard-dangerous.sh:1656` (comment). The claim that the check "cannot fail open" is too strong. If a regex fails to compile, `[[ =~ ]]` returns 2, which counts as "no match". The four fixed regexes do compile under bash 3.2: the reported harness has both allow and block cases for each one. -> factory-engineer

6. MEDIUM, pre-existing and not introduced by this diff. `.claude/hooks/guard-dangerous.sh` `set_words` (lines 638-643 and 672-677) together with the empty-W skip at lines 1900 and 2602.
   - **Mechanism, confirmed by reading the code.** `sh -c 'X=1 ...'` unwraps to a single word, `X=1 ...`. That word matches `[A-Za-z_]*=*`, so it is dropped as an assignment, W becomes empty, and the segment is skipped before `check_rm_segment` and `check_script_segment` (which would otherwise have parsed W_SH and the payload).
   - **Pre-existing.** HEAD has the same code: `W_ASSIGN=1; W=` at line 634 and the skip at lines 1764 and 2453. The diff does not touch `set_words`.
   - **Effect, for every caller with general Bash** (main session and the 15 non-strict agents): the guard checks the dangerous-command floor (`bash -c 'X=1 rm -rf /'`), `cleanup-human-only` and the operator/environment policy (`sh -c 'X=1 scripts/run-experiment.sh --env persistent'` for experiment-engineer) are all skipped. `caffeinate`, `stdbuf` and `if` wrappers (round 10 known limit) already bypassed the same policy.
   - **Not affected:** deploy-engineer, whose strict fence allows only `bash|sh scripts/...` and no `-c`.
   - **Backstop:** no allow entry matches these commands, so they should reach a human prompt (UNVERIFIED live). It is MEDIUM because it bypasses the floor at guard level. It should get a separately authorized repair round. -> factory-engineer (needs human authorization)

VERIFIED CHECKS:
- **Diff checksum.** The sha256 of `--safe-git diff` is 9e883a3e3c6a41434de4802dedaf384c075a1fb401414678d153f3b6778a905c, as expected. The diff covers 4 files, 197 insertions and 27 deletions.
- **Item 1: list and `persistent`.**
  - `APPROVED_ENVS="local emulator course"` appears exactly once (guard line 57).
  - `persistent` appears only in comments, in `ENV_NAMES_KNOWN` (used only for conflict detection) and in the block text. It is approved nowhere.
  - The section 11 `persistent` item matches Part 2a: inspect and reconcile with `course`; preserve durable data, state, resource protection and staged cleanup; no blind rename or removal where identities, state paths or destruction behavior could change; conflicts go to the human.
- **Item 2: argument parsing.** Repeated, empty, wrong-case, after-`--`, `-e`, `--environment` and its prefixes, `--env --env=x`, `--env=course=x`, positional names and `--opt=persistent` all set `ENV_ERR`.
  - Segments are checked separately, and a `bash`/`sh` script operand and nested `-c` reach `script_policy`.
  - For deploy-engineer, `scripts/*` and `bash scripts/*` reach `script_policy`.
  - Exceptions: findings 2 and 6.
- **Item 3: local isolation.** The loopback regex correctly refuses `localhost.evil`, `127.0.0.1.evil`, `localhost:port@evil`, `localhost#`, `localhost$X`, non-`[::1]` IPv6 and decimal IPs. `CMD_DEOB` is lowercased and keeps `$`.
  - False positives: any `aws_` substring (for example `aws_kms.tf`), `credential`, or `endpoint` text anywhere in a local or emulator command.
  - The stated limits are honest. Exceptions: findings 3-5.
- **Item 4: no other widening.**
  - `settings.json`, `.mcp.json`, agent files, commands and `enforce-ownership.sh` are unchanged (empty diff stat).
  - `scripts/*` stays in `ask`, and the `cleanup.sh` deny rules are present.
  - The `cleanup-human-only`, `script-not-approved-for-agent` and empty-list blocks are kept in `script_policy`.
  - The Terraform, AWS, secret and force-push code is not touched.
  - The only widening is operator scripts with exactly one approved `--env`.
- **Item 5: docs.** The non-authorization statement is present in `CLAUDE.md`, §5, §11, §12 and the guard comment. Exception: finding 1.
- **Item 6: validator.** It exits with SUMMARY 0 failures and 263 PASS lines, including the 8 new gate checks.
  - The exact-list check (count equals 1, plus an exact line match) is meaningful.
  - The other 7 checks only confirm that code is present (env_arg_of absent; env_arg_parse, check_local_isolation and their block ids and call sites present), so they cannot show the rules behave correctly.
- **Item 7:** see finding 6.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Independent read-only review of the uncommitted factory-engineer environment-configuration-gate amendment (guard-dangerous.sh, validate-agent-files.sh, CLAUDE.md, docs/agents.md) against environment-authorization.md Parts 1 and 2a.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `--safe-git status --porcelain`, `--safe-git diff --stat`, `--safe-git diff | shasum -a 256` (exit 0)
- `--safe-git diff` (exit 0)
- several `grep -n` of the guard, scripts and docs (exit 0)
- `--safe-git show HEAD:.claude/hooks/guard-dangerous.sh | grep -n -F ...` (exit 0)
- `ls -l .claude/.last-test-run`; `bash -n guard-dangerous.sh` (exit 0)
- `.claude/hooks/validate-agent-files.sh --all | tail -n 40` (SUMMARY: 0 failure(s)); the same piped to `grep -c '^PASS'` (263) and `grep` (8 gate PASS lines)
- Blocked by my own fence, not retried: a `cd ... &&` prefix (`readonly-bash-fence`), `sed -n` (`readonly-bash-fence`), a grep pattern containing `scripts/\*` (`script-not-approved-for-agent`, a false positive), and a grep pattern with backticks (`readonly-bash-fence`).
TEST RESULTS: not run (reviewer cannot run tests). No relevant source changed (control plane and docs only), so the test-marker gate does not apply; the marker is dated Nov 26 00:08. The harness results (80 cases with 79 PASS; floor 17/17; negative control 27/53) are taken from the factory-engineer report only and were not re-run.
VALIDATION RESULTS: validator 0 failures and 263 PASS; `bash -n` on the guard passes; diff checksum matches.
ASSUMPTIONS: The behaviour of the bypasses in findings 2, 3 and 6 comes from reading the code, not from running it. The effect of the space-containing URL depends on the client's URL parser.
RISKS: The modified guard is already live on disk before ratification (finding 1). Finding 6 is a guard-level floor bypass, with only the ask prompt as backstop (UNVERIFIED).
MANUAL ACTION REQUIRED: The human decides whether to fix findings 1-3 now or accept them as documented limits, and whether to authorize a separate repair round for finding 6. Ratification and a session restart are still required.
NEXT GATE: factory-engineer revision (or a human decision to accept the findings), then human ratification of the environment configuration gate and a session restart.
