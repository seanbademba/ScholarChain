# Bounded rerun after the offline connectivity repair

The single authorized `--env emulator --mode both` rerun used the reviewed and committed launcher at `0db5d1c90172368b13ae899e278f35e000d6c7b5`. Run `0cb04da1ce8d` began at 04:37:44 UTC and cleanup ended at 04:38:03 UTC on November 28, 2026, approximately 19 seconds at the precision of the recorded timestamps. The runner exited 1 because the integration suite was blocked. [Raw artifacts](../../../experiments/aws-emulator/results/0cb04da1ce8d/)

## Connectivity and security

The default bridge worked during the original setup smoke. The first experiment's internal-only bridge retained the requested binding in Docker configuration but omitted effective publication, although the emulator was listening. The [targeted diagnosis](connectivity-diagnosis.md) records those observations. The [independently approved repair](connectivity-repair-review.md) used Docker `--network none` with no published ports and forwarded opaque TLS bytes through the local Docker socket. Both endpoints were bound to numeric IPv4 loopback.

The repaired path passed the host socket sandbox probe and CA-verified HTTPS health. Signed STS returned `arn:aws:iam::000000000000:user/emulator`, account `000000000000`, before service calls. An invalid key returned `InvalidClientTokenId`. Telemetry was off. Cleanup verified the container, generated credentials and relay were gone. The relay recorded 32 connections and zero transport errors. System Java trust was untouched.

## Experiment 1 results

| Probe | Status | Seconds | Observed |
| --- | --- | ---: | --- |
| S3 | Pass | 1.748 | Replay returned `PreconditionFailed`. The original 44 bytes and the expected SHA-256 were retained. |
| DynamoDB | Pass | 5.407 | The competing write returned `ConditionalCheckFailedException`. A consistent read retained the original value. The sparse GSI returned the two due jobs in order. |
| SQS | Pass | 4.711 | Received the original synthetic payload and ID. The message did not reappear after delete and visibility timeout. |
| S3 Vectors | Pass | 1.416 | The metadata filter returned only the allowed 3D fixture at cosine distance about 0.00611627. |
| Neptune control | Pass | 1.536 | The synthetic cluster and writer were describable. The advertised data port was 8182, outside the relay allowlist. |
| Neptune data | Pass, primary endpoint only | 0.622 | Parameterized openCypher create and read returned the same fixture through the primary emulator endpoint. Dedicated cluster connectivity remains unverified. |
| Bedrock Runtime | Mismatch | 0.301 | `ModelErrorException` explicitly stated that no model runs and that Titan embedding inference is unavailable. No embedding payload was returned. |

The six passing rows cover five services because Neptune has separate control- and data-plane rows. These are bounded emulator observations with synthetic inputs. Live AWS and the project's live vector-ingestion gate remain unverified. [Matrix and raw responses](../../../experiments/aws-emulator/results/0cb04da1ce8d/matrix.json)

## Experiment 2 result

**Blocked before test execution.** Under the unchanged Seatbelt policy, sbt's `BootServerSocket` failed to bind an AF_UNIX socket with `Operation not permitted`. The focused command exited 2 in 0.759 seconds. It executed no Scala assertions. Same-job replay, conflict HTTP 409, job completion, durable reads and missing-bearer rejection therefore remain unverified in the emulator. [Integration log](../../../experiments/aws-emulator/results/0cb04da1ce8d/integration.log)

The existing `sbt check` result of 497 passes and three opt-in skips remains the repository verification. This round changed neither application code nor the Scala test, and did not rerun the full check. The single authorized experiment rerun is exhausted. A subsequent run requires separate authorization for an independently reviewed sbt launch path that preserves the loopback-only policy.

For the report or demo, show the previous refusal beside the effective port map, the repaired TLS and STS evidence, the measured matrix results, and the sbt startup blocker. Describe the ScholarChain graph and synthesis as planned fixtures and the actual persistence assertions as unexecuted.

## Independent result review

**APPROVE** for the offline transport repair and Experiment 1 evidence. **BLOCKED-ON** for Experiment 2. The independent reviewer verified the frozen source and unchanged Scala hashes, exact run commit, local STS and invalid-key results, socket isolation and cleanup. The reviewer cross-checked matrix classifications and CLI exit codes against the raw per-service records, confirmed the Neptune route limitation, and verified the sbt error occurred before suite startup. The archived credential-pattern scan found no matches. The reviewer did not execute the experiments.
