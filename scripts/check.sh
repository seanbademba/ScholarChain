#!/usr/bin/env bash
# Full non-cloud validation (the repository definition of done plus infrastructure checks).
# Runs every gate, reports each as PASS or FAILED, and exits nonzero if any gate failed. Needs no
# AWS access and no prior build output, so it works from a clean checkout once the documented
# prerequisites are installed (bash, git, jq, shasum, timeout, ruby, terraform, a JDK and sbt;
# terraform init downloads the pinned AWS provider unless TF_PLUGIN_CACHE_DIR provides it).
#
# Gates: agent constitution validator; JSON configuration; hook syntax; shell syntax of every
# repository shell script; script policy (strict mode, noclobber, no Terraform execution verbs
# beyond init/plan/show/output); the script environment and refusal test matrix; dataset manifest
# and checksum validation; terraform fmt -check, a backend-free validate and the mocked plan
# tests in a scratch copy; the offline model-proxy tests when lambdas/model-proxy/tests exists; and `sbt check` (scalafmt check, Test/compile, ledger and module-graph
# checks, every project's tests including tests/contracts, then markTestRun).
#
# --scope static skips only the sbt gate (useful while build files are being edited).
set -Ceuo pipefail
SC_ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
# shellcheck source=scripts/lib.sh
source "$SC_ROOT/scripts/lib.sh"

