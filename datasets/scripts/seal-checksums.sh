#!/usr/bin/env bash
# Writes datasets/checksums.sha256 for every file under datasets/samples (sorted, relative paths)
# and prints "path<TAB>bytes<TAB>sha256<TAB>lines" for pasting into dataset-manifest.yaml.
set -euo pipefail
DS="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$DS"
find samples -type f ! -name '.DS_Store' | LC_ALL=C sort | while read -r f; do shasum -a 256 "$f"; done > checksums.sha256
while read -r sum f; do
  printf '%s\t%s\t%s\t%s\n' "$f" "$(wc -c < "$f" | tr -d ' ')" "$sum" "$(wc -l < "$f" | tr -d ' ')"
done < checksums.sha256
echo "total bytes: $(find samples -type f ! -name '.DS_Store' -exec cat {} + | wc -c | tr -d ' ')" >&2
