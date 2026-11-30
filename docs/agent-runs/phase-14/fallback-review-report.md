# Fallback implementation: combined review (code-reviewer, summary)

2026-11-29. Read-only. The working tree was compared with HEAD 78a9422. Out of scope: `lambdas/model-proxy/**` (not yet delivered), the root `README.md` and `docs/**`.

## Verdict
**REQUEST_CHANGES.** The findings below need two targeted changes and one human decision.

**Test evidence:**
- Marker: `2026-11-30T04:26:20.532653Z tests=555`, newer than every changed source.
- Reported `sbt check`: exit 0, 555 tests.
- terraform test: 16/0. env-matrix: 412/0.

## Findings
| Sev | Location | Finding | Owner |
|---|---|---|---|
| MEDIUM | `modules/rag/.../ModelProxy.scala:86-98` | The Lambda client uses the default HTTP socket read timeout of 30 s (assumed from SDK defaults). A slow valid invoke (the proxy may take up to 45 s) becomes `Transient` and is retried while the first call is still running, which is duplicate vendor spend. Fix: set an explicit socket timeout of at least 65 s and add a test. | rag-engineer (routed); build-engineer if a dependency is needed |
| MEDIUM (human decision) | `ServiceMain.scala:179-236`, `identity.tf:102-106`, `model-proxy.tf:44-47` | The jobs role builds models but has no invoke grant, so async jobs fail closed (`Rejected`, no spend). Option (a): grant jobs invoke and amend the contract. Option (b): keep the contract, make jobs refuse Lambda providers at startup, or keep the jobs desired count at 0. The reviewer recommends (b) unless async jobs are needed. | human, then infra-engineer or service-engineer |
| LOW | `course.tfvars:14-18`, `model-proxy.tf:123-128` | Every course plan, including the foundation plan, fails until the Lambda zip exists. The runtime overlays must use `voyage-4-lite-256-v1`. | infra-engineer / human |
| LOW | reserved concurrency | This is checked only at apply. Check `UnreservedConcurrentExecutions` ≥ 104 before plan (a). | human |
| LOW | zip reproducibility | The zip must not be rebuilt between plan and apply. | infra-engineer |
| INFO | `scripts/check.sh:145-157` | It runs the Lambda tests once they exist. Review that code before running `check.sh`. | orchestrator |
| INFO | spend | Retries are bounded: at most 6 vendor attempts per loader batch, and synthesis at most 2 billed calls (the existing re-ask on an unparseable answer). | - |

## Targeted re-review: APPROVE (2026-11-29)
- **Timeout fix** (`ModelProxy.scala:100-123`): an Apache5 client with a 65 s socket timeout and a 10 s connection timeout, owned by the SDK. The test is at `ModelProxySuite.scala:429-452`. Marker `tests=556` (04:42:31Z), newer than the changed sources. **The MEDIUM finding is closed.**
- **v1.1 jobs grant** (`identity.tf:102-106`, `model-proxy.tf:45-50`, tests): this matches the amended contract. Jobs and query invoke on exact ARNs only, and the endpoint callers are query, jobs and loader.
- **LOW:** `apache5-client` reached the build only transitively. It has been routed to build-engineer for an explicit dependency.

## Passes
- **Contract conformance (rag side).**
- **IAM.**
  - Each Lambda role reads only its own secret.
  - Invoke grants use exact ARNs.
  - The endpoint policy is limited to the query and loader roles.
- **A1 closed.** PassRole covers only the two loader roles. There is an explicit Deny on GetSecretValue. The loader execution role has no secrets.
- **A2-A4 present.**
- **No key or account-ID material.**
- **Ownership consistent.**
- **Bedrock** stays the default and is unchanged.
