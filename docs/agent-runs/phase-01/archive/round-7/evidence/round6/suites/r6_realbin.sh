#!/bin/bash
# Round 6 real-binary behaviour checks (scratch fixtures only; never this repository).
# Shows that abbreviated / grouped options are accepted by the real tools, so
# the hook regression cases target real behaviour.
# Usage: bash realbin.sh <scratch-dir>
set -u
S="$1"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: not the scratchpad"; exit 1 ;; esac
F="$S/r6/realbin-fixture"
rm -rf "$F"; mkdir -p "$F"
cd "$F" || exit 1
printf 'b\na\nc\n' > in.txt
CAN="$F/canary.sh"
printf '#!/bin/sh\necho "CANARY RAN $*" >> "%s/canary.log"\n' "$F" > "$CAN"; chmod +x "$CAN"

echo "== sort: $(sort --version 2>&1 | head -1)"
sort --out="$F/sort-out-abbrev.txt" in.txt; echo "sort --out=FILE rc=$? created=$( [ -f "$F/sort-out-abbrev.txt" ] && echo yes || echo no)"
sort -uo "$F/sort-out-grouped.txt" in.txt; echo "sort -uo FILE rc=$? created=$( [ -f "$F/sort-out-grouped.txt" ] && echo yes || echo no)"
sort -o"$F/sort-out-attached.txt" in.txt; echo "sort -oFILE rc=$? created=$( [ -f "$F/sort-out-attached.txt" ] && echo yes || echo no)"
sort --outp="$F/sort-out-outp.txt" in.txt; echo "sort --outp=FILE rc=$? created=$( [ -f "$F/sort-out-outp.txt" ] && echo yes || echo no)"
: > canary.log
sort --compress-prog="$CAN" -S 1 in.txt >/dev/null 2>&1; echo "sort --compress-prog=CANARY rc=$? (canary log lines: $(wc -l < canary.log | tr -d ' '); compression runs only when sort spills to temp files)"
sort --temp="$F" in.txt >/dev/null 2>&1; echo "sort --temp=DIR rc=$? (abbreviation of --temporary-directory accepted when rc=0)"
sort -To in.txt >/dev/null 2>&1; echo "sort -To (T with attached value 'o') rc=$?"

echo "== git: $(git --version)"
R="$F/repo"; mkdir -p "$R"; cd "$R" || exit 1
git init -q . && printf 'needle\n' > a.txt && git add a.txt && git -c user.email=x@y -c user.name=x commit -qm init
: > "$F/canary.log"
git grep --open="$CAN" needle >/dev/null 2>&1; echo "git grep --open=CANARY rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ')"
: > "$F/canary.log"
git grep --op="$CAN" needle >/dev/null 2>&1; echo "git grep --op=CANARY rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ')"
git log --out="$F/log-out.txt" -1 >/dev/null 2>&1; echo "git log --out=FILE rc=$? created=$( [ -f "$F/log-out.txt" ] && echo yes || echo no)"
git diff --outp="$F/diff-out.txt" HEAD >/dev/null 2>&1; echo "git diff --outp=FILE rc=$? created=$( [ -f "$F/diff-out.txt" ] && echo yes || echo no)"
git show --output="$F/show-out.txt" HEAD >/dev/null 2>&1; echo "git show --output=FILE rc=$? created=$( [ -f "$F/show-out.txt" ] && echo yes || echo no)"
git diff --ext HEAD >/dev/null 2>&1; echo "git diff --ext (abbrev of --ext-diff) rc=$?"
: > "$F/canary.log"
GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1 git grep --open="$CAN" needle >/dev/null 2>"$F/abbrev-err.txt"; echo "GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1 git grep --open=CANARY rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ') stderr: $(head -c 160 "$F/abbrev-err.txt")"
GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1 git log --out="$F/log-out2.txt" -1 >/dev/null 2>"$F/abbrev-err2.txt"; echo "GIT_TEST_DISALLOW_ABBREVIATED_OPTIONS=1 git log --out=FILE rc=$? created=$( [ -f "$F/log-out2.txt" ] && echo yes || echo no) stderr: $(head -c 160 "$F/abbrev-err2.txt")"
cd "$F" || exit 1

echo "== rg"
RG=/Users/bademba/.local/share/claude/versions/2.1.330
if [ -x "$RG" ]; then
  echo "rg is the Claude Code bundled ripgrep (shell function 'rg' -> ARGV0=rg $RG): $(ARGV0=rg "$RG" --version 2>&1 | head -1)"
  : > "$F/canary.log"
  ARGV0=rg "$RG" --hostname-bin="$CAN" needle "$R" >/dev/null 2>&1; echo "rg --hostname-bin=CANARY rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ') (rg runs it only for hyperlink formats)"
  : > "$F/canary.log"
  ARGV0=rg "$RG" --hostname-bin="$CAN" --hyperlink-format=default needle "$R" >/dev/null 2>&1; echo "rg --hostname-bin=CANARY --hyperlink-format=default rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ')"
  : > "$F/canary.log"
  ARGV0=rg "$RG" --pre="$CAN" needle "$R" >/dev/null 2>&1; echo "rg --pre=CANARY rc=$? canary lines: $(wc -l < "$F/canary.log" | tr -d ' ')"
  ARGV0=rg "$RG" --hostn="$CAN" needle "$R" >/dev/null 2>"$F/rg-abbrev.txt"; echo "rg --hostn=X (abbreviation) rc=$? stderr: $(head -c 120 "$F/rg-abbrev.txt" | tr '\n' ' ')"
  ARGV0=rg "$RG" --pr="$CAN" needle "$R" >/dev/null 2>"$F/rg-abbrev2.txt"; echo "rg --pr=X (abbreviation) rc=$? stderr: $(head -c 120 "$F/rg-abbrev2.txt" | tr '\n' ' ')"
else
  echo "rg: bundled binary not found; command -v rg: $(command -v rg || echo none)"
fi
