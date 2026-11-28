#!/usr/bin/env python3
"""Start one isolated official emulator and run explicitly selected local experiments."""
import argparse
import configparser
import datetime
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import uuid

from compatibility import run_matrix

PORT = 9297
LAST_PORT = 9301
ENDPOINT = f"https://127.0.0.1:{PORT}"
REGION = "us-east-1"
ACCOUNT = "000000000000"
ARN = f"arn:aws:iam::{ACCOUNT}:user/emulator"
IMAGE = "scholarchain/aws-emulator:1.0.665-arm64"
IMAGE_ID = "sha256:0600483cea648f1bb2ec259146c034f78e5ef84f49be178562391a9f7165846c"
VERSION_LINES = ("Version: 1.0.665", "Commit: 461e190cfbed2a60f922688bafee74a0fd88eec8")
BASELINE = "e08b0b30f6f89d19b44422e3d619702605c13841"
REPO = Path(__file__).resolve().parents[2]
PATH = "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin"
NETWORK_POLICY = """(version 1)
(allow default)
(deny network*)
(allow network-outbound (remote ip "localhost:*"))
(allow network-inbound (local ip "localhost:*"))
(allow network-bind (local ip "localhost:*"))
"""
# Positive and negative probes use only reserved loopback and a Unix socket. They
# never send traffic to an external address, even if the policy fails open.
SOCKET_PROBE = """
import errno
import socket
import sys
with socket.socket() as listener, socket.socket() as client:
    listener.bind(("127.0.0.1", 0))
    listener.listen()
    client.settimeout(2)
    client.connect(listener.getsockname())
    with listener.accept()[0] as connection:
        connection.sendall(b"x")
        if client.recv(1) != b"x":
            raise SystemExit("loopback round-trip failed")
for family, address in [(socket.AF_INET, ("127.0.0.2", 9)),
                        (socket.AF_UNIX, sys.argv[1])]:
    with socket.socket(family) as blocked:
        try:
            blocked.connect(address)
        except OSError as error:
            if error.errno not in (errno.EPERM, errno.EACCES):
                raise SystemExit(f"expected a seatbelt denial, got errno {error.errno}")
        else:
            raise SystemExit("seatbelt unexpectedly allowed the negative probe")
print("Allowed localhost TCP round-trip; denied 127.0.0.2 and Unix-socket outbound.")
"""


def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")


def execute(args, env, timeout=12):
    return subprocess.run(args, env=env, stdin=subprocess.DEVNULL, capture_output=True,
                          text=True, errors="replace", timeout=timeout, cwd=REPO, check=False)


def check(result, name):
    if result.returncode:
        raise RuntimeError(f"{name} exited {result.returncode}: {result.stderr.strip()[:800]}")
    return result.stdout


def save(path, data):
    with path.open("x", encoding="utf-8") as handle:
        handle.write(data)


def save_json(path, data):
    save(path, json.dumps(data, indent=2, sort_keys=True) + "\n")


def run_suite(home, sandboxed, test_env, scratch, evidence, redact):
    java_home = check(execute(["/usr/libexec/java_home", "-v", "17"], {"PATH": PATH}), "JDK 17 lookup").strip()
    suite_env = {
        "PATH": PATH,
        "HOME": str(home),
        "JAVA_HOME": java_home,
        "SBT_OPTS": "-Dsbt.supershell=false -Dsbt.server.autostart=false",
        "JDK_JAVA_OPTIONS": (
            f"-Djavax.net.ssl.trustStore={scratch / 'truststore.p12'} "
            "-Djavax.net.ssl.trustStoreType=PKCS12 -Djava.net.preferIPv4Stack=true"
        ),
        "AWS_EC2_METADATA_DISABLED": "true",
        "AWS_CONFIG_FILE": "/dev/null",
        "AWS_SHARED_CREDENTIALS_FILE": "/dev/null",
        **test_env,
    }
    started = time.monotonic()
    with (evidence / "integration.log").open("x", encoding="utf-8") as stream:
        process = subprocess.Popen(
            sandboxed("/opt/homebrew/bin/sbt", "-batch", "tests/testOnly *ScholarChainEmulatorSuite"),
            cwd=REPO, env=suite_env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, errors="replace", start_new_session=True,
        )
        try:
            output, _ = process.communicate(timeout=300)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            output, _ = process.communicate()
            stream.write(redact(output))
            stream.write("\nIntegration process exceeded 300 seconds.\n")
            raise RuntimeError("integration process exceeded 300 seconds")
        except BaseException:
            os.killpg(process.pid, signal.SIGKILL)
            output, _ = process.communicate()
            stream.write(redact(output))
            raise
        stream.write(redact(output))
    save_json(evidence / "integration.json", {
        "elapsed_seconds": round(time.monotonic() - started, 3),
        "exit_code": process.returncode,
        "command": "sbt -batch 'tests/testOnly *ScholarChainEmulatorSuite'",
    })
    return process.returncode


