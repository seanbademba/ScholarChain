# Model proxy local integration

November 30, 2026 (CST). Main baseline `78a94227f596324de96a9885e0db26a2d93031df`, with the approved Lambda files manually imported and the fallback integration uncommitted. The nine imported files matched the independently approved isolated copy byte for byte. The human designated `lambdas/model-proxy/**` as human/Codex-maintained for this submission. This records the submission-specific ownership exception under the human's temporary integration handover. The constitution, ownership hooks and agent rules remain as ratified.

## Verification

| Check | Result |
| --- | --- |
| `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s lambdas/model-proxy/tests` with an empty inherited environment and explicit PATH | Exit 0, 23 passing tests |
| Isolated invocation of `model_proxy_tests` from `scripts/check.sh`, with the repository root as working directory | Python 3.15.2 exited 0 with 23 passing tests via unittest. System Python 3.9.6 exited 1 with the required upgrade diagnostic. The 3.11 minimum was already implemented. |
| `bash -n` on each of `scripts/check.sh`, `scripts/package.sh` and `lambdas/model-proxy/build.sh` | Exit 0 each |
| `bash scripts/package.sh --env local --platform linux/amd64 --allow-dirty` with AWS configuration and credentials disabled | Exit 0. Assembled four JARs, built and inspected the local linux/amd64 service image, built the Lambda archive and populated `modelProxy` in the package manifest. The image tag is `local`. |
| `bash lambdas/model-proxy/build.sh <new-zip>` and `cmp target/model-proxy/scholarchain-model-proxy.zip <new-zip>` | Exit 0 each. The independently rebuilt ZIP matched the package-script output byte for byte. |
| `shasum -a 256 -c target/package-manifest.sha256` | Exit 0. All four JARs and the Lambda ZIP verified. Independent inspection also matched the ZIP byte count, hex digest and Base64 digest to the JSON manifest, verified CRCs, sorted unique entries, fixed timestamps and bundled handler source, and confirmed the two native ELF libraries are AArch64. |
| Real bundled SDK in CPython 3.12.16/Linux AArch64, Docker `--network none` | Exit 0. All 16 official PyPI wheel hashes and versions matched the lock, and all 16 bundled distributions were in Anthropic's resolved dependency closure. Imported the native jiter and pydantic-core extensions from the actual ZIP. Anthropic 2.14.0 accepted the actual httpx2 2.16.2 client with retries set to zero. A separate in-memory HTTP exchange exercised the same SDK serializer and the proxy response parser, including the fixed Messages URL and low-effort option. Its response was a fixture. |
| `terraform test -filter=tests/model_proxy.tftest.hcl -no-color` in a backend-free scratch copy using cached AWS provider 6.74.0 and a mock provider | Exit 0, 11 passed. The test reads the actual course tfvars and asserts that both proxy functions plan with `-1`. The `0` negative case is rejected. The first sandboxed invocation could not start the provider handshake. Running with approved local process communication resolved it. |

To reproduce the SDK construction after packaging, run the following from the repository root with the public Python Docker Official Image already cached. The image used for the verification was pinned by digest.

```bash
docker run --rm --pull never --network none --read-only --tmpfs /tmp:rw,exec \
  --platform linux/arm64 -i \
  --mount "type=bind,src=$PWD/target/model-proxy,dst=/input,readonly" \
  docker.io/library/python@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 \
  python -B - <<'PYTHON'
import platform
import sys
import tempfile
from zipfile import ZipFile

assert sys.version_info[:2] == (3, 12) and platform.machine() == "aarch64"
with tempfile.TemporaryDirectory() as root:
    with ZipFile("/input/scholarchain-model-proxy.zip") as bundle:
        bundle.extractall(root)
    sys.path.insert(0, root)
    import anthropic
    import httpx2
    import jiter
    import pydantic_core
    from scholarchain_model_proxy.synthesize import BASE_URL

    with httpx2.Client(follow_redirects=False, trust_env=False) as transport:
        with anthropic.Anthropic(api_key="offline-test-only", base_url=BASE_URL,
                                max_retries=0, http_client=transport) as client:
            assert client.base_url.host == "api.anthropic.com"
            assert client.max_retries == 0 and callable(client.messages.create)
            print(anthropic.__version__, httpx2.__version__)
PYTHON
```

## Package and contract v1.2

- Lambda bundle is 19,059,984 bytes, below the 50 MiB package-script threshold, with 3,598 entries. Both configured functions use Python 3.12/ARM64 and the same ZIP. Terraform computes `filebase64sha256` for its `source_code_hash`.
- SHA-256 for both builds is `8b422c27b82ac52c0bbbde786afa3bf5b6d36be5ec95efc45cc2ceb70ddf51e8`. The manifest's Base64 encoding of the digest is `i0IsJ7gqxSwLu954avo79bbTa+Xsle/EXMLOtw3fUeg=`.
- Pinned AWS provider 6.74.0 source shows that creation calls `PutFunctionConcurrency` only for nonnegative values. An update to `-1` takes the `DeleteFunctionConcurrency` branch. With no reservation AWS uses the shared pool. A configured reservation of zero throttles the function. [Provider creation](https://github.com/hashicorp/terraform-provider-aws/blob/v6.74.0/internal/service/lambda/function.go#L771-L782) · [Provider update](https://github.com/hashicorp/terraform-provider-aws/blob/v6.74.0/internal/service/lambda/function.go#L1053-L1074) · [AWS concurrency documentation](https://docs.aws.amazon.com/lambda/latest/dg/configuration-concurrency.html)
- Deployment review still needs the clean revision's packaging run without `--allow-dirty`, then comparison of both planned Lambda code hashes with `modelProxy.sha256Base64`. Deployed Lambda behavior, provider responses, and live concurrency remain unverified. The contract's Voyage overage caveat remains in force for the human's spend authorization.
- The isolated implementation received an independent **APPROVE** for its offline scope. The combined integration is ready for Claude's independent review and the human's commit decision. Focused checks were run for this handover. AWS, Terraform apply, live inference, purchases, commits and pushes were outside its scope.
