# Independent pre-execution review

**APPROVE** for the exact command:

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode both
```

The independent code-reviewer inspected the launcher, compatibility matrix, manifest, opt-in Scala suite and recorded host network probe. The reviewer did not run an experiment.

```
22dc65fb2e48dc511e8d16aa0475aaa39f44a9c04789788e4c50f9dd11792c8b  experiments/aws-emulator/run.py
0c01c35870341c0922ea104add9fc434f1ce5f6f4b2bd66d7fadad1e885cf4e3  experiments/aws-emulator/compatibility.py
64e24605fef0271ed881859ac92477d309304bc8c6024d15f01b57f8e5c6ed28  experiments/aws-emulator/manifest.json
fa75a9f604628c4c8406a09050ab37fe5dc44752c1996b096bb557165e8a3813  tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala
```

The reviewer confirmed empty CLI and JVM AWS profile files, process-specific PKCS12 trust, exact named cleanup with absence checks, and validated SQS URLs rebased to fixed local HTTPS. The launcher pins the installed ARM64 image and executable, verifies the private internal Docker network and numeric loopback port mappings, applies a local socket sandbox, and requires CA-verified health, exact signed emulator STS, and invalid-key rejection before either experiment. The reviewer recorded no blocking preflight findings and required the execution to stop if preflight failed. This verdict covered safety to execute. Observed compatibility and final test approval are separate.

The orchestrator ran the ratified `guard-dangerous.sh` with the exact Bash command in a synthetic experiment-engineer PreToolUse request. It exited 0 without output. The guard was never edited.

## Frozen revision

The initial SHA-256 check stopped before staging because the experiment owner had since added the Git source commit to run metadata and redacted the local SQS receipt handle in archived output. The code-reviewer independently inspected both changes and **renewed APPROVE** for the exact command above. The owner froze the harness before the second checksum check.

```
e12f93bfdcb5645fe88e7b64acfe89cbf27ceb149cf92049903da959c9cdfc2e  experiments/aws-emulator/run.py
63c467f58b544af8742cf45ccd88bbb14d9e0743e26322ecc92e5420282e7733  experiments/aws-emulator/compatibility.py
64e24605fef0271ed881859ac92477d309304bc8c6024d15f01b57f8e5c6ed28  experiments/aws-emulator/manifest.json
fa75a9f604628c4c8406a09050ab37fe5dc44752c1996b096bb557165e8a3813  tests/integration/io/scholarchain/services/ScholarChainEmulatorSuite.scala
```
