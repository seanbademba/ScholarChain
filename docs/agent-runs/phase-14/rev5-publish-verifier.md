# Phase 14 REV5 publication verifier recovery

November 30, 2026 CST. Artifact revision `314d06450d6901efe6e79e4a7a51b5b9da0d1236` and approved Plan D stay pinned. The original worktree, artifact bytes, original package manifest and existing immutable query tag were preserved during the repair.

## Observed evidence

- Original `target/package-manifest.json` SHA-256: `5bffd03a0383d6b1370f589aa696f643fda23726ec248c71e0c4153c9c5a322a`.
- Docker Engine 29.9.3 `.Id`, package manifest `.image.imageId`, local OCI `.Descriptor.digest`, ECR query tag digest and independently hashed ECR manifest bytes all matched `sha256:225305906790dad02190f779bb5b1fecfb4ee0bdbffd5dfc9ab086cf8dcfe054`.
- Local `.Descriptor.annotations["config.digest"]` and remote OCI `.config.digest` both matched `sha256:1a71e38e32ebc0c9ebb849d20bdbef2cc734812b65796f6e49f2838cff70575d`. The legacy comparison used the manifest-shaped local ID as the expected configuration digest. Jobs and read tags were absent, and the failed publish created no record.

## Recovery and review boundary

A separate clean tooling worktree supplies the verifier. The publisher requires the same Git repository, exact clean artifact HEAD, full artifact revision, the original package manifest path and its pinned SHA-256. It verifies the supplied Plan D bytes against the existing approved SHA-256 and applies the existing account, revision, zero-task plan, budget and repository checks to the REV5 checkout. The publisher verifies ECR manifest bytes and compares the corresponding digest types. OCI indexes fail closed. Existing tags are verified before newly absent tags can be uploaded. A publish record is written under the REV5 checkout, records the actual config digest and registry manifest digests, and identifies the separate tooling revision.

Continue using the original clean REV5 checkout for staging, loader and activation. Their existing plan, Terraform output, ECS image/tag, publish record and loader run-ID checks use REV5. The loader still requires the succeeded attempt 05 pipeline record and matching Spark and ER run IDs. Activation still requires its own approved plan and authorization phrase.

The normal workflow uses one revision for tools and artifacts. This recovery separates those identities explicitly and needs independent review and human approval of the isolated tooling revision before use. A human must commit the reviewed tooling changes in the isolated worktree to meet the clean-tree gate. Use the existing operator session and budget name. The approval and record conventions, application artifact revision and Plan D remain in force.

After review and separate authorization to publish, run from the clean REV5 checkout with `D_PLAN` and `D_SHA` set to the original approved saved plan and its recorded checksum.

```bash
REV5_ROOT="$HOME/Desktop/CS 441/Project/ScholarChain"
TOOL_ROOT="$HOME/.codex/worktrees/rev5-publish-verifier/ScholarChain"
REV5=314d06450d6901efe6e79e4a7a51b5b9da0d1236
PACKAGE_SHA=5bffd03a0383d6b1370f589aa696f643fda23726ec248c71e0c4153c9c5a322a
export DOCKER_HOST="unix://$HOME/.docker/run/docker.sock"
cd "$REV5_ROOT"
bash "$TOOL_ROOT/scripts/deploy.sh" --env course --stage publish \
  --artifact-root "$REV5_ROOT" --artifact-revision "$REV5" \
  --plan "$D_PLAN" --plan-sha256 "$D_SHA" \
  --package-manifest "$REV5_ROOT/target/package-manifest.json" \
  --package-manifest-sha256 "$PACKAGE_SHA" --max-run-cost-usd 0.50
```

Require `already-published role=query`, three successful image-verification lines and a new `publish-314d06450…` record before handing off to the existing human-only Plan D apply gate. A missing or different query digest is a stop condition. No AWS writes, image rebuilds or Terraform actions are part of the repair verification.

## Focused verification

- `bash scripts/tests/deploy-verifier.sh` exited 0, 25 passed and 0 failed. The test runs the publisher with stub Docker, Git, Terraform and AWS commands. In the partial recovery case it verifies the existing query tag, records mock uploads to jobs and read only, and checks that the standard record is created in the artifact checkout.
- The suite covers manifest-shaped and config-shaped Docker IDs, a legacy descriptor, exact ECR manifest bytes, wrong config or manifest, index rejection, missing query, unreadable registry, dirty worktrees, wrong repo or revision, Git redirection, plan checksum/account/revision mismatches, and budget rejection.
- `bash -n` on `scripts/deploy.sh`, `scripts/lib.sh` and `scripts/tests/deploy-verifier.sh` and `git diff --check` exited 0. The original REV5 checkout and package checksum were verified. The test matrix does not exercise real registry uploads or reproduce the subsequent live staging, loader or activation.
