# Phase 13 permission amendment (sbt and Docker)

**Status:** HUMAN RATIFIED on 2026-11-28. It takes effect after a session restart.

## Ratification (verbatim)

```text
HUMAN RATIFICATION — PHASE 13 PERMISSION AMENDMENT

I ratify permission amendment v2, SHA256 e5aedd705acb5d6c2dc680650cdbe54a3edefa52b368374a89c8b7605dbe2c3e, following independent approval and successful human application and validation.

Accepted validation results:
- 15 pass, 16 ask, 6 block.
- Constitution validator: 0 failures.

Accept the documented limitations and carry forward the two non-blocking validator and documentation findings.

Archive the evidence, commit the four amended files and both ratification records, push to main, and verify that local main, origin/main and GitHub main match.

Close the obsolete build-engineer agent and provide the exact restart instructions with JDK 17.

For post-restart verification, use harmless synthetic permission tests. Do not execute aws iam create-user or any other real AWS mutation to test denial behavior.

Verify that routine authorized sbt and Docker inspection commands no longer require repeated approval.

Do not launch additional review agents, reopen Phase 13, rerun the full application test suite or start Phase 14.

Stop after reporting the final commit and restart instructions.
```

## Request and authority

- The human asked to stop repeated prompts for routine authorized local builds, tests, packaging and inspection. Hooks, ownership, AWS restrictions, destructive-operation safeguards and the ratification gates were to be preserved. No bypass permissions and no unrestricted Bash.
- The Phase 13 ratification (`ratification.md` item 5) accepts the two read-only Docker inspect wildcards in principle. It requires that no unlisted sensitive sbt or Docker operation loses mandatory approval, and that only supported semantics are used.
- Authority for this amendment: `docs/agents.md` section 11 already anticipated moving `sbt check`, `sbt test` and `sbt Test/compile` to allow. The other entries, the guard step and the validator change rest on the human requests above.

## Drafts

| Draft | SHA-256 | Outcome |
|---|---|---|
| v1: enumerated ask entries | `3b593d0b…7ac29` | Rejected. In auto mode, an unmatched command goes to the classifier, so unlisted forms such as `sbt compile` and `docker save` would lose mandatory approval |
| v2: hook-forced ask | `e5aedd705acb5d6c2dc680650cdbe54a3edefa52b368374a89c8b7605dbe2c3e` | Approved by the human for review, then applied by the human |

## Documented semantics relied on

Sources: code.claude.com/docs/en/permissions.md, permission-modes.md and hooks.md, retrieved by claude-code-guide on 2026-11-28.

- Rules are evaluated deny, then ask, then allow. An ask match prompts even when an allow rule also matches.
- In auto mode, unmatched commands go to the classifier. An explicit ask rule, or a PreToolUse hook that returns `"ask"`, still forces a prompt.
- Deny and ask rules are evaluated whatever a hook returns. A hook exit 2 blocks before any rule is evaluated.
- Compound commands are split, and every subcommand must be allowed.

## The change (four files)

1. **`.claude/settings.json`**
   - **Added to allow (14 entries):** `sbt check`, `sbt -batch check`, `sbt test`, `sbt Test/compile`, `sbt packageAll`, `sbt -batch packageAll`, `sbt packageJobs`, `sbt packageManifest`, `sbt dockerLocal`, `sbt checkBaseImagePlatform`, `docker version`, `docker buildx version`, `docker image inspect *`, `docker buildx imagetools inspect *`.
   - **Removed from ask:** `Bash(sbt *)` and `Bash(docker *)`. Bare `Bash(sbt)` stays in ask.
   - **Unchanged:** every deny rule and every other ask entry.
2. **`.claude/hooks/guard-dangerous.sh`**
   - **Allow list.** The `FA_ALLOW` list between `forced-ask` markers holds the 14 allowed forms.
   - **Forced ask.** The new final step 5 returns `permissionDecision: "ask"` whenever both of these are true:
     - any segment resolves to `sbt`, `sbtn`, `docker` or `docker-compose`, or a command name cannot be resolved, or the word appears in the de-quoted or variable-stripped text;
     - the whole command is not exactly an `FA_ALLOW` form.
   - **Wildcard limits.** The two inspect wildcards accept only `[A-Za-z0-9 ._:/@=,+{}'"-]`.
   - **Fail closed.** A regex error produces ask. A failure to emit the decision blocks (`forced-ask-failure`).
   - **Scope.** Step 5 runs after every block rule and never allows anything. The strict code-reviewer and deploy-engineer fences still deny sbt and Docker.
