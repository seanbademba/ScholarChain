# AWS Emulator extra-credit report and demonstration material

**Status: blocked at runtime preflight.** The verified setup and the attempted experiment are separate runs. This checkpoint supports reporting the installation and preflight findings. A rerun that reaches the API is required to present application or service compatibility results.

## Four-page report plan

1. **Purpose, setup and controls.** Test a bounded set of service contracts and one ScholarChain request flow. Identify ScholarChain baseline `e08b0b3`, experiment source `ee2f6ff`, official AWS Emulator 1.0.665 Linux ARM64, and local digest `sha256:0600483cea648f1bb2ec259146c034f78e5ef84f49be178562391a9f7165846c`. The earlier signed-RPM setup run verified loopback HTTPS, local signed STS, invalid-key rejection, telemetry off and Java 17 TLS 1.3. The reviewed experiment additionally required an isolated internal Docker network and a loopback-only host network sandbox. See [sanitized installation evidence](setup/SETUP.md).
2. **Experiment 1 method and result.** Use the [committed manifest](../../../experiments/aws-emulator/manifest.json) and the table below. Run `27bc108a46dc` stopped after 40 seconds in TLS health preflight. Docker reported an internal network and the required loopback port mapping. Host curl returned exit 7 with connection refused on `127.0.0.1:9297`. The run produced no STS identity or per-service timing. The root cause within Docker Desktop's forwarding or emulator startup was not isolated.
3. **Experiment 2 method and result.** The opt-in suite would start the actual ScholarChain query, jobs and read HTTP roles, run `CollaborationWorkflow`, and use the actual `AwsServiceStateStore` and `AwsOperationalStore` through the Java SDK against emulator DynamoDB. Graph data and synthesis come from fixtures. The five assertions cover same-job replay, HTTP 409 for a conflicting payload, one bounded job, equivalent evidence using a newly started read role and SDK client, and HTTP 401 without a bearer token. The suite compiled and was skipped with opt-in disabled. The enabled suite was never reached during this run. [Suite](../../../tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala)
4. **Reproducibility and limitations.** Preserve the exact command, [sanitized run artifacts](../../../experiments/aws-emulator/results/27bc108a46dc/), all cleanup checks, [focused and full check](focused-and-full-check.md), and [independent safety review](pre-execution-review.md). The full check observed 497 passes, three opt-in skips, zero failures and zero errors. Container, generated credentials and private network were removed. There is no evidence here for live AWS, Bedrock inference, or the course vector-ingestion gate.

| Service | Planned assertion | Observed |
| --- | --- | --- |
| S3 | Conditional put and rejected replay, original bytes and SHA-256 retained | Blocked before request |
| DynamoDB | Conditional claim conflict, consistent winning read and ordered sparse GSI | Blocked before request |
| SQS | Identical payload on receive, then no delivery after deletion and visibility expiry | Blocked before request |
| S3 Vectors | Exact filtered result and approximate cosine distance with two 3D fixtures | Blocked before request |
| Neptune control plane | Create and describe one synthetic cluster and writer | Blocked before request |
| Neptune data plane | Parameterized openCypher write and read on approved local TLS route | Blocked before request |
| Bedrock Runtime | Validate the shape of a bounded modeled Titan embedding response | Blocked before request |

## Seven-minute narrated demonstration storyboard

| Time | Screen and narration |
| --- | --- |
| 0:00–0:45 | Show the exact baseline and bonus branch. State the scope of the extra-credit work and the current checkpoint. |
| 0:45–1:50 | Show the official package version, checked signature and image digest, followed by the earlier setup run's HTTPS health, successful sandbox identity and invalid key rejection. |
| 1:50–2:55 | Show the exact manifest and execution command, TLS trust boundaries, internal bridge, loopback port bindings and no-real-AWS socket check. |
| 2:55–4:05 | Show this run's raw connection-refused error and date-stamped cleanup proof. Explain why STS gating stopped all six service probes. |
| 4:05–5:35 | Walk through the three role instances and their DynamoDB adapter wiring. Identify graph and synthesis fixtures. Show the five assertions in code as planned checks. |
| 5:35–6:20 | Show the standard check and clarify what the opt-in skip means. |
| 6:20–7:00 | State the current blocker and remaining work. If a separately authorized rerun succeeds, replace the blocked portion with captured matrix and integration results, and present the measured limitations. |

## Reproduction and next decision

The run used the already-installed image and the single command below in the isolated worktree. It exited 1 and left sanitized output.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode both
```

A candidate for a separately authorized retry would run the container with Docker networking disabled, bind the emulator to its own loopback, and forward raw TLS bytes from a fixed host-loopback listener through the local Docker Unix socket to that exact container. This preserves the host sandbox, emulator TLS and authentication, telemetry settings, STS verification and container egress isolation. This candidate has not been implemented, tested or reviewed.
