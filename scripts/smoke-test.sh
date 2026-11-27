#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/phase12-common.sh"
need curl jq
[[ $# == 1 && $1 =~ ^https://[a-zA-Z0-9][a-zA-Z0-9.-]*/v1$ ]] ||
  fail "usage: smoke-test.sh https://APPROVED_GATEWAY_HOST/v1"
base=$1
request() { curl --silent --show-error --connect-timeout 3 --max-time 8 --proto '=https' --tlsv1.2 "$@"; }

for probe in healthz readyz; do
  expected=live
  [[ $probe != readyz ]] || expected=ready
  step "probe $probe"
  request --fail "$base/$probe" | jq -e --arg expected "$expected" '.status == $expected'
done
for route in query jobs/j-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa \
  evidence/unauthorized explain/unauthorized graph/nodes/openalex:A1 metrics; do
  step "unauthenticated-check $route"
  if [[ $route == query ]]; then
    code=$(request -o /dev/null -w '%{http_code}' -X POST "$base/$route")
  else
    code=$(request -o /dev/null -w '%{http_code}' "$base/$route")
  fi
  [[ $code == 401 ]] || fail "expected 401 from $route; got $code"
done
step "basic-smoke-passed; authenticated workflow and cloud acceptance require separate evidence"
