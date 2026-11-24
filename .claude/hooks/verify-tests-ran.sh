#!/usr/bin/env bash
# verify-tests-ran.sh - ScholarChain completion gate (Stop and SubagentStop).
#
# Wiring (.claude/settings.json): "Stop" and "SubagentStop" (no matcher).
# Standalone: verify-tests-ran.sh [project-dir] < hook.json   (or with no stdin)
#
# Rule: an agent may not finish while relevant source has changed after the
# test marker .claude/.last-test-run, unless its final report honestly says
# STATUS: BLOCKED-ON or STATUS: FAILED (i.e. it does not claim completion).
#
# Marker semantics (test-marker freshness, addendum item 4):
#   - The marker is generated state written only by the sbt markTestRun task
#     after tests pass. That task and the `sbt check` alias are delivered in
#     Phase 2. No agent authors the marker (enforce-ownership.sh and
#     guard-dangerous.sh deny writes to it).
#   - Absent marker = tests unverified. It never counts as a pass.
#   - Fresh = marker mtime is newer than every changed relevant source path.
#
# "Relevant source" (working tree vs HEAD, tracked or untracked, gitignored
# files excluded by git):
#   *.scala *.sc *.sbt *.java, project/**, .scalafmt.conf, modules/**, tests/**
#   excluding only build output (round 6): target/, project/target/,
#   project/project/, modules/<module>/target/, tests/target/,
#   tests/<suite>/target/, and .bsp/ .metals/ .bloop/. A source package
#   directory named "target" is still relevant source.
#   Control-plane and documentation edits (CLAUDE.md, docs/**, .claude/**,
#   .mcp.json, README.md) are NOT source and never trigger the gate.
#
# Loop avoidance without weakening: the gate never auto-passes on
# stop_hook_active. It always offers a deterministic, honest exit: run the test
# command (Phase 2+) so the marker refreshes, or end with a report whose STATUS
# is BLOCKED-ON or FAILED. Only a COMPLETE claim (or no status) is blocked.
#
# Output: JSON {"decision":"block","reason":...} to block; exit 0 otherwise.
# Bash 3.2 compatible. Requires git and jq (fails closed without them).

PROG="verify-tests-ran.sh"

# Round 7 (finding B): byte-wise C locale for grep/sed and path matching, so a
# non-ASCII or invalid-UTF-8 path or report cannot make a step fail or differ.
export LC_ALL=C
unset LANGUAGE

emit_block() {
  # $1 reason
  if command -v jq >/dev/null 2>&1; then
    jq -nc --arg r "$1" '{decision:"block", reason:$r}'
  else
    # Minimal JSON escaping fallback.
    printf '{"decision":"block","reason":"%s"}\n' "$(printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g' | tr '\n' ' ')"
  fi
  exit 0
}

INPUT=""
if [ ! -t 0 ]; then INPUT="$(cat)"; fi

jqr() { printf '%s' "$INPUT" | jq -r "$1" 2>/dev/null; }

PROJ="${1:-${CLAUDE_PROJECT_DIR:-}}"
if [ -z "$PROJ" ] && [ -n "$INPUT" ] && command -v jq >/dev/null 2>&1; then PROJ="$(jqr '.cwd // empty')"; fi
[ -n "$PROJ" ] || PROJ="$(pwd)"

command -v jq >/dev/null 2>&1 || emit_block "$PROG: jq is not installed, so test freshness cannot be evaluated (fail closed). Install jq, or end with STATUS: BLOCKED-ON."
command -v git >/dev/null 2>&1 || emit_block "$PROG: git is not installed, so source changes cannot be evaluated (fail closed)."

cd "$PROJ" 2>/dev/null || emit_block "$PROG: project directory '$PROJ' is not accessible (fail closed)."
TOP="$(git rev-parse --show-toplevel 2>/dev/null)" || emit_block "$PROG: '$PROJ' is not a git work tree; cannot determine source changes (fail closed)."
cd "$TOP" || exit 0

MARKER=".claude/.last-test-run"
EVENT="$(jqr '.hook_event_name // empty')"
AGENT="$(jqr '.agent_type // empty')"
ACTIVE="$(jqr '.stop_hook_active // false')"

