# ScholarChain on the official AWS Emulator

**AWS Emulator extra-credit report · November 28, 2026**

## 1. Purpose and setup

The experiments asked two questions. Which AWS API contracts can ScholarChain exercise locally, and can the actual application submit a job, finish it and retrieve its saved evidence through an emulator-backed persistence layer? The compatibility experiment passed six of seven probe rows across five of six services. The application experiment passed all five acceptance checks in one focused test.

The project baseline was `e08b0b30f6f89d19b44422e3d619702605c13841`. The work ran on the separate `codex/aws-emulator-extra-credit` branch. Docker Desktop on Apple Silicon used the official AWS Emulator 1.0.665 Linux ARM64 package. The setup verified the RPM signature using the AWS publishing key and built a pinned local image.

- **Image digest** `sha256:0600483cea648f1bb2ec259146c034f78e5ef84f49be178562391a9f7165846c`
- **Client tools** AWS CLI 2.42.4, Java 17, sbt 1.13.1, and AWS SDK for Java 2.55.6.
- **Scope** Synthetic input, one emulator container, 2 GiB memory ceiling, and local clients in `us-east-1`.

The offline Docker container used `--network none` and published no Docker ports. A bounded byte relay forwarded TLS unchanged from fixed IPv4 loopback ports to the emulator's loopback listener over the local Docker socket. A client process sandbox enforced loopback-only networking. Authentication remained enabled and telemetry was off. CLI and JVM clients used credentials generated for that run, a verified certificate, and process-specific configuration. The JVM used the emulator's PKCS12 trust store without changing system trust. Every successful experiment verified the exact signed emulator STS principal in account `000000000000` and rejected an invalid key before making service calls. The experiments used no AWS account resources or paid inference. [Installation and image verification](setup/SETUP.md) · [Transport diagnosis](connectivity-diagnosis.md) · [Guard and relay review](connectivity-repair-review.md)

## 2. Experiment 1 — AWS service compatibility

This experiment used fixed synthetic requests and validated response content or the expected error. Run `0cb04da1ce8d` exercised all seven rows. The recorded time for each row includes its local CLI invocations and any bounded observation interval.

| Probe | Result | Seconds | Observed outcome |
| --- | --- | ---: | --- |
| S3 | Pass | 1.748 | A conditional replay returned `PreconditionFailed`. The downloaded 44 bytes retained the expected SHA-256. |
| DynamoDB | Pass | 5.407 | A conflicting claim returned `ConditionalCheckFailedException`. A consistent read kept the original value, and the sparse GSI returned two due jobs in ascending order. |
| SQS | Pass | 4.711 | The same synthetic payload and message ID were received. After deletion and the visibility interval, the message did not reappear. |
| S3 Vectors | Pass | 1.416 | Two three-dimensional vectors were indexed. The metadata filter returned only the allowed vector, with cosine distance about 0.00611627. |
| Neptune control | Pass | 1.536 | A synthetic cluster and writer were created and described. The advertised data port 8182 was outside the allowed relay range. |
| Neptune data | Pass, primary endpoint only | 0.622 | Parameterized openCypher created and read the same fixture through the primary emulator API. The dedicated cluster endpoint was untested. |
| Bedrock Runtime | Mismatch | 0.301 | Titan `InvokeModel` returned `ModelErrorException`, stating that the emulator runs no model and serves no inference. It produced no embedding. |

The passing rows cover bounded API contracts. These data do not establish service parity, throughput, or cost on live AWS. The two synthetic vectors do not satisfy the course's live vector-ingestion gate. [Compatibility results and raw responses](../../../experiments/aws-emulator/results/0cb04da1ce8d/matrix.json)

## 3. Experiment 2 — ScholarChain integration

The opt-in suite started ScholarChain's real Query, Jobs and Read HTTP roles. The real `CollaborationWorkflow`, `AwsServiceStateStore` and `AwsOperationalStore` persisted job and evidence state through the Java SDK into emulator DynamoDB. The graph, snapshot and synthesis were deterministic fixtures. Six DynamoDB tables and the required `due` global secondary index had to report `ACTIVE` before a role could start.

Earlier attempts exposed several failure modes. An internal-only Docker bridge did not publish its requested ports. After the TLS relay repair, sbt's optional boot socket was blocked by the process sandbox. The isolated sbt launch was adjusted to continue after that denial. The suite then reached the application without checking table readiness and returned HTTP 502 when the state write failed. A later readiness check stopped at its first two-second timeout.

A separate diagnostic measured first `DescribeTable` operations at 2.960–3.028 seconds on fresh and reused TLS connections. Repeats took 5–300 ms, and the diagnostic relay recorded zero errors. The fixture description limits changed to five seconds per attempt and six seconds per call, both bounded by the existing ten-second budget. Production timeouts, service code, security checks and application assertions remained intact. [Diagnostic commands and timings](../../../experiments/aws-emulator/diagnostics/04-dynamodb-describe-latency/README.md) · [Suite source](../../../tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala)

Run `a4247ad4ca6f` created all six tables in 288 ms. The state table and index were observed active after 2.933 seconds. All tables and the index were verified active in 3.000 seconds across six describe calls.

| Check | Observed | Elapsed |
| --- | --- | ---: |
| Initial job submission and replay | HTTP 202 on submission and replay. Same job ID and Location on replay. | 25 ms for replay |
| Same key, changed request | HTTP 409 | 12 ms |
| Bounded job completion | HTTP 200, state `SUCCEEDED`, result contained claims | 348 ms |
| Evidence after restarting the Read role | HTTP 200, equivalent evidence through a fresh role and SDK client | 142 ms |
| Evidence request without a bearer | HTTP 401 | 2 ms |

One MUnit case passed with zero failures or errors. The case took 4.269 seconds, and the focused sbt process exited zero in 8.34 seconds. These are local observations from a single bounded run. [Raw integration log](../../../experiments/aws-emulator/results/a4247ad4ca6f/integration.log)

## 4. Reproduction, cleanup and limitations

The manifest, exact run commits and sanitized raw outputs are archived on the bonus branch. With Docker Desktop, the verified image, cached sbt dependencies and Java 17 available on the tested Apple Silicon setup, use these separate entry points from the isolated worktree:

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode matrix
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

The compatibility result was preserved from commit `0db5d1c`. The passing application run used commit `a9811a3`. The launcher's recorded cleanup confirms removal of the emulator container, relay and generated credentials after the application run. That run recorded seven relay connections and four unattributed transport errors. All application assertions passed, and the records do not establish the cause of the relay errors. [Manifest](../../../experiments/aws-emulator/manifest.json) · [Compatibility cleanup](../../../experiments/aws-emulator/results/0cb04da1ce8d/cleanup.json) · [Integration cleanup](../../../experiments/aws-emulator/results/a4247ad4ca6f/cleanup.json)

The persistence assertion covers the lifetime of a running emulator across a ScholarChain Read role restart. It does not cover persistence across an emulator restart, DynamoDB deployment, production traffic, or AWS networking. The graph and synthesis fixtures exclude Neptune and Bedrock from the application proof. The local Neptune and Bedrock boundaries remain those in Experiment 1. The recorded results provide reproducible evidence for local service compatibility, application job handling, idempotency, authorization and durable reads within the tested emulator session.
