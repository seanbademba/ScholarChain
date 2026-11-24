#!/usr/bin/env bash
# format-scala.sh - ScholarChain PostToolUse formatter for Scala writes.
#
# Wiring (.claude/settings.json): PostToolUse, matcher "Write|Edit|MultiEdit|NotebookEdit"
# (round 6, finding 14). MultiEdit carries tool_input.file_path; NotebookEdit
# carries tool_input.notebook_path (a .ipynb file, so this hook exits 0).
# Standalone: format-scala.sh < hook.json    or    format-scala.sh <file.scala>
#
# Behavior:
#   - Formats ONLY the edited file (*.scala, *.sc, *.sbt) inside the project,
#     with the project's .scalafmt.conf. Never reformats unrelated files.
#   - Exits 0 harmlessly (no output) when the edited file is not Scala, is
#     outside the project, or no longer exists.
#   - Exits 0 when .scalafmt.conf is missing, with a notice on stderr. Before
#     Phase 2 (build-engineer delivers .scalafmt.conf) this is expected and is
#     not a failure.
#   - Exits 0 silently when the scalafmt CLI is not installed. `sbt check`
#     (Phase 2) runs the format check and remains the authoritative backstop.
#   - If scalafmt runs and fails (e.g. a parse error), exits 2 so the message is
#     shown to Claude as feedback (the write itself already happened).
# Bash 3.2 compatible.

PROG="format-scala.sh"

# Round 7 (finding B): the hook's own path matching runs in the C locale. The
# caller's locale is saved and restored for scalafmt only, so the formatter
# reads and writes source files exactly as before (no charset change).
FS_LC_ALL_SET="${LC_ALL+x}"; FS_LC_ALL="${LC_ALL-}"
export LC_ALL=C

FILE=""
if [ -n "${1:-}" ]; then
  FILE="$1"
elif [ ! -t 0 ]; then
  INPUT="$(cat)"
  if [ -n "$INPUT" ] && command -v jq >/dev/null 2>&1; then
    FILE="$(printf '%s' "$INPUT" | jq -r '.tool_input.file_path // .tool_input.notebook_path // .tool_response.filePath // empty' 2>/dev/null)"
  fi
fi

[ -n "$FILE" ] || exit 0
case "$FILE" in
  *.scala|*.sc|*.sbt) ;;
  *) exit 0 ;;
esac
[ -f "$FILE" ] || exit 0

PROJ="${CLAUDE_PROJECT_DIR:-$(git rev-parse --show-toplevel 2>/dev/null)}"
[ -n "$PROJ" ] || exit 0
PROJ="$(cd "$PROJ" 2>/dev/null && pwd -P)" || exit 0
ABS="$(cd "$(dirname "$FILE")" 2>/dev/null && pwd -P)/$(basename "$FILE")"
case "$ABS" in
  "$PROJ"/*) ;;
  *) exit 0 ;;
esac

CONF="$PROJ/.scalafmt.conf"
if [ ! -f "$CONF" ]; then
  echo "$PROG: .scalafmt.conf not found; skipping formatting of ${ABS#"$PROJ"/} (build-engineer creates it in Phase 2). Not a failure." >&2
  exit 0
fi

command -v scalafmt >/dev/null 2>&1 || exit 0

if [ -n "$FS_LC_ALL_SET" ]; then export LC_ALL="$FS_LC_ALL"; else unset LC_ALL; fi
if ! OUT="$(scalafmt --config "$CONF" --non-interactive "$ABS" 2>&1)"; then
  printf '%s: scalafmt failed on %s (file left as written):\n%s\n' "$PROG" "${ABS#"$PROJ"/}" "$OUT" >&2
  exit 2
fi
exit 0
