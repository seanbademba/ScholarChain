# DescribeTable latency diagnosis and scoped repair

**Independent pre-run verdict: APPROVE** the exact suite-only command below. The reviewer verified that the unsuccessful two-second SDK limit was shorter than the measured first indexed describe, even on a reused TLS connection. The earlier accepted matrix independently recorded an indexed describe at 3.022 seconds. The new diagnostic measured first describes at 3.028 seconds via separate CLI calls, 3.007 seconds via a fresh Python TLS connection and 2.960 seconds via a reused Python TLS connection after six creates. All returned both resources `ACTIVE`. Repeat calls took 300, 125 and 5 ms respectively. The relay recorded no errors during these tests. The evidence supports a timeout mismatch. It does not locate the cause of the delay inside the emulator or establish a latency guarantee. [Reproducible diagnostic and raw results](../../../experiments/aws-emulator/diagnostics/04-dynamodb-describe-latency/README.md)

The test owner raised only the fixture `DescribeTable` limits to five seconds per attempt and six seconds per call, with both clipped to the remaining ten-second monotonic readiness budget. Application assertions, production requests and the readiness requirement remain unchanged. Targeted formatting, Scala compilation and the opt-in-disabled focused suite on Java 17 exited 0 with one expected skip and zero failures or errors.

The experiment owner preserved the explicit diagnostic mode. The reviewer verified the fixed loopback TLS destination, existing sandbox and signed emulator STS gate, bounded responses, plus the helper's generated-credential input check and STS identity requirement. The diagnostic evidence records the source hashes actually run, separate from the later helper hardening. The existing relay and acceptance matrix were untouched.

```
4af6ddfab0a9b4269f07e975660bec36475951b7aa92e4403f4f3d68e2c17f35  experiments/aws-emulator/run.py
0935431b59b7c6e144a85ffbd4d8d5e56c2e2094412c7bd4839904c6de669f83  experiments/aws-emulator/dynamodb_diagnostic.py
f7fb77b5f2b691dfaa179909afb84177dd6631f54ee33c1e64b9441a3fa26f3b  experiments/aws-emulator/relay.py
63c467f58b544af8742cf45ccd88bbb14d9e0743e26322ecc92e5420282e7733  experiments/aws-emulator/compatibility.py
b4006b56994167378a83e8bcc50115ceb8720a9e42508f7551a3080daa478e4e  tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala
```

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

The reviewer recorded no blocking findings for the measured repair. Final approval remains subject to suite results and the repository test marker.
