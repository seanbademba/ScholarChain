# AWS Emulator extra-credit work order

The human authorized a standalone bonus workstream on November 27, 2026 from ratified baseline `e08b0b30f6f89d19b44422e3d619702605c13841`, on `codex/aws-emulator-extra-credit`. The environment gate is approved and committed. Phase 13 and the active checkout are outside this workstream.

1. Reuse the locally verified AWS Emulator 1.0.665 Linux ARM64 image. Review the execution path independently before running either experiment.
2. Measure local S3, DynamoDB, SQS, S3 Vectors, Neptune and Bedrock API compatibility. Record assertions, observed outputs, timings and per-step results.
3. Run the opt-in ScholarChain integration suite. Require same-job replay, HTTP 409 on a conflicting idempotency key, completion of one bounded job, evidence readable after a read-role restart, and rejection of unauthorized access. Distinguish actual adapters from fixtures.
4. Require TLS and SigV4, telemetry off, loopback-only listeners and clients, generated emulator-only credentials, and an exact local STS identity before service operations. Prevent external AWS traffic. Scope certificate trust to the test process. Stop and remove the container and temporary credentials.
5. Preserve sanitized setup and experiment evidence and the independent review. Prepare material for the four-page report and seven-minute narrated demo. Commit to the isolated branch only.

No real AWS operations, paid inference, provisioning, spending, active-checkout edits or merge are authorized. Emulator results do not satisfy project live-AWS requirements.
