#!/bin/bash
# Round 7: does the scratch filesystem (APFS, case-insensitive) fold non-ASCII
# spellings onto ASCII names? Scratch only. Usage: bash apfs-fold.sh <scratch>
D="$1/r7/apfs"; mkdir -p "$D/hooks"; : > "$D/agents.md"; : > "$D/hooks/x"
t() { if [ -e "$D/$2" ]; then echo "FOLDS   $1 -> resolves to existing ASCII file"; else echo "distinct $1"; fi; }
t "Kelvin sign K (U+212A) in hooKs"  "hoo$(printf '\xe2\x84\xaa')s/x"
t "long s (U+017F) in agentſ.md"      "agent$(printf '\xc5\xbf').md"
t "fullwidth S (U+FF33)"              "agent$(printf '\xef\xbc\xb3').md"
t "zero-width space after s"          "agents$(printf '\xe2\x80\x8b').md"
t "ASCII upper AGENTS.MD"             "AGENTS.MD"
echo "fs: $(stat -f '%T' "$D" 2>/dev/null)"