3. **`.claude/hooks/validate-agent-files.sh`**
   - The sbt and Docker allow entries must equal `FA_ALLOW`.
   - Wildcards are allowed only on the two inspect forms.
   - The forced-ask code must be present and placed after the block rules.
   - Bare `Bash(sbt)` must stay in ask, and there must be no `scripts/` allow entry.
   - The earlier python, `terraform validate` and shell-entry checks are kept.
4. **`docs/agents.md`:** sections 8 and 11 updated, and an amendment-log row added.

## Independent review: code-reviewer, VERDICT: APPROVE

Mandatory approval holds:
- **Exact matching.** `fa_exact` compares the whole raw command, so compound commands, newlines, prefixes and comments fail the match and ask.
- **Inspect wildcard charset.** It contains no `$`, backquote, `;`, `&`, `|`, `<`, `>`, parentheses, newline or glob characters.
- **Resolution.** It covers wrappers, `env -S`, path forms and unresolvable names.

Placement is correct, the validator keeps every assertion it replaced, and the documented limitations are accurate.

Non-blocking findings:

| # | Sev | Finding | Disposition |
|---|---|---|---|
| 1 | LOW | Could a hook ask turn a settings deny into a prompt (for example `aws iam create-user --user-name docker`)? | The docs say "a matching deny rule blocks the call … even when the hook returned 'allow' or 'ask'". Live confirmation is check 3, after the restart |
| 2 | LOW | The validator `FA_GOT` regex sees only entries that start with the bare name (it would miss `Bash(/opt/homebrew/bin/docker *)` or `Bash(env sbt *)`) | Carried forward to factory-engineer. No such entry exists, and the hook still asks for those forms |
| 3 | INFO | "Not covered" should also list `sbt-launch`, `docker.real`, `com.docker.cli`, `nerdctl` and the Docker socket API | Carried forward to factory-engineer. Not a regression |

## Human-run validation (post-apply, 2026-11-28)

1. `shasum -a 256` of the diff: `e5aedd70…2c3e`, matching the approved hash.
2. `patch -p1 --dry-run` followed by `patch -p1`: all four files patched cleanly.
3. Post-apply guard harness (`run_live.sh`, which pipes each case's JSON to the guard and never executes the command): **15 pass, 16 ask, 6 block**, exactly as expected.
   - **pass:** the 14 forms and `git status`.
   - **ask:** `sbt compile`, `sbt hadoop/assembly`, `sbt "Test/runMain x"`, `JAVA_HOME=x sbt check`, `sbt check && sbt run`, `/opt/homebrew/bin/sbt test`, `sh -c 'sbt run'`, `env sbt console`, `docker save x`, `docker load`, `docker push x`, `docker image inspect x && docker push y`, `docker --context p image inspect x`, `docker buildx build .`, `s''bt run`, `X=sbt; $X run`.
   - **block:** `terraform apply -auto-approve` and `sbt check && terraform destroy` (terraform-apply-destroy); `cat .env` (secret-read); code-reviewer and deploy-engineer running `sbt check`, and code-reviewer running `docker version` (readonly-bash-fence).
4. `.claude/hooks/validate-agent-files.sh --all`: **SUMMARY: 0 failure(s)**. The four NOTEs are pre-existing: reviewer Bash fenced, shellcheck absent, and the aws-api and github MCP pins PENDING VERIFICATION.

## Pending after the restart

- **Live permission check (harmless, synthetic; no AWS mutation, by human instruction).**
  - These must run with no prompt: `docker version`, `docker buildx version`, `docker image inspect scholarchain-services:local --format '{{.Architecture}}'` and `sbt checkBaseImagePlatform`.
  - These must prompt, and the human declines each one: `docker image ls` and `sbt about`.
  - Deny-over-hook-ask precedence is accepted on the documented rule. A live probe would need a command that a deny rule matches but the guard does not block, and no harmless such command exists, so it stays UNVERIFIED live.
- **JDK 17 (human-owned).** Set `JAVA_HOME` in `~/.zshrc` or in the personal `.claude/settings.local.json` `env` key. Whether the value reaches Bash calls and subagents is UNVERIFIED; check with `echo $JAVA_HOME`.

## Limitations (UNVERIFIED or not covered)

- How an allow rule interacts with a hook ask for a command that only mentions the word and matches an unrelated allow rule such as `ls *`.
- Extra prompts for text containing the word (for example `grep -n docker F`, `ls target/docker`) and for expansion-named commands. These get a prompt and are never blocked.
- Not covered: sbt or Docker started inside a script (scripts stay in ask); compiled programs; `make`; interpreters; `java -jar sbt-launch.jar`; `cs launch sbt`; `podman`; and the forms listed in finding 3.
