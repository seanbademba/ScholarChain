#!/bin/bash
# Snapshot control-plane files. Usage: snapshot.sh <repo> <dest>
set -eu
REPO=$1; DEST=$2
mkdir -p "$DEST"
cd "$REPO"
for f in CLAUDE.md docs/agents.md docs/agent-runs/README.md .mcp.json $(find .claude -type f ! -name settings.local.json ! -name .last-test-run | sort); do
  mkdir -p "$DEST/$(dirname "$f")"
  cp -p "$f" "$DEST/$f"
done
cd "$DEST" && find . -type f | sort | xargs shasum -a 256
