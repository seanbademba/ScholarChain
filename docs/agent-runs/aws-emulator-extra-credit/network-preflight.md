# Network-sandbox primitive preflight

On November 27, 2026 an orchestrator-only probe ran without an emulator server. This checked the host mechanism separately from the independent review of its integration.

```bash
/usr/bin/sandbox-exec -p '(version 1) (allow default) (deny network*) (allow network-outbound (remote ip "localhost:*")) (allow network-bind (local ip "localhost:*")) (allow network-inbound (local ip "localhost:*"))' /opt/homebrew/bin/python3 - <<'PY'
import errno
import socket
with socket.socket() as listener:
    listener.bind(("127.0.0.1", 0))
    listener.listen(1)
    with socket.create_connection(listener.getsockname(), timeout=2):
        connection, _ = listener.accept()
        connection.close()
print("Loopback TCP bind/connect: allowed")
with socket.socket() as probe:
    probe.settimeout(1)
    try:
        probe.connect(("192.0.2.1", 1))
    except PermissionError as error:
        assert error.errno in (errno.EPERM, errno.EACCES)
        print("Nonloopback TEST-NET TCP connect: denied by sandbox")
    else:
        raise AssertionError("Nonloopback TCP connect unexpectedly allowed")
PY
```

Exit 0. Exact output:

```text
Loopback TCP bind/connect: allowed
Nonloopback TEST-NET TCP connect: denied by sandbox
```

The first policy spelling used `127.0.0.1:*` in the Seatbelt rule and failed with exit 65, `host must be * or localhost in network address`. Seatbelt's `localhost:*` grammar succeeded. The endpoint in the caller remains the numeric URL `https://127.0.0.1:9297`.
