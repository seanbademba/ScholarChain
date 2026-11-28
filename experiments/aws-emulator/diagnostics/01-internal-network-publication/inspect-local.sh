#!/bin/bash
set -euo pipefail
umask 077
diag="$(cd "$(dirname "$0")" && pwd -P)"
name="scholarchain-emulator-diag-$(basename "$diag" | awk -F. '{print $NF}')"
port=9297
image=sha256:0600483cea648f1bb2ec259146c034f78e5ef84f49be178562391a9f7165846c
export PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin
mkdir -p "$diag/docker-config" "$diag/instance/.aws/emulator"
docker_local() {
  /usr/bin/env -i PATH="$PATH" /usr/local/bin/docker --config "$diag/docker-config" --host "unix://$HOME/.docker/run/docker.sock" "$@"
}

cleanup() {
  local rc=$?
  trap - EXIT
  set +e
  docker_local stop --time 8 "$name" >/dev/null 2>&1
  docker_local network rm "$name" >/dev/null 2>&1
  local containers networks
  containers=$(docker_local ps --all --filter "name=$name" --format '{{.Names}}') || rc=1
  networks=$(docker_local network ls --filter "name=$name" --format '{{.Name}}') || rc=1
  if grep -qxF "$name" <<< "$containers" || grep -qxF "$name" <<< "$networks"; then rc=1; fi
  /bin/rm -f "$diag/instance/.aws/emulator/$port/emulator_credentials"
  if [ -e "$diag/instance/.aws/emulator/$port/emulator_credentials" ]; then rc=1; fi
  printf 'cleanup_exit=%s\n' "$rc"
  exit "$rc"
}

trap cleanup EXIT
printf 'docker_server='
docker_local version --format '{{.Server.Version}} {{.Server.Os}}/{{.Server.Arch}}'
printf 'diagnostic_setup=image=%s tcp_port=%s\n' "$image" "$port"
docker_local network create --internal "$name" >/dev/null
printf 'network_internal='
docker_local network inspect --format '{{.Internal}}' "$name"
docker_local run --detach --rm --pull never --platform linux/arm64 --name "$name" \
  --network "$name" --user "$(id -u):$(id -g)" --cap-drop ALL --security-opt no-new-privileges \
  --memory 2g --memory-swap 2g --publish "127.0.0.1:$port:$port" --env "HOME=$diag/instance" \
  --mount "type=bind,source=$diag/instance,target=$diag/instance" \
  "$image" --port "$port" --auth on --telemetry off --idle-timeout 60 >/dev/null
for attempt in $(seq 1 16); do
  if test -f "$diag/instance/.aws/emulator/$port/ca.pem"; then break; fi
  sleep 0.25
done
test -f "$diag/instance/.aws/emulator/$port/ca.pem"
printf 'host_binding_config='
docker_local inspect --format '{{json .HostConfig.PortBindings}}' "$name"
printf 'effective_port_map='
docker_local inspect --format '{{json .NetworkSettings.Ports}}' "$name"
printf 'docker_port='
docker_local port "$name" "$port/tcp" || true
printf 'container_command='
docker_local inspect --format '{{json .Args}}' "$name"
docker_local logs "$name" 2>&1 | jq -Rrc '
  (fromjson? // empty) | .. | objects
  | select(.message? == "emulator server information")
  | {message, endpoint_url, health_check_url}
'
docker_local logs "$name" 2>&1 | awk '
  tolower($0) ~ /telemetry.{0,30}(off|disabled)|not collecting telemetry/ {
    print "startup confirms telemetry disabled"
    exit
  }
'
docker_local exec "$name" /bin/bash --noprofile --norc -ec '
  printf "container_proc_tcp="
  awk "\$2 ~ /:2451\$/ && \$4 == \"0A\" {print \$2, \$4}" /proc/net/tcp
  printf "container_default_routes="
  awk "NR > 1 && \$2 == \"00000000\" {count++} END {print count+0}" /proc/net/route
  exec 3<>/dev/tcp/127.0.0.1/9297
  printf "container_tcp=connected\n"
'
/opt/homebrew/bin/python3 -B - <<'PY'
import socket
try:
    with socket.create_connection(("127.0.0.1", 9297), timeout=2):
        print("host_tcp=connected")
except OSError as error:
    print(f"host_tcp={type(error).__name__} errno={error.errno}")
PY
printf 'host_tls='
/usr/bin/curl --noproxy '*' --cacert "$diag/instance/.aws/emulator/$port/ca.pem" \
  --silent --show-error --connect-timeout 2 --max-time 3 --fail \
  "https://127.0.0.1:$port/__admin/health" 2>&1 || true
printf '\n'
