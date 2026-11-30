# Work order for Codex: external model proxy Lambda functions (isolated)

Authorized by the human on 2026-11-29: local implementation and offline testing only.

## Ownership boundary (exclusive, no overlap)
- **You may create and edit only files under `lambdas/model-proxy/`.**
- No ScholarChain agent may write there. The repository's ownership hook denies the path to every agent.
- **Do not touch any other path.** That includes `modules/`, `infra/`, `scripts/`, `build.sbt`, `project/`, `.gitignore`, `docs/`, `README.md`, `.claude/`, `CLAUDE.md`, `tests/`, `experiments/` and `reports/`.
- If something outside your path needs changing, report it; do not change it.
- **Do not commit, push, merge or create branches on `main`.** Work in a separate git worktree or branch. The human reviews and commits, after an independent code-reviewer review.

## Hard prohibitions
- No AWS calls, Voyage calls or Anthropic calls, including free endpoints.
- No reading of real keys, `.env*`, `~/.aws` or Terraform state.
- No installing anything globally.
- Use network access only to download the pinned Python packages for the Lambda bundle, and only if the human allows it. Otherwise stop and report.

## Contract
Implement exactly `docs/agent-runs/phase-14/model-proxy-contract.md` (v1), which you may read but not edit. It defines:
- names and handlers;
- the request, response and error JSON;
- validation bounds;
- retries;
- logging;
- the fixed vendor hosts;
- the use of the official `anthropic` Python SDK with `output_config={"effort":"low"}` and no temperature.

## Deliverables (all under `lambdas/model-proxy/`)
1. `src/scholarchain_model_proxy/__init__.py`, `common.py`, `embed.py` and `synthesize.py`.
   - **`common.py`:**
     - strict JSON validation with no unknown fields;
     - the error envelope;
     - secret fetch via boto3 `secretsmanager.get_secret_value(SecretId=os.environ["PROVIDER_SECRET_ARN"])`, cached per container. boto3 comes from the runtime and is not vendored;
     - bounded retry with jitter, honouring `retry-after` up to 10 s, with a total under 45 s;
     - the structured log line;
     - redaction.
   - **`embed.py`:** Voyage `POST https://api.voyageai.com/v1/embeddings` using `urllib.request` from the standard library, with the host fixed as a constant. Validate the response count, dimension, finiteness and tokens.
   - **`synthesize.py`:** the `anthropic` SDK client with `max_retries=0` and a fixed base URL (the default). Concatenate only the `text` blocks. Map `stop_reason == "refusal"` to the error `refusal`. Cap the text at 40 KiB.
2. `requirements.lock`: `anthropic==<exact version>` plus its transitive dependencies, **hash-pinned** (`--require-hashes`). The wheels must be for `manylinux2014_aarch64` and CPython 3.12. Record where the version came from (PyPI page and date) in `README.md`.
3. `build.sh <output.zip>`:
   - `set -euo pipefail`;
   - `pip download` / `pip install --only-binary=:all: --platform manylinux2014_aarch64 --python-version 3.12 --target <tmp> --require-hashes -r requirements.lock`, plus `src/`;
   - a **deterministic zip**: sorted entries, fixed mtimes (for example `SOURCE_DATE_EPOCH`), no `__pycache__`;
   - print the sha256;
   - write only to the given output path and to `mktemp -d`.
4. `tests/` with `python3 -m unittest discover -s lambdas/model-proxy/tests`, **offline**. Stub the HTTP layer, the Anthropic client and the secrets client. Cover:
   - every validation rule, accepted and refused, including boundary values (64 texts, 16,384 B, 512 KiB, 4096 tokens, 32 KiB);
   - unknown fields;
   - a model or dimension mismatch;
   - Voyage success, with order preserved;
   - a count or dimension mismatch, NaN, 429 then success, 429 exhausted, 5xx, timeout, and other 4xx;
   - Anthropic success, `max_tokens`, `refusal`, a rate limit, and connection errors;
   - **the key never appears** in logs, errors or responses, checked by capturing the log output;
   - a missing or empty secret giving `config`;
   - the log line fields.
5. `README.md`: purpose, the contract link, how to build, test and verify the zip sha256, and the dependency provenance.

## Definition of done (report back to the human)
- The full file list.
- The exact test command, exit code and pass count.
- The `build.sh` output and sha256 from **two** runs, which must be identical. If pinned-package download was not permitted, say so.
- Any deviations from the contract, which need human sign-off, and anything needed outside `lambdas/model-proxy/`.
- No claims of live calls.