def run(mode, evidence):
    home = Path.home()
    docker_socket = home / ".docker/run/docker.sock"
    if not docker_socket.is_socket():
        raise RuntimeError("Docker Desktop local Unix socket unavailable")

    run_id = uuid.uuid4().hex[:12]
    name = f"scholarchain-emulator-bonus-{run_id}"
    started = now()
    # Docker file sharing uses a matched container/host absolute path so AWS's
    # generated config points at the correct per-run certificate on both sides.
    with tempfile.TemporaryDirectory(prefix="scholarchain-emulator-run-", dir="/private/tmp") as tmp:
        scratch = Path(tmp)
        instance_home = scratch / "instance"
        docker_config = scratch / "docker-config"
        instance_home.mkdir(mode=0o700)
        docker_config.mkdir(mode=0o700)
        container_home = instance_home / ".aws/emulator"
        container_home.mkdir(mode=0o700, parents=True)
        runtime = container_home / str(PORT)
        sandbox_profile = scratch / "network.sb"
        sandbox_profile.write_text(NETWORK_POLICY, encoding="utf-8")

        def sandboxed(*args):
            return ["/usr/bin/sandbox-exec", "-f", str(sandbox_profile), *args]

        def docker(*args, timeout=15):
            return execute(
                ["/usr/local/bin/docker", "--config", str(docker_config),
                 "--host", f"unix://{docker_socket}", *args], {"PATH": PATH}, timeout,
            )

        commit = check(execute(["/usr/bin/git", "rev-parse", "HEAD"], {"PATH": PATH}), "experiment commit").strip()
        if not re.fullmatch(r"[0-9a-f]{40}", commit):
            raise RuntimeError("could not determine the experiment commit")
        metadata = {
            "baseline": BASELINE, "source_commit": commit, "mode": mode, "run_id": run_id, "started_utc": started,
            "image": IMAGE, "image_id": IMAGE_ID, "region": REGION, "data": "synthetic only",
            "endpoint": ENDPOINT, "memory_limit": "2 GiB, no swap", "idle_timeout_seconds": 600,
            "auth": "on", "telemetry": "off", "published_range": [PORT, LAST_PORT],
        }
        save_json(evidence / "run.json", metadata)
        save(evidence / "network-policy.sb", NETWORK_POLICY)
        base_env = {"PATH": PATH, "HOME": str(instance_home), "NO_PROXY": "127.0.0.1"}
        with socket.socket(socket.AF_UNIX) as deny_listener:
            deny_socket = scratch / "deny.sock"
            deny_listener.bind(str(deny_socket))
            deny_listener.listen()
            save(evidence / "network-probe.txt", check(
                execute(sandboxed(sys.executable, "-c", SOCKET_PROBE, str(deny_socket)), base_env),
                "seatbelt positive/negative socket probe",
            ))
        image_fields = check(docker("image", "inspect", "--format", "{{.Id}} {{.Os}} {{.Architecture}}", IMAGE),
                             "pinned image lookup").strip().split()
        if image_fields != [IMAGE_ID, "linux", "arm64"]:
            raise RuntimeError("local image does not match verified ARM64 image ID")
        version = check(docker("run", "--rm", "--pull", "never", "--network", "none",
                               IMAGE_ID, "--version"), "offline version lookup")
        if any(line not in version.splitlines() for line in VERSION_LINES):
            raise RuntimeError("emulator binary does not match verified pinned release")
        save(evidence / "version.txt", version)

        network_requested = False
        start_requested = False
        cleanup = {"container_removed": False, "generated_credentials_removed": False,
                   "private_network_removed": False}
        secrets = []

        def redact(value):
            for secret in secrets:
                value = value.replace(secret, "[REDACTED]")
            value = re.sub(r"\bEMULATOR[A-Z0-9]{12}\b", "[REDACTED]", value)
            value = re.sub(r"(?i)(authorization|x-amz-security-token):[^\r\n]*", r"\1:[REDACTED]", value)
            return value.replace(str(scratch), "<run-scratch>").replace(str(home), "<host-home>")

        try:
            network_requested = True
            check(docker("network", "create", "--internal", name), "internal Docker network")
            isolated = check(docker("network", "inspect", "--format", "{{.Internal}}", name),
                             "inspect internal Docker network").strip()
            if isolated != "true":
                raise RuntimeError("private Docker network did not enforce its internal flag")
            start_requested = True
            check(docker(
                "run", "--detach", "--rm", "--pull", "never", "--platform", "linux/arm64", "--name", name,
                "--network", name, "--user", f"{os.getuid()}:{os.getgid()}", "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges", "--memory", "2g", "--memory-swap", "2g",
                "--publish", f"127.0.0.1:{PORT}-{LAST_PORT}:{PORT}-{LAST_PORT}",
                "--env", f"HOME={instance_home}",
                "--env", f"EMULATOR_LISTENER_PORT_RANGE={PORT + 1}-{LAST_PORT}",
                "--mount", f"type=bind,source={instance_home},target={instance_home}",
                IMAGE_ID, "--port", str(PORT), "--auth", "on", "--telemetry", "off", "--idle-timeout", "600",
            ), "start isolated emulator")
            container_ports = json.loads(check(docker("inspect", "--format", "{{json .HostConfig.PortBindings}}", name),
                                                "inspect emulator port bindings"))
            expected_ports = {f"{port}/tcp": [{"HostIp": "127.0.0.1", "HostPort": str(port)}]
                              for port in range(PORT, LAST_PORT + 1)}
            if container_ports != expected_ports:
                raise RuntimeError("Docker host port bindings were not exclusively expected loopback")
            save_json(evidence / "port-bindings.json", container_ports)
            args = json.loads(check(docker("inspect", "--format", "{{json .Args}}", name),
                                    "inspect emulator startup arguments"))
            if args != ["--port", str(PORT), "--auth", "on", "--telemetry", "off", "--idle-timeout", "600"]:
                raise RuntimeError("emulator argument verification failed")
            save_json(evidence / "container.json", {"args": args, "docker_network_internal": isolated == "true"})

            deadline = time.monotonic() + 30
            health = None
            while time.monotonic() < deadline:
                if all((runtime / entry).is_file() for entry in ("ca.pem", "truststore.p12", "emulator_credentials")):
                    health = execute(sandboxed("/usr/bin/curl", "--noproxy", "*", "--silent", "--show-error",
                        "--fail", "--connect-timeout", "2", "--max-time", "3", "--cacert", str(runtime / "ca.pem"),
                        ENDPOINT + "/__admin/health"), base_env, timeout=5)
                    if health.returncode == 0 and health.stdout.strip() == "ok":
                        break
                time.sleep(0.25)
            else:
                detail = redact(health.stderr.strip()) if health else "emulator runtime files did not appear"
                raise RuntimeError(f"TLS health deadline: {detail}")
            save(evidence / "health.txt", health.stdout + "\n")
            shutil.copyfile(runtime / "truststore.p12", scratch / "truststore.p12")
            config = configparser.ConfigParser(interpolation=None)
            with (runtime / "emulator_credentials").open(encoding="utf-8") as handle:
                config.read_file(handle)
            access = config["default"]["aws_access_key_id"]
            secret = config["default"]["aws_secret_access_key"]
            secrets.extend([access, secret])
            if not re.fullmatch(r"EMULATOR[A-F0-9]{12}", access) or not re.fullmatch(r"[A-F0-9]{40}", secret):
                raise RuntimeError("generated credentials did not match the pinned release's format")

            # AWS CLI receives no old profile/config, proxies, providers or keys.
            cli_env = {
                **base_env, "AWS_CONFIG_FILE": "/dev/null", "AWS_SHARED_CREDENTIALS_FILE": "/dev/null",
                "AWS_ACCESS_KEY_ID": access, "AWS_SECRET_ACCESS_KEY": secret, "AWS_CA_BUNDLE": str(runtime / "ca.pem"),
                "AWS_REGION": REGION, "AWS_DEFAULT_REGION": REGION, "AWS_EC2_METADATA_DISABLED": "true",
                "AWS_DISABLE_HOST_PREFIX_INJECTION": "true", "AWS_PAGER": "", "AWS_MAX_ATTEMPTS": "1",
            }

            def aws(*args, endpoint=ENDPOINT, env=None, timeout=12):
                if endpoint not in {f"https://127.0.0.1:{port}" for port in range(PORT, LAST_PORT + 1)}:
                    raise RuntimeError("AWS CLI rejected a non-allowlisted endpoint")
                return execute(sandboxed("/opt/homebrew/bin/aws", "--endpoint-url", endpoint, "--region", REGION,
                    "--no-cli-pager", "--cli-connect-timeout", "3", "--cli-read-timeout", "8",
                    "--output", "json", *args), cli_env if env is None else env, timeout)

            identity = json.loads(check(aws("sts", "get-caller-identity"), "loopback signed emulator STS"))
            if identity.get("Account") != ACCOUNT or identity.get("Arn") != ARN:
                raise RuntimeError("STS identity did not match expected emulator account and ARN")
            negative = aws("sts", "get-caller-identity", env={
                **cli_env, "AWS_ACCESS_KEY_ID": "EXAMPLEINVALIDKEY001",
                "AWS_SECRET_ACCESS_KEY": "obviously-invalid-local-test-secret-only",
            })
            if not negative.returncode or not re.search(r"\((AccessDenied|InvalidClientTokenId)\)", negative.stderr):
                raise RuntimeError("invalid-key STS request did not produce the expected rejection")
            save_json(evidence / "sts.json", identity)
            save(evidence / "sts-negative.txt", redact(negative.stderr))
            print(f"Verified loopback STS {ARN}. Applying mode {mode}.", flush=True)

            matrix_exit = suite_exit = 0
            if mode in {"matrix", "both"}:
                matrix_exit = run_matrix(aws, evidence, scratch, run_id, redact)
            if mode in {"suite", "both"}:
                suite_exit = run_suite(home, sandboxed, {
                    "SCHOLARCHAIN_EMULATOR_RUN": "1", "SCHOLARCHAIN_EMULATOR_ENDPOINT": ENDPOINT,
                    "SCHOLARCHAIN_EMULATOR_STS_ARN": ARN, "SCHOLARCHAIN_EMULATOR_ACCESS_KEY_ID": access,
                    "SCHOLARCHAIN_EMULATOR_SECRET_ACCESS_KEY": secret,
                }, scratch, evidence, redact)
            return 0 if matrix_exit == 0 and suite_exit == 0 else 1
        except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
            save(evidence / "blocker.txt", f"{type(error).__name__}: {redact(str(error))}\n")
            print(f"BLOCKED: {redact(str(error))}", file=sys.stderr)
            return 1
        finally:
            cleanup_notes = []

            def try_docker(*command):
                try:
                    return docker(*command)
                except (OSError, subprocess.TimeoutExpired) as error:
                    cleanup_notes.append(f"{' '.join(command[:2])}: {type(error).__name__}")
                    return None

            def absent(*command):
                result = try_docker(*command)
                if result is None or result.returncode:
                    cleanup_notes.append(f"{' '.join(command[:2])}: could not verify absence")
                    return None
                return name not in result.stdout.splitlines()

            # Names are freshly generated and never reused. Attempts to create can
            # have side effects even if the Docker client receives an error/timeout.
            # Independently try each cleanup action and verify with a successful list.
            container_list = ("ps", "--all", "--filter", f"name={name}", "--format", "{{.Names}}")
            if start_requested:
                if absent(*container_list) is not True:
                    logs = try_docker("logs", name)
                    if logs is not None and not logs.returncode:
                        output = logs.stdout + logs.stderr
                        telemetry = any(re.search(r"telemetry.{0,30}(off|disabled)|not collecting telemetry", line, re.I)
                                        for line in output.splitlines())
                        save_json(evidence / "startup-log-summary.json", {"telemetry_off_seen": telemetry})
                    try_docker("stop", "--time", "8", name)
                cleanup["container_removed"] = absent(*container_list) is True
            else:
                cleanup["container_removed"] = True
            credentials_file = runtime / "emulator_credentials"
            try:
                credentials_file.unlink(missing_ok=True)
            except OSError as error:
                cleanup_notes.append(f"generated credentials: {type(error).__name__}")
            cleanup["generated_credentials_removed"] = not credentials_file.exists()
            network_list = ("network", "ls", "--filter", f"name={name}", "--format", "{{.Name}}")
            if network_requested:
                if absent(*network_list) is not True:
                    try_docker("network", "rm", name)
                cleanup["private_network_removed"] = absent(*network_list) is True
            else:
                cleanup["private_network_removed"] = True
            save_json(evidence / "cleanup.json", {**cleanup, "ended_utc": now(), "diagnostics": cleanup_notes})
            if not all(cleanup.values()):
                raise RuntimeError("cleanup verification failed")


def parse_args():
    # Reject duplicate selectors and options before argparse can take the last value.
    if len(sys.argv) != 5 or sys.argv[1:3] != ["--env", "emulator"] or sys.argv[3] != "--mode":
        raise SystemExit("usage: python3 experiments/aws-emulator/run.py --env emulator --mode {matrix,suite,both}")
    parser = argparse.ArgumentParser(allow_abbrev=False)
    parser.add_argument("--env", required=True, choices=["emulator"])
    parser.add_argument("--mode", required=True, choices=["matrix", "suite", "both"])
    return parser.parse_args()


def main():
    args = parse_args()
    os.umask(0o077)
    evidence = Path(tempfile.mkdtemp(prefix="scholarchain-emulator-evidence-", dir="/private/tmp"))
    print(f"Sanitized run evidence: {evidence}", flush=True)
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt()))
    try:
        return run(args.mode, evidence)
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        if not (evidence / "blocker.txt").exists():
            save(evidence / "blocker.txt", f"{type(error).__name__}: {error}\n")
        print(f"BLOCKED: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
