# Final authorized Experiment 2 rerun

**Status: BLOCKED-ON.** The sbt launch repair worked. The suite reached the real ScholarChain query role and failed on its first application request because the emulator rejected a DynamoDB state write.

## Reproduction and scope

The experiment owner ran the independently approved command once on `codex/aws-emulator-extra-credit` at commit `80dad013a5a7b18fdd8d46a88901043fff3c8f80`.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

Run `ef79c775735f` began November 28, 2026 at 00:51:05 CST and cleanup ended at 00:51:13 CST. It used AWS Emulator 1.0.665 Linux ARM64, the pinned local image, the reviewed network-none container, the loopback TLS relay and the unchanged Seatbelt profile. TLS health passed. Signed STS returned the exact local emulator principal in account `000000000000` before DynamoDB operations, and STS rejected the invalid key. The test subprocess used its own PKCS12 trust store and isolated generated credentials. The session-only sbt option let sbt proceed after the optional boot socket was denied. The compatibility matrix was not rerun. [Launch review](sbt-boot-repair-review.md) · [Accepted matrix](connectivity-rerun.md)

## Actual application and emulator outcomes

| Checkpoint | Observation |
| --- | --- |
| sbt startup | The project loaded and the opt-in MUnit suite executed. The focused process exited 1 in 5.324 seconds. MUnit recorded 0 passed, 1 failed, 0 errors. |
| DynamoDB fixture setup | The Java SDK created one service-state table and five operational tables. All six initial responses reported `CREATING`. The state table's `due` GSI also reported `CREATING`. |
| First job submission | The bearer-authenticated `POST /v1/query` reached the query role and attempted the actual state-store conditional `PutItem` on that same table. DynamoDB returned HTTP 400 with `ResourceNotFoundException`. The API returned HTTP 502 and the assertion expected 202. |
| Idempotency and lifecycle | The test stopped at the first 502. No accepted job, replay, conflicting-key 409, or job completion was observed. The queued state appeared in the attempted put payload only. |
| Persistence and authorization | Evidence retrieval across a read-role restart and rejection of a request without a bearer were not reached. |

The fixture proceeds from `CreateTable` to serving requests without checking `ACTIVE`. The rejected write and the earlier `CREATING` response for the same table make table readiness the indicated fixture blocker. This run did not observe a subsequent status transition or test a waiter. The graph and synthesis components were fixtures. The HTTP role and attempted Java SDK DynamoDB write exercised real ScholarChain code against the emulator. No live AWS behavior was verified. [Suite](../../../tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala) · [Sanitized run evidence](../../../experiments/aws-emulator/results/ef79c775735f/)

## Cleanup and remaining gate

Cleanup verified removal of the relay, container and generated credentials. The relay recorded four connections and one transport error. The evidence does not link that error to the failed assertion, for which DynamoDB returned a structured response. The previous full check stands at 497 passes and 3 skips. This round changed only the launch path and evidence, so it did not repeat the full check.

The authorized suite attempt is complete. A future attempt would require separate authorization for the test owner to add and verify bounded table and GSI readiness before issuing HTTP requests. Report and demonstration material remain at a checkpoint because the application acceptance assertions have not passed.

## Independent result review

**APPROVE** for the sbt repair and captured evidence. **BLOCKED-ON** for Experiment 2. The reviewer cross-checked the archived request and response, the missing readiness check, the observed test count and cleanup. The reviewer found no proof of a production defect or measurement of the fixture table's exact status at write time. The archived text scan matched no credentials, signing parameters or private paths. The reviewer did not run the suite.
