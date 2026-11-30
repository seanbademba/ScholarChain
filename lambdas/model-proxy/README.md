# ScholarChain model proxy

Two private-invocation Lambda handlers adapt the fixed Voyage embedding and Anthropic Messages endpoints to ScholarChain's v1 wire protocol. The [Phase 14 contract and v1.1 amendment](../../docs/agent-runs/phase-14/model-proxy-contract.md) live in Claude's main checkout until the orchestrator commits them.

- `scholarchain_model_proxy.embed.handler` requires `ALLOWED_MODEL=voyage-4-lite`, `ALLOWED_DIMENSION=256` and the function's `PROVIDER_SECRET_ARN`.
- `scholarchain_model_proxy.synthesize.handler` requires `ALLOWED_MODEL=claude-haiku-5-5` and its distinct `PROVIDER_SECRET_ARN`. The invocation makes one Messages attempt with low effort. The application owns any re-ask under v1.1.
- The handler fetches a raw Secrets Manager SecretString through the Lambda runtime's boto3 and caches it by ARN in the warm container. Deploy a fresh execution environment when rotating a key. Vendor endpoints are fixed, redirects and environment proxies are disabled, and no key or message body is written to handler logs.

## Offline verification and bundle

Run from the repository root. The tests use stub clients and refuse socket connections. The builder fetches only hash-pinned PyPI wheels and can use any host with Python 3.11 or later and a compatible pip. The bundle targets **Python 3.12 / Linux ARM64**.

```bash
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s lambdas/model-proxy/tests
bundle_dir=$(mktemp -d)
bash lambdas/model-proxy/build.sh "$bundle_dir/proxy-a.zip"
bash lambdas/model-proxy/build.sh "$bundle_dir/proxy-b.zip"
cmp "$bundle_dir/proxy-a.zip" "$bundle_dir/proxy-b.zip"
shasum -a 256 "$bundle_dir/proxy-a.zip" "$bundle_dir/proxy-b.zip"
```

The output path must be new. The zip has sorted entries, a fixed 1980-01-01 timestamp and fixed permissions, and excludes bytecode, unused console scripts and installer-generated metadata. The staged bundle still includes wheel metadata and native aarch64 dependencies. The builder leaves boto3 to the Lambda runtime and packages only code and pinned dependencies.

## Dependency provenance

`anthropic==2.14.0` was the current release returned by [official PyPI metadata](https://pypi.org/pypi/anthropic/2.14.0/json) on November 29, 2026 (America/Chicago). The locked transitive versions and SHA-256 digests are those of the exact wheels obtained through the official PyPI index using `--only-binary=:all: --platform manylinux2014_aarch64 --python-version 3.12 --implementation cp --abi cp312`. The SDK uses `httpx2`. Both handlers are bundled in the same zip.

## Integration

Copy only this directory into the main checkout after the independent review and human authorization. The existing `scripts/package.sh` discovers `lambdas/model-proxy/build.sh` and adds the resulting archive and its digest to the package manifest. Use the same archive for both Terraform functions. Provisioning, key initialization and live verification require separate authorization.
