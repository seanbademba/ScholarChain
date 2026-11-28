# ScholarChain AWS Emulator demonstration

**Seven-minute recording script · November 28, 2026**

Use the archived artifacts for the recording. They contain the actual shell and test outputs. The demonstrated system is the local AWS Emulator. Keep only sanitized evidence open on screen. The [written report](bonus-report.md) contains the full service table, methods and reproducibility notes.

## 0:00–0:45 — Question and result

**Screen** Show the project name, isolated bonus branch and two experiment titles. Put the passing MUnit summary and matrix counts side by side.

**Narration** “This is ScholarChain running against the official AWS Emulator. I wanted to answer two questions. Which AWS APIs can I test locally with our own fixtures, and can the application complete a real request using emulator-backed persistence? The first experiment tested six services across seven rows, and six rows passed. The second ran one integration test through ScholarChain's actual HTTP roles. It passed all five application checks. I'll show the boundaries of those results, how I reproduced a timeout, and the evidence the service actually returned.”

## 0:45–1:40 — Pin and isolate the emulator

**Screen** Show [the signed package and image digest](setup/SETUP.md), [the network configuration](../../../experiments/aws-emulator/results/a4247ad4ca6f/container.json), and [signed local STS](../../../experiments/aws-emulator/results/a4247ad4ca6f/sts.json).

**Narration** “I used release 1.0.665 for Linux ARM64 on Docker Desktop. Before starting the emulator, I verified the package signature and recorded the resulting image digest. Docker ran the container with networking disabled and without published ports. The host relayed the encrypted bytes over its local Docker socket, and the clients could only connect to loopback. TLS and signature authentication stayed enabled and telemetry stayed off. The local process used a certificate and credentials generated for that run. The Java trust store was scoped to the test process. Before any service operations, the runner verified the emulator's all-zero account and exact principal using signed STS. It also checked that an intentionally invalid key was rejected.”

## 1:40–2:55 — Experiment 1 compatibility

**Screen** Show the accepted [result table](../../../experiments/aws-emulator/results/0cb04da1ce8d/matrix.json). Highlight the S3, DynamoDB and vector rows, then the Neptune route and Bedrock error.

**Narration** “Each compatibility probe had a concrete assertion. S3 rejected a conditional replay and returned the original bytes and SHA-256. DynamoDB rejected a competing write, preserved the first value and returned two due jobs in order from a sparse index. In SQS, I received the same payload and confirmed that it did not reappear after deletion and the visibility interval. S3 Vectors returned just the allowed three-dimensional fixture under a metadata filter. The Neptune control plane described the created cluster and writer. The parameterized graph write and read succeeded on the emulator's primary endpoint. The advertised cluster port was outside the test's allowed range, so I left that cluster endpoint unverified. Bedrock returned a service error explaining that no model runs in this emulator. I recorded that as a mismatch against the requested embedding response. The run produced no embedding.”

## 2:55–4:05 — Diagnose the readiness timeout

**Screen** Show the [previous readiness failure](dynamodb-readiness-rerun.md) and the three cold versus repeat rows in the [latency diagnostic](../../../experiments/aws-emulator/diagnostics/04-dynamodb-describe-latency/README.md), then the [reviewed change](dynamodb-latency-review.md).

**Narration** “The first application attempt submitted a write without checking whether its fixture table had moved from creating to active. I added an explicit readiness gate for all six tables and the due index. Its first request reached the Java client's two-second limit before a response arrived. To distinguish startup delay from a connection-reuse problem, I tested one freshly created indexed table per client configuration. The first describe took about three seconds in separate CLI processes, in fresh Python TLS connections and on one reused TLS connection. The repeated requests were faster, and the relay recorded no errors in that comparison. I adjusted only the readiness request timeouts, leaving the total ten-second deadline and the application's own timeouts in place. The application still could not start until every required resource reported active.”

## 4:05–5:48 — Experiment 2 application proof

**Screen** Show the actual Query, Jobs and Read role wiring in [the suite](../../../tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala). In the [raw integration log](../../../experiments/aws-emulator/results/a4247ad4ca6f/integration.log), jump to lines beginning with `emulator-app` and the final test summary.

**Narration** “Here the ScholarChain HTTP roles and collaboration workflow are the actual application code. The actual state and operational stores use the Java SDK against emulator DynamoDB. The graph, snapshot and synthesis inputs are deterministic fixtures. In the successful run, the state table and index reported active at 2.933 seconds. All six tables and the index were verified active at exactly three seconds in the recorded timing. Only then did the application start serving requests.

“The first submission and its replay returned HTTP 202. The replay reused the same job ID and Location. I kept the key and changed the request, and the API returned 409. The Jobs role then finished one bounded job. Its result returned 200, the job state was succeeded, and the result contained claims. I read the saved evidence, stopped the Read role and built a fresh Read role and DynamoDB client. The result was still 200 and the evidence matched. With the bearer omitted the same evidence request returned 401. The focused sbt process exited zero in 8.34 seconds, with one MUnit pass and no failures or errors.”

## 5:48–7:00 — Reproduction, cleanup and limits

**Screen** Show [the reproduction commands](bonus-report.md#4-reproduction-cleanup-and-limitations), [cleanup](../../../experiments/aws-emulator/results/a4247ad4ca6f/cleanup.json), and the limits in the written report.

**Narration** “The isolated branch records both commands, their source commits, sanitized output and independent review. The service matrix and application run are separate. The teardown confirms that the relay, container and generated credentials were removed. The passing application run recorded four transport errors across seven connections. Their cause remains undetermined, and all five assertions completed.

“These results cover one bounded local run with synthetic data. The persistence demonstration spans a Read role restart while the emulator stays running. A fresh emulator would require recreating the fixtures. The work does not establish live AWS deployment, real model inference, graph cluster reachability, or the required live vector-ingestion scale. It shows that ScholarChain can exercise the selected service contracts and verify its job, idempotency, evidence and authorization behavior against the official local emulator.”
