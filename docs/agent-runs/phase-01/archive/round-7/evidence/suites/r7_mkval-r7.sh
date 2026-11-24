#!/bin/bash
# Builds a scratch copy of the candidate round 7 control plane (repository docs,
# agents, commands, settings + the round 7 working hooks) and runs its validator.
# Scratch only. Usage: bash mkval-r7.sh <repo> <scratch> [hooks-dir]
P="$1"; S="$2"; H="${3:-$S/r7/work/hooks}"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing"; exit 1 ;; esac
V="$S/r7/valproj"; rm -rf "$V"; mkdir -p "$V"
(cd "$P" && tar cf - CLAUDE.md docs/agents.md docs/agent-runs/README.md .mcp.json .claude/agents .claude/hooks .claude/commands .claude/settings.json) | (cd "$V" && tar xf -)
for h in guard-dangerous.sh enforce-ownership.sh verify-tests-ran.sh validate-agent-files.sh format-scala.sh; do cp -p "$H/$h" "$V/.claude/hooks/$h"; done
CLAUDE_PROJECT_DIR="$V" "$V/.claude/hooks/validate-agent-files.sh" --all
