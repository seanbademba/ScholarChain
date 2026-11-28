# Independent review of DynamoDB fixture readiness

**APPROVE** for one suite-only rerun using the existing isolated launcher. The test owner modified only the opt-in integration suite. The reviewer confirmed all six fixture tables must individually report `ACTIVE`, and the state table must expose exactly one named `due` GSI with status `ACTIVE`. The gate runs before starting application roles. Polling uses a 10-second monotonic deadline, a delay of at most 100 milliseconds between rounds, and per-call and per-attempt timeouts bounded by two seconds and the remaining budget. A missing table can be retried within that bound. Missing, unreported or non-active indexes cannot pass. Failures show fixture aliases, statuses, attempt count and elapsed time. HTTP assertions, production modules, transport, TLS, STS and credential isolation were unchanged.

```
c944b7d7a29cc42a388daa33e21b4522af74acbc6d8efba05cd0988f3f1ee19c  tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala
cf9832989406ad18c26a41c95d42270edb995fd18b99e8814ef348f426cfd0dc  experiments/aws-emulator/run.py
f7fb77b5f2b691dfaa179909afb84177dd6631f54ee33c1e64b9441a3fa26f3b  experiments/aws-emulator/relay.py
ef72396b785fdd9821ecad6570b6dc44c223049e51aa4f853165ff3815cd3ce4  experiments/aws-emulator/manifest.json
63c467f58b544af8742cf45ccd88bbb14d9e0743e26322ecc92e5420282e7733  experiments/aws-emulator/compatibility.py
```

The test owner verified the following on Java 17. It compiled the source and produced one expected opt-in skip, zero failures and zero errors. Exit 0.

```bash
/usr/bin/env -u SCHOLARCHAIN_EMULATOR_RUN JAVA_HOME="$(/usr/libexec/java_home -v 17)" /opt/homebrew/bin/sbt -batch 'tests/Test/scalafmtOnly integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala' 'tests/testOnly *ScholarChainEmulatorSuite'
```

The reviewer approved only the bounded emulator experiment before seeing its result. Final repository approval requires a fresh test marker because the Scala source changed. The authorized experiment command is:

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```
