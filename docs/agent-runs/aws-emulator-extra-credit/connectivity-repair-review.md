# Independent review of the targeted connectivity repair

**APPROVE** for one bounded rerun with the frozen launcher:

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode both
```

```
f236eb827b35aea6a64ccd064b7fb40ecd73433e51f7d3d95659dac015f434cf  experiments/aws-emulator/run.py
f7fb77b5f2b691dfaa179909afb84177dd6631f54ee33c1e64b9441a3fa26f3b  experiments/aws-emulator/relay.py
ef72396b785fdd9821ecad6570b6dc44c223049e51aa4f853165ff3815cd3ce4  experiments/aws-emulator/manifest.json
```

The independent reviewer verified the diagnosis and exact source hashes. The fixed loopback relay preserves opaque TLS using Docker exec without a TTY. The pinned emulator runs with `--network none`, a numeric loopback bind, no Docker port publication and one private scratch mount. The host relay accepts only numeric IPv4 loopback on ports 9297–9301 and bounds connections, buffers and time. CLI and JVM process isolation, emulator credentials, TLS trust, exact signed STS and invalid-key checks remain in force before service operations. The ratified command guard accepted the same command under the experiment-engineer role.

The reviewed TLS-only diagnostic returned `ok`, one relay connection and zero relay errors. Cleanup verified the relay, container and credentials were removed. The reviewer recorded a low residual risk that an unusual exception in relay cleanup or evidence writing may interrupt later cleanup. Abrupt host loss or SIGKILL also prevents guaranteed cleanup. The reviewer recorded no blocking findings for the one rerun. [Diagnosis](connectivity-diagnosis.md) · [Raw TLS check](../../../experiments/aws-emulator/diagnostics/02-network-none-tls/)