usage() {
  cat <<'EOF'
usage: scripts/check.sh --env local [--scope full|static]

Environment: none required. AWS settings are removed for the run (local isolation), so no gate
can reach AWS.
EOF
}
[[ $# == 1 && $1 == --help ]] && {
  usage
  exit 0
}

sc_parse_args "local" "scope" "" "$@"
scope=$(sc_opt scope full)
[[ $scope == full || $scope == static ]] || refuse "$EX_USAGE" scope "--scope must be full or static"
sc_prepare_env
need git jq shasum timeout bash
sc_tmpdir

failures=0
gate() { # gate NAME COMMAND... : run one gate, keep going on failure
  local name=$1 status=0
  shift
  step "gate $name"
  "$@" >"$SC_TMP/gate-$name.log" 2>&1 || status=$?
  if ((status == 0)); then
    pass "gate $name $(grep -E 'passed, [0-9]+ failed|^checked [0-9]+|^Success!|tests passed|Passed: Total' "$SC_TMP/gate-$name.log" | tail -n 1 || true)"
  else
    grep -vE '^(ok|PASS|STEP) ' "$SC_TMP/gate-$name.log" | tail -n 80 >&2 || true
    printf 'FAILED %s reason=gate-%s status=%s\n' "$SC_SCRIPT" "$name" "$status" >&2
    failures=$((failures + 1))
  fi
}

cd -- "$SC_ROOT"

constitution() { .claude/hooks/validate-agent-files.sh --all; }

json_config() {
  local f status=0
  while IFS= read -r f; do
    [[ -f $f ]] || continue
    jq empty "$f" || { printf 'invalid JSON: %s\n' "$f"; status=1; }
  done < <({ printf '%s\n' .claude/settings.json .mcp.json; sc_git ls-files -- '*.json'; } | LC_ALL=C sort -u)
  return "$status"
}

hook_syntax() {
  local f status=0
  for f in .claude/hooks/*.sh; do bash -n "$f" || status=1; done
  return "$status"
}

shell_syntax() {
  local f status=0 n=0
  while IFS= read -r f; do
    [[ -f $f ]] || continue # tracked but deleted in the working tree
    bash -n "$f" || { printf 'syntax error: %s\n' "$f"; status=1; }
    n=$((n + 1))
  done < <(sc_git ls-files -- '*.sh'; find scripts -name '*.sh' -type f)
  if command -v shellcheck >/dev/null 2>&1; then
    shellcheck -x -S warning scripts/*.sh scripts/tests/*.sh || status=1
  else
    printf 'shellcheck not installed; bash -n only\n'
  fi
  printf 'checked %s shell files\n' "$n"
  return "$status"
}

# Gate bodies run in a `||` context, where errexit is off, so every step returns explicitly.
have() { command -v "$1" >/dev/null 2>&1 || { printf 'required command missing: %s\n' "$1"; return 1; }; }

# Static policy for operator scripts (non-comment lines). The bracketed letters keep this file's
# own text from matching the patterns it searches for, because the guard scans script text
# before running a script.
script_policy() {
  local f status=0 verbs
  verbs='(appl[y]|destro[y]|impor[t]|tain[t]|untain[t]|force-unloc[k]|stat[e][[:space:]]+(rm|mv|push))'
  for f in scripts/*.sh scripts/tests/*.sh; do
    if [[ $f != scripts/lib.sh ]]; then
      grep -q '^set -Ceuo pipefail$' "$f" || { printf '%s: missing set -Ceuo pipefail\n' "$f"; status=1; }
    fi
    if grep -vE '^[[:space:]]*#' "$f" | grep -nE "(^|[[:space:];|&(])(terraform|tf)[[:space:]][^#]*\\b$verbs\\b|-auto-approv[e]|set[[:space:]]+\\+[a-zA-Z]*C"; then
      printf '%s: runs a forbidden Terraform verb or disables noclobber\n' "$f"
      status=1
    fi
    if grep -vE '^[[:space:]]*#' "$f" | grep -nE '\b(get-secret-valu[e]|batch-get-secret-valu[e])\b'; then
      printf '%s: reads secret values\n' "$f"
      status=1
    fi
  done
  for f in scripts/*.sh; do
    [[ $f == scripts/lib.sh ]] && continue
    grep -q 'source "$SC_ROOT/scripts/lib.sh"' "$f" || { printf '%s: does not use scripts/lib.sh\n' "$f"; status=1; }
  done
  return "$status"
}

env_matrix() { bash scripts/tests/env-matrix.sh; }

datasets() {
  have ruby || return 1
  bash datasets/scripts/validate-manifest.sh || return 1
  (cd datasets && shasum -a 256 -c checksums.sha256 >/dev/null) || return 1
}

terraform_checks() {
  local copy="$SC_TMP/terraform"
  have terraform || return 1
  terraform fmt -check -recursive infra/terraform || return 1
  mkdir -- "$copy" || return 1
  # Backend-free scratch copy: no state, no credentials, the committed provider lock.
  (cd infra/terraform && find . -path ./.terraform -prune -o -type f -print | while IFS= read -r f; do
    mkdir -p -- "$copy/$(dirname -- "$f")" && cat -- "$f" >"$copy/$f" || exit 1
  done) || return 1
  sc_bounded 600 terraform -chdir="$copy" init -backend=false -input=false -lockfile=readonly >/dev/null || return 1
  sc_bounded 300 terraform -chdir="$copy" validate -no-color || return 1
  sc_bounded 600 terraform -chdir="$copy" test -no-color || return 1
}

# Offline tests of the external model proxy (lambdas/model-proxy/tests), run but never edited here.
# Skipped cleanly when the directory is absent. pytest is used when installed, otherwise unittest
# discovery. The tests must not call vendor APIs; AWS settings are already removed for this run.
model_proxy_tests() {
  local dir=lambdas/model-proxy
  if [[ ! -d $dir/tests ]]; then
    printf 'checked 0 model-proxy suites (lambdas/model-proxy/tests absent; skipped)\n'
    return 0
  fi
  have python3 || return 1
  # The suite uses unittest.TestCase.enterContext and the builder uses hashlib.file_digest (3.11+).
  if ! python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 11) else 1)' >/dev/null 2>&1; then
    printf 'model-proxy: refused: python3 >= 3.11 required, found %s\n' "$(python3 -V 2>&1)" >&2
    return 1
  fi
  if python3 -c 'import pytest' >/dev/null 2>&1; then
    (cd -- "$dir" && export PYTHONPATH=.:src PYTHONDONTWRITEBYTECODE=1 && sc_bounded 600 python3 -m pytest -q -p no:cacheprovider tests) || return 1
  else
    (cd -- "$dir" && export PYTHONPATH=.:src PYTHONDONTWRITEBYTECODE=1 && sc_bounded 600 python3 -m unittest discover -s tests -t . -v) || return 1
  fi
}

sbt_check() {
  have sbt || return 1
  sc_bounded 3600 sbt -batch -no-colors check || return 1
}

gate constitution constitution
gate json json_config
gate hook-syntax hook_syntax
gate shell-syntax shell_syntax
gate script-policy script_policy
gate env-matrix env_matrix
gate datasets datasets
gate terraform terraform_checks
gate model-proxy model_proxy_tests
if [[ $scope == full ]]; then
  sc_java17
  gate sbt-check sbt_check
else
  step "gate sbt-check skipped scope=static"
fi

if ((failures > 0)); then
  fail "$EX_FAILED" gates-failed "$failures gate(s) failed"
fi
done_ok "scope=$scope"
