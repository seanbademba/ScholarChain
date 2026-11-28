# Independent review of the Experiment 2 launch repair

**APPROVE** for one suite-only rerun.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode suite
```

```
cf9832989406ad18c26a41c95d42270edb995fd18b99e8814ef348f426cfd0dc  experiments/aws-emulator/run.py
f7fb77b5f2b691dfaa179909afb84177dd6631f54ee33c1e64b9441a3fa26f3b  experiments/aws-emulator/relay.py
63c467f58b544af8742cf45ccd88bbb14d9e0743e26322ecc92e5420282e7733  experiments/aws-emulator/compatibility.py
ef72396b785fdd9821ecad6570b6dc44c223049e51aa4f853165ff3815cd3ce4  experiments/aws-emulator/manifest.json
fa75a9f604628c4c8406a09050ab37fe5dc44752c1996b096bb557165e8a3813  tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala
```

The independent reviewer verified that the executable change is confined to adding `-Dsbt.server.forcestart=true` to the test subprocess. Pinned sbt 1.13.1 handles the failed optional boot socket by continuing without that socket. Automatic sbt server startup remains disabled, and the network sandbox still denies Unix sockets and non-loopback traffic. The reviewed network-none container, TLS relay, process-local trust, generated credentials and signed STS gate remain in force. [Pinned source](https://github.com/sbt/sbt/blob/v1.13.1/main/src/main/scala/sbt/Main.scala#L138-L161)

Under the same Seatbelt profile and per-process option, the harmless sbt setting probe loaded the project and returned `Test / fork = false` in 2.657 seconds with exit 0. It started no emulator or opt-in tests. The reviewer noted that the flag also tolerates a concurrent boot failure. The authorized rerun uses the isolated worktree and a single launcher. The repository command guard accepted the suite-only launch as experiment-engineer. [Diagnostic transcript](../../../experiments/aws-emulator/diagnostics/03-sbt-boot-socket/sbt-show.log)
