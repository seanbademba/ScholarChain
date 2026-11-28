# sbt boot socket diagnosis

The previous application attempt stopped before any tests when Seatbelt denied the sbt boot server's AF_UNIX bind. The pinned sbt 1.13.1 noninteractive startup path catches the resulting `ServerAlreadyBootingException`. With `sbt.server.forcestart=true`, it continues with neither a boot socket nor a startup error. `sbt.server.autostart=false` still disables automatic server startup. The repair changes only the test process's launch options. Seatbelt continues to deny the Unix socket. No global settings change. [Pinned sbt startup source](https://github.com/sbt/sbt/blob/v1.13.1/main/src/main/scala/sbt/Main.scala#L138-L161)

A harmless diagnostic invoked `sbt -batch 'show tests / Test / fork'` under the unchanged Seatbelt profile and a newly constructed environment. It confirmed that the project loads in sbt 1.13.1 and returned `false` for the fork setting. The emulator, STS, AWS CLI, and opt-in suite were never started for this diagnostic. The diagnostic ran from baseline `3ab6105c05a4cf27849bdd1d2b80a8fbaf66f752`. [Observed output](sbt-show.log)

Reproduce with cached sbt dependencies and JDK 17 from the bonus worktree:

```bash
/opt/homebrew/bin/python3 -B - <<'PY'
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, "experiments/aws-emulator")
from run import NETWORK_POLICY, PATH

java_home = subprocess.check_output(
    ["/usr/libexec/java_home", "-v", "17"], env={"PATH": PATH}, text=True
).strip()
env = {
    "PATH": PATH,
    "HOME": str(Path.home()),
    "JAVA_HOME": java_home,
    "SBT_OPTS": "-Dsbt.supershell=false -Dsbt.server.autostart=false -Dsbt.server.forcestart=true",
    "JDK_JAVA_OPTIONS": "-Djava.net.preferIPv4Stack=true",
    "AWS_CONFIG_FILE": "/dev/null",
    "AWS_SHARED_CREDENTIALS_FILE": "/dev/null",
    "AWS_EC2_METADATA_DISABLED": "true",
}
with tempfile.TemporaryDirectory(prefix="sc-sbt-diagnostic-", dir="/private/tmp") as tmp:
    profile = Path(tmp) / "network.sb"
    profile.write_text(NETWORK_POLICY)
    subprocess.run(
        ["/usr/bin/sandbox-exec", "-f", str(profile), "/opt/homebrew/bin/sbt",
         "-batch", "show tests / Test / fork"],
        env=env, stdin=subprocess.DEVNULL, timeout=60, check=True,
    )
PY
```
