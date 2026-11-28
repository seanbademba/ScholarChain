# ScholarChain AWS Emulator setup verification

Verified locally on November 27, 2026 with Docker Desktop 29.9.3 (Linux ARM64 daemon), buildx 0.38.1, AWS CLI 2.42.4 and Amazon Corretto 17.0.21.1. The locally built image is `scholarchain/aws-emulator:1.0.665-arm64`. Its Docker image ID is `sha256:0600483cea648f1bb2ec259146c034f78e5ef84f49be178562391a9f7165846c`. The build log separately records the platform manifest, image configuration and pinned base digest. Nothing was published.

The executable reported release 1.0.665, commit `461e190cfbed2a60f922688bafee74a0fd88eec8`. The ARM64 RPM's SHA-256 is `790a1e98c892da6e959aaf69c64221a656e1ae14bb2567427396594bf05a1934`. The embedded RPM signatures and digests verified against the AWS publishing key after its primary fingerprint was checked against the AWS Linux guide. Package verification took place before starting the emulator server. The original build log records the base image's missing RPM signing key. The later verification imported the key into the RPM database of a disposable offline container. The downloaded detached signature was unused.

## Reproduce from this private directory

The Docker client configuration points to Docker Desktop's buildx plugin and carries no registry credentials. The Dockerfile pins the public Amazon Linux base by digest. The downloaded package and key are retained privately.

```bash
# Optional replacement downloads if the retained files are unavailable
url=https://downloads.aws.com/aws-emulator/packages/aws-emulator/LTS/aws-emulator-1.0.665-1-aarch64.rpm
curl --proto '=https' --proto-redir '=https' -fLsS -o build/emulator.rpm "$url"
curl --proto '=https' --proto-redir '=https' -fLsS -o build/aws-publishing.asc \
  https://downloads.aws.com/keys/gpg/current.asc

/bin/bash base.sh
/bin/bash verify-package.sh > evidence/package-verification.txt 2>&1
/bin/bash build.sh
/bin/bash smoke.sh
```

The smoke script requires a successful package-signature record. It starts one local container with only host port `127.0.0.1:9297` published, `--auth on`, `--telemetry off`, a 600-second idle timeout and a 2 GiB memory limit. The AWS CLI uses an empty inherited environment, this run's generated credentials and CA, and an explicit loopback endpoint. The Java health probe uses the generated trust store for that JVM only.

## Results

- Host port inspection showed only `127.0.0.1:9297`. The startup log confirms telemetry was disabled.
- The CA-verified HTTPS health probe returned HTTP 200 and `ok`.
- Signed STS returned the emulator account `000000000000` and ARN `arn:aws:iam::000000000000:user/emulator`.
- The intentionally invalid local key was rejected with `InvalidClientTokenId`.
- Java returned HTTP 200 and `ok` over TLS 1.3.
- The container stopped and was removed. Its generated credential file was gone.

The initial Docker socket request was denied under the ordinary shell sandbox. Scoped escalated access worked. Isolating the Docker client configuration initially hid buildx, so the local Docker Desktop plugin directory was added to the temporary configuration. The first package-key check assumed a different OpenPGP packet format and failed before signature verification. The first smoke script had already verified health and signed STS when it stopped because it expected a different rejection code. Both failures are recorded in the evidence directory. The corrected full smoke run exited zero.

This setup exercised only the emulator control health route and local STS. ScholarChain, the application service compatibility matrix and live AWS were outside this verification. The implementation worktree and experiments remain gated on the independently reviewed, human-ratified and committed environment guard plus explicit execution authorization.
