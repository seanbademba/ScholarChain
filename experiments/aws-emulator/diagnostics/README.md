# Docker transport diagnosis

The first bounded run stopped before STS when a private Docker internal network suppressed effective host-port publication. The diagnosis established that the container had a ready TLS listener and no default route. Docker's requested binding appeared in HostConfig only. NetworkSettings.Ports had an empty mapping and the host socket returned connection refused. [Recorded diagnostic](01-internal-network-publication/diagnosis.txt)

If replaying the bounded diagnosis, place an exact copy of the script into a new temporary directory before running it so its generated Docker config and credentials never enter the worktree. The script exercises the pinned image's local TCP listener and certificate-checked health route only.

```bash
diagnostic=$(mktemp -d /private/tmp/sc-emulator-transport.XXXXXX)
cp experiments/aws-emulator/diagnostics/01-internal-network-publication/inspect-local.sh "$diagnostic/"
/bin/bash "$diagnostic/inspect-local.sh"
```

The repaired path runs Docker with no network and publishes no Docker ports. A bounded host relay binds only the five fixed loopback TCP ports. It transports TLS bytes unchanged to the corresponding in-container loopback listener using local Docker exec. Only the isolated runtime directory is mounted. The AWS clients remain separately restricted to loopback. The following transport-only check stops after validating HTTPS health against the generated certificate and includes cleanup evidence. No STS or service probe runs in this mode.

```bash
/opt/homebrew/bin/python3 -B experiments/aws-emulator/run.py --env emulator --mode transport
```

The transport diagnostic ran from the in-progress worktree based on the commit shown in run.json. The exact pre-commit launcher and relay file hashes are recorded separately. [Recorded TLS diagnostic](02-network-none-tls/health.txt)