# Round 6 (finding 12): only build-output directories are excluded (top-level
# target/, project/target/, project/project/, modules/<module>/target/,
# tests/target/, tests/<suite>/target/), the same set enforce-ownership.sh
# classifies as GENERATED. Source in a package directory named "target" (for
# example modules/core/src/main/scala/target/X.scala) is relevant source.
GENERATED_RE='^(target|project/target|project/project|modules/[^/]+/target|tests/target|tests/[^/]+/target)(/|$)'
is_relevant() {
  if [[ "$1" =~ $GENERATED_RE ]]; then return 1; fi
  case "$1" in
    .bsp/*|.metals/*|.bloop/*) return 1 ;;
  esac
  case "$1" in
    *.scala|*.sc|*.sbt|*.java|project/*|.scalafmt.conf|modules/*|tests/*) return 0 ;;
  esac
  return 1
}

STALE=""
STALE_COUNT=0
add_stale() {
  STALE_COUNT=$((STALE_COUNT+1))
  if [ "$STALE_COUNT" -le 10 ]; then STALE="$STALE
  - $1"; fi
}

# Newer-than check that treats an absent marker as stale.
newer_than_marker() { # $1 path
  [ -e "$MARKER" ] || return 0
  [ "$1" -nt "$MARKER" ]
}

RELEVANT=0
# NUL-delimited porcelain v1: "XY path" ; renames/copies carry an extra "orig" field.
TMPLIST="$(mktemp "${TMPDIR:-/tmp}/verify-tests.XXXXXX")" || emit_block "$PROG: cannot create temp file (fail closed)."
# Round 7 (finding B): the status listing is the gate's input. If git cannot
# produce it, the gate cannot tell what changed, so it fails closed: the
# change set counts as relevant and stale (never as "no changes"), and the
# usual honest exits (tests pass, or STATUS: BLOCKED-ON / FAILED) still apply.
if ! git -c core.quotepath=off status --porcelain=v1 -z --untracked-files=all > "$TMPLIST" 2>/dev/null; then
  : > "$TMPLIST"
  RELEVANT=1
  add_stale "(git status failed: the change set is unknown; fail closed)"
fi
skip_next=0
while IFS= read -r -d '' entry; do
  if [ "$skip_next" -eq 1 ]; then skip_next=0; continue; fi
  xy="${entry:0:2}"
  path="${entry:3}"
  case "$xy" in R*|C*|?R|?C) skip_next=1 ;; esac
  is_relevant "$path" || continue
  RELEVANT=1
  if [ -e "$path" ]; then
    if newer_than_marker "$path"; then add_stale "$path"; fi
  else
    # Deleted: the nearest existing parent directory's mtime records the deletion.
    d="$(dirname "$path")"
    while [ "$d" != "." ] && [ ! -d "$d" ]; do d="$(dirname "$d")"; done
    if newer_than_marker "$d"; then add_stale "$path (deleted)"; fi
  fi
done < "$TMPLIST"
rm -f "$TMPLIST"

[ "$RELEVANT" -eq 1 ] || exit 0
[ "$STALE_COUNT" -gt 0 ] || exit 0

# Stale. Determine whether the final report claims completion.
LAST="$(jqr '.last_assistant_message // empty')"
if [ -z "$LAST" ]; then
  TR="$(jqr '.agent_transcript_path // .transcript_path // empty')"
  if [ -n "$TR" ] && [ -f "$TR" ]; then
    LAST="$(jq -c 'select(.type == "assistant")' "$TR" 2>/dev/null | tail -n 5 | jq -r '
      .message.content
      | if type == "array" then
          map(if .type == "text" then .text
              elif .type == "tool_use" then (.input | tostring)
              else "" end) | join("\n")
        else tostring end' 2>/dev/null)"
  fi
fi

CLAIMS_COMPLETE=1
if printf '%s' "$LAST" | grep -Eq 'STATUS:[[:space:]]*(BLOCKED-ON|FAILED)' && ! printf '%s' "$LAST" | grep -Eq 'STATUS:[[:space:]]*COMPLETE'; then
  CLAIMS_COMPLETE=0
fi

if [ "$CLAIMS_COMPLETE" -eq 0 ]; then
  jq -nc --arg m "$PROG: ${AGENT:-session} stopped with untested source changes ($STALE_COUNT path(s)); its report says BLOCKED-ON/FAILED, so no completion is claimed. Tests remain UNVERIFIED." '{systemMessage:$m}'
  exit 0
fi

if [ -e "$MARKER" ]; then
  MSTATE="present but older than the changes below"
else
  MSTATE="ABSENT (tests unverified)"
fi
if [ -f build.sbt ]; then
  HOWTO="Run the repository test command: sbt check (it runs tests and then markTestRun, which refreshes the marker only when tests pass)."
else
  HOWTO="No test command exists yet: build.sbt, sbt check and markTestRun are delivered in Phase 2 by build-engineer. You cannot report this work COMPLETE."
fi
REASON="Test gate ($PROG, ${EVENT:-Stop}${AGENT:+, agent $AGENT}): relevant source changed after the last passing test run. Marker $MARKER is $MSTATE.
Changed source ($STALE_COUNT):$STALE
$HOWTO
Allowed ways to finish: (1) make the tests pass so the marker is newer than every change, or (2) end with a report whose STATUS is BLOCKED-ON (naming the owner and evidence) or FAILED. Never create or touch the marker by hand; that is blocked and would be falsification."
if [ "$ACTIVE" = "true" ]; then
  REASON="$REASON
This is a repeated stop attempt (stop_hook_active=true). The gate does not relax on retries; choose (1) or (2) now."
fi
emit_block "$REASON"
