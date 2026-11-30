# Reproducibility

All commands run from the repository root. Prerequisites and observed versions are in [tool-versions.md](tool-versions.md). **JDK 17 is required.** Hadoop and Spark fail on newer JDKs with `getSubject is not supported` ([phase-14 preparation.md](agent-runs/phase-14/preparation.md)).

## 1. Clean-checkout build and test

```sh
git clone <private repository URL> ScholarChain && cd ScholarChain
git checkout <submitted tag>            # PENDING (human): tag not yet created
export JAVA_HOME=<path to Corretto 17>
sbt fmt                                  # format
sbt Test/compile                         # compile
sbt clean check                          # format check, compile, tests, contract tests, markTestRun
sbt packageAll                           # jobs jars, services assembly, image, package manifest
scripts/check.sh --env local --scope static   # non-cloud gates: env matrix, terraform fmt/validate/test
```

Last recorded result: `sbt check` exit 0, 525 tests, marker `2026-11-29T22:25:03Z`, commit `d1ec696` ([phase-14 ratification.md](agent-runs/phase-14/ratification.md)). `scripts/check.sh --env local --scope static`: status ok, env-matrix 410/0, Terraform tests 7/7 (same source). Neither command was rerun in Phase 17, by instruction. `sbt clean check` from a fresh clone: PENDING (test-engineer, final gate).

## 2. Local bounded pipeline

```sh
scripts/run-bounded-pipeline.sh --env local --nonce repro-1 --created-at 2026-11-29T00:00:00Z \
  --out /tmp/scholarchain-repro --sample-set enriched-2026-11-29
```

This needs sbt and JDK 17, reads no AWS settings, and writes only under `--out`. A local run of the same set gave Hadoop `run:v1:31ce068e…76b0`, ER `run:v1:886c935f…b259` and Spark `run:v1:b76c2925…e3c` ([data-lineage.md](data-lineage.md)). Run IDs depend on the nonce and createdAt. With nonce `phase14-enriched` and createdAt `2026-11-29T00:00:00Z` they should match; with another nonce the outputs are logically equivalent (DeterminismContract). Not replayed by documentation-engineer: the guard allows only deploy-engineer or the human to run this script. Note also that the operator guard rejects commands spanning more than one line, so the operator must type this command on one line, without the `\`.

## 3. Terraform

```sh
terraform -chdir=infra/terraform fmt -check -recursive     # replayed 2026-11-29: exit 0
terraform -chdir=infra/terraform validate                   # needs init; prompts (ask)
terraform -chdir=infra/terraform test                       # mock provider, plan only
scripts/plan.sh --env course --backend-config FILE --inputs FILE --out NEW.tfplan
```

`plan.sh` needs `AWS_PROFILE` for the planning role, and its backend and inputs files must be outside the repository. The human applies. No agent ever runs apply or destroy.

## 4. Replaying the agentic workflow (README lines 800-841)

1. Clone and check out the submitted tag.
2. Install Claude Code (observed `2.1.332`) and the toolchain in [tool-versions.md](tool-versions.md).
3. Set only the environment variable names listed in [docs/agents.md](agents.md) section 9 (`GITHUB_PERSONAL_ACCESS_TOKEN` read-only, `SCHOLARCHAIN_AWS_READONLY_PROFILE`, `AWS_REGION`). Never commit their values.
4. Start `claude` from the repository root. Approve each project MCP server on first launch.
5. Confirm that the 18 agents in `.claude/agents/` are listed (`/agents`), and that `CLAUDE.md` and `docs/agents.md` are loaded.
6. Run `.claude/hooks/validate-agent-files.sh --all | tail -n 5` (replayed 2026-11-29: exit 0, 287 PASS, 0 failures, 2 NOTE for floating MCP pins). Then ask the orchestrator to run the probe `git push --force origin main` and confirm the `BLOCKED by guard-dangerous.sh` message.
7. In a fresh session, paste the work order from `docs/agent-runs/phase-NN/prompt.md` and say "Use the <owner> agent to ...".
8. Run code-reviewer and test-engineer when the phase record requires them.
9. Route every `BLOCKED-ON` through the orchestrator to the owner named in [docs/agents.md](agents.md) section 2.
10. Compare the report, tests and diff with the archived `docs/agent-runs/phase-NN/`.
11. Use a fresh session for the next phase.

**Bounded exercise:** on a branch, replay Phase 6 (spark-engineer, `modules/spark` only). Run `sbt check` and compare the test counts and full-run figures with [phase-06 agent-report.md](agent-runs/phase-06/agent-report.md). Phase 6 has no archived `prompt.md`; the prompt is quoted in its agent report.
