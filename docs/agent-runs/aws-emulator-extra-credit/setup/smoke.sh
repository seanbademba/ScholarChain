#!/bin/bash
set -euo pipefail
umask 077
scratch="$(cd "$(dirname "$0")" && pwd -P)"
export PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin
evidence="$scratch/evidence"
instance_home="$scratch/instance-home"
port=9297
endpoint="https://127.0.0.1:$port"
health="$endpoint/__admin/health"
emudir="$instance_home/.aws/emulator/$port"
name="scholarchain-emulator-setup-$(basename "$scratch" | awk -F. '{print $NF}')"
image=scholarchain/aws-emulator:1.0.665-arm64
mkdir -p "$instance_home/.aws/emulator"
grep -q 'Signature.*: OK' "$evidence/package-verification.txt"
docker_local() {
  /usr/bin/env -i PATH="$PATH" /usr/local/bin/docker --config "$scratch/docker-config" --host "unix://$HOME/.docker/run/docker.sock" "$@"
}
collect_and_stop() {
  local rc=$?
  trap - EXIT
  set +e
  docker_local logs "$name" 2>/dev/null | jq -Rr '
    (fromjson? // empty) | .. | objects
    | select(.message? == "emulator server information")
    | {message, endpoint_url, health_check_url}
  ' > "$evidence/startup.json"
  docker_local logs "$name" 2>&1 | awk '
    tolower($0) ~ /telemetry.{0,30}(off|disabled)|not collecting telemetry/ {
      print "Startup log confirms telemetry is disabled."
      exit
    }
  ' > "$evidence/telemetry.txt"
  if docker_local stop --time 8 "$name" > /dev/null &&
     ! docker_local container inspect "$name" > /dev/null 2>&1 &&
     [ ! -e "$emudir/emulator_credentials" ]; then
    printf '%s\n' 'Container stopped and removed; generated credential file removed.' | tee "$evidence/cleanup.txt"
  else
    printf '%s\n' 'Cleanup verification failed; inspect this run’s private scratch directory.' | tee "$evidence/cleanup.txt"
    rc=1
  fi
  exit "$rc"
}

docker_local run --detach --rm --pull never --platform linux/arm64 --name "$name" \
  --user "$(id -u):$(id -g)" --cap-drop ALL --security-opt no-new-privileges \
  --memory=2g --memory-swap=2g \
  --publish "127.0.0.1:$port:$port" --env "HOME=$instance_home" \
  --mount "type=bind,source=$instance_home,target=$instance_home" \
  "$image" --port "$port" --auth on --telemetry off --idle-timeout 600 > /dev/null
trap collect_and_stop EXIT
docker_local inspect --format '{{json .HostConfig.PortBindings}}' "$name" | tee "$evidence/loopback.json"
jq -e --arg binding "$port/tcp" --arg port "$port" \
  '. == {($binding): [{HostIp: "127.0.0.1", HostPort: $port}]}' "$evidence/loopback.json" > /dev/null
docker_local inspect --format '{{json .Args}}' "$name" > "$evidence/runtime-args.json"

for attempt in $(seq 1 25); do
  if [ -s "$emudir/ca.pem" ] && [ -s "$emudir/emulator_credentials" ] &&
     [ -s "$emudir/config" ] && [ -s "$emudir/truststore.p12" ] &&
     /usr/bin/curl --noproxy '*' --cacert "$emudir/ca.pem" --fail --silent --show-error \
       --connect-timeout 2 --max-time 3 --output "$evidence/health-body.txt" \
       --write-out '%{http_code}\n' "$health" > "$evidence/health-http-status.txt"; then
    break
  fi
  if ! docker_local container inspect "$name" >/dev/null 2>&1; then
    echo 'Emulator container exited during initialization.' >&2
    exit 1
  fi
  sleep 1
done
grep -Fx '200' "$evidence/health-http-status.txt"
grep -Fx 'ok' "$evidence/health-body.txt"

local_sts() {
  /usr/bin/env -i PATH="$PATH" HOME="$instance_home" \
    AWS_CONFIG_FILE="$emudir/config" AWS_SHARED_CREDENTIALS_FILE="$emudir/emulator_credentials" \
    AWS_CA_BUNDLE="$emudir/ca.pem" AWS_ENDPOINT_URL="$endpoint" AWS_EC2_METADATA_DISABLED=true \
    AWS_DISABLE_HOST_PREFIX_INJECTION=true AWS_REGION=us-east-1 AWS_DEFAULT_REGION=us-east-1 \
    AWS_PAGER='' AWS_MAX_ATTEMPTS=1 "$@" /opt/homebrew/bin/aws --endpoint-url "$endpoint" \
    --no-cli-pager --cli-connect-timeout 4 --cli-read-timeout 7 sts get-caller-identity --output json
}
local_sts > "$evidence/sts-identity.json"
jq -e '.Account == "000000000000" and .Arn == "arn:aws:iam::000000000000:user/emulator"' \
  "$evidence/sts-identity.json" > /dev/null
cat "$evidence/sts-identity.json"
if local_sts AWS_ACCESS_KEY_ID=EXAMPLEINVALIDKEY001 \
     AWS_SECRET_ACCESS_KEY=obviously-invalid-local-test-secret-only \
     > /dev/null 2> "$evidence/sts-invalid-key.txt"; then
  echo 'Unexpected success for intentionally invalid credentials.' >&2
  exit 1
fi
grep -E '\((AccessDenied|InvalidClientTokenId)\)' "$evidence/sts-invalid-key.txt"

jdk="$(/usr/libexec/java_home -v 17)"
/usr/bin/env -i PATH="$PATH" HOME="$instance_home" "$jdk/bin/java" \
  "-Djavax.net.ssl.trustStore=$emudir/truststore.p12" -Djavax.net.ssl.trustStoreType=PKCS12 \
  "$scratch/LocalTlsProbe.java" "$health" | tee "$evidence/java-tls.txt"
