#!/bin/bash
# Phase 1 round 6: derived from r3/canary-git.sh with the round 6 block (r6/canary-r6-block.sh) inserted.
# Phase 1 round 3: --safe-git canary fixture (scratch only; never this repository's .git/config).
# Usage: canary-git.sh <guard-script> <scratch-dir>
# Scenarios (each a FRESH clone; wrapper runs first, raw-git positive controls second):
#   S1 full clone, repository config only (no env canaries)
#   S2 full clone, same config + a process filter driver
#   S3 full clone, inherited env canaries: GIT_PAGER, GIT_EXTERNAL_DIFF, GIT_SSH_COMMAND
#   S4 full clone, inherited GIT_CONFIG_PARAMETERS (core.pager, diff.external canaries)
#   S5 partial clone (blob:none) over file://: lazy fetch -> remote.origin.uploadpack
#   S6 partial clone whose promisor URL is ssh://example.invalid: lazy fetch -> core.sshCommand
#      (the canary exits without connecting; no network is used)
GUARD="$1"; S="$2"
case "$S" in /private/tmp/claude-501/*) ;; *) echo "refusing: scratch dir must be under the session scratchpad"; exit 1 ;; esac
rm -rf "$S"; mkdir -p "$S"
CB="$S/bin"; CD="$S/canaries"; FH="$S/fakehome"; HD="$S/hookdir"; SRV="$S/server.git"
mkdir -p "$CB" "$CD" "$FH" "$HD" "$S/seed"
GX="$(git --exec-path)"
mkc() { printf '#!/bin/sh\ntouch "%s/%s"\n%s\n' "$CD" "$1" "$2" > "$CB/$1"; chmod +x "$CB/$1"; printf '%s' "$CB/$1"; }
G() { git -c user.name=t -c user.email=t@example.invalid -c init.defaultBranch=main "$@"; }

(cd "$S/seed" && G init -q . &&
 printf 'a.txt diff=evil\nb.dat diff=tc\n*.flt filter=flt\n*.prc filter=prc\n*.inc filter=inc\n*.i2 diff=inc2\n*.gl diff=gl\n' > .gitattributes &&
 for f in a.txt b.dat c.flt d.inc e.i2 f.gl g.prc; do printf '%s v1\nfoo\n' "$f" > "$f"; done &&
 G add -A && G commit -qm c1 &&
 for f in a.txt b.dat c.flt d.inc e.i2 f.gl g.prc; do printf '%s v2\nfoo\n' "$f" > "$f"; done &&
 G add -A && G commit -qm c2) || exit 1
G clone -q --bare "$S/seed" "$SRV" && git -C "$SRV" config uploadpack.allowFilter true && git -C "$SRV" config uploadpack.allowAnySHA1InWant true

for h in post-index-change pre-commit post-checkout post-merge reference-transaction pre-auto-gc post-rewrite fsmonitor-watchman pre-push; do
  mkc "hookspath.$h" 'exit 0' > /dev/null; cp "$CB/hookspath.$h" "$HD/$h"
done
printf '[diff "gl"]\n\ttextconv = %s\n' "$(mkc global.diff.gl.textconv 'cat "$1"')" > "$FH/.gitconfig"
ENV_EXT="$(mkc env.GIT_EXTERNAL_DIFF 'exit 0')"; ENV_PAGER="$(mkc env.GIT_PAGER cat)"; ENV_SSH="$(mkc env.GIT_SSH_COMMAND 'exit 1')"
CP_PAGER="$(mkc env.GIT_CONFIG_PARAMETERS.core.pager cat)"; CP_EXT="$(mkc env.GIT_CONFIG_PARAMETERS.diff.external 'exit 0')"

setup() { # $1 full|partial|partial-ssh, $2 with-process 0|1 -> sets R, C1
  R="$S/repo-$SCN"; rm -rf "$R"
  if [ "$1" = full ]; then G clone -q "file://$SRV" "$R" || exit 1
  else G clone -q --filter=blob:none "file://$SRV" "$R" || exit 1; fi
  C1="$(git -C "$R" rev-parse HEAD~1)"
  local TREE PARENT P1 P2 P3
  TREE="$(git -C "$R" rev-parse 'HEAD^{tree}')"; PARENT="$(git -C "$R" rev-parse HEAD)"
  mkcommit() { printf 'tree %s\nparent %s\nauthor A <a@example.invalid> 1700000000 +0000\ncommitter A <a@example.invalid> 1700000000 +0000\ngpgsig %s\n ZmFrZQ==\n %s\n\n%s\n' \
    "$TREE" "$1" "$2" "$3" "$4" | git -C "$R" hash-object -t commit -w --literally --stdin; }
  P1="$(mkcommit "$PARENT" '-----BEGIN PGP SIGNATURE-----' '-----END PGP SIGNATURE-----' 'pgp signed')"
  P2="$(mkcommit "$P1" '-----BEGIN SSH SIGNATURE-----' '-----END SSH SIGNATURE-----' 'ssh signed')"
  P3="$(mkcommit "$P2" '-----BEGIN SIGNED MESSAGE-----' '-----END SIGNED MESSAGE-----' 'x509 signed')"
  # scratch fixture: write the loose ref directly (the guard denies ref-rewriting git commands in scripts)
  printf '%s\n' "$P3" > "$R/.git/refs/heads/main"
  local CFG="$R/.git/config"
  gc() { git config -f "$CFG" "$@"; }
  gc core.pager "$(mkc core.pager cat)"
  if [ "$SCN" != S7 ]; then
  for s in status diff log show blame ls-files ls-tree rev-parse grep shortlog describe cat-file merge-base name-rev rev-list diff-tree remote; do
    gc "pager.$s" "$(mkc "pager.$s" cat)"
  done
  fi
  gc diff.external "$(mkc diff.external 'exit 0')"
  gc diff.evil.command "$(mkc diff.evil.command 'exit 0')"
  gc diff.tc.textconv "$(mkc diff.tc.textconv 'cat "$1"')"
  gc filter.flt.clean "$(mkc filter.flt.clean cat)"
  gc filter.flt.smudge "$(mkc filter.flt.smudge cat)"
  [ "$2" = 1 ] && gc filter.prc.process "$(mkc filter.prc.process 'exit 1')"
  gc core.fsmonitor "$(mkc core.fsmonitor 'exit 1')"
  gc log.showSignature true
  gc gpg.program "$(mkc gpg.program 'exit 1')"
  [ "$SCN" != S7 ] && gc gpg.openpgp.program "$(mkc gpg.openpgp.program 'exit 1')"
  gc gpg.ssh.program "$(mkc gpg.ssh.program 'exit 1')"
  gc gpg.x509.program "$(mkc gpg.x509.program 'exit 1')"
  : > "$S/allowed_signers"; gc gpg.ssh.allowedSignersFile "$S/allowed_signers"
  gc pretty.sig '%h %G?'
  gc core.hooksPath "$HD"
  gc alias.status "!$(mkc alias.status 'exit 0')"
  gc alias.log "!$(mkc alias.log 'exit 0')"
  gc core.sshCommand "$(mkc core.sshCommand 'exit 1')"
  gc credential.helper "$(mkc credential.helper 'exit 0')"
  gc remote.origin.uploadpack "$(mkc remote.origin.uploadpack "exec \"$GX/git-upload-pack\" \"\$@\"")"
  gc core.editor "$(mkc core.editor 'exit 0')"
  [ "$1" = partial-ssh ] && gc remote.origin.url "ssh://git@example.invalid/x.git"
  printf '[filter "inc"]\n\tclean = %s\n\tsmudge = %s\n' "$(mkc include.filter.inc.clean cat)" "$(mkc include.filter.inc.smudge cat)" > "$S/inc1.config"
  printf '[diff "inc2"]\n\ttextconv = %s\n' "$(mkc includeIf.diff.inc2.textconv 'cat "$1"')" > "$S/inc2.config"
  gc include.path "$S/inc1.config"
  gc "includeIf.gitdir:$R/.git.path" "$S/inc2.config"
  if [ "$1" = full ]; then
    for f in a.txt b.dat c.flt d.inc e.i2 f.gl g.prc; do printf '%s v3\nfoo\n' "$f" > "$R/$f"; done
  fi
  rm -f "$CD"/*
}

CASES_FULL=( "status" "status --short" "diff" "diff --stat" "diff HEAD~4 HEAD~3" "log -3" "log -p -2 HEAD~3"
  "log --format=sig -3" "log --show-signature -3" "show HEAD~3" "show HEAD~4:b.dat" "blame b.dat" "blame e.i2"
  "ls-files" "ls-tree HEAD" "rev-parse HEAD" "grep -n v2 HEAD~3" "shortlog -s HEAD" "describe --always --dirty"
  "cat-file -p HEAD~3:b.dat" "merge-base HEAD HEAD~1" "name-rev HEAD" "rev-list --count HEAD" "diff-tree -p HEAD~3" "remote" )
CASES_LAZY=( "show C1:a.txt" "diff HEAD~4 HEAD~3" "log -p -2 HEAD~3" "blame a.txt" "cat-file -p C1:b.dat" "grep -n v1 C1" )

run() { # $1 raw|wrap, $2 tty 0|1, rest: git args
  local mode="$1" tty="$2"; shift 2
  local -a cmd envv
  if [ "$mode" = wrap ]; then cmd=("$GUARD" --safe-git "$@"); else cmd=(git "$@"); fi
  envv=(env HOME="$FH")
  case "$SCN" in
    S3) envv+=(GIT_PAGER="$ENV_PAGER" GIT_EXTERNAL_DIFF="$ENV_EXT" GIT_SSH_COMMAND="$ENV_SSH") ;;
    S8) envv+=(GIT_SSH_COMMAND="$ENV_SSH") ;;
    S4) envv+=("GIT_CONFIG_PARAMETERS='core.pager'='$CP_PAGER' 'diff.external'='$CP_EXT'") ;;
  esac
  rm -f "$CD"/*
  if [ "$tty" = 1 ]; then (cd "$R" && "${envv[@]}" script -q /dev/null "${cmd[@]}" < /dev/null) > "$S/out" 2>&1
  else (cd "$R" && "${envv[@]}" "${cmd[@]}" < /dev/null) > "$S/out" 2>&1; fi
  RC=$?
  FIRED="$(ls "$CD" 2>/dev/null | tr '\n' ' ')"
}
pass=0; fail=0; fired_any=""
scenario() { # $1 name, $2 kind, $3 with-process, rest: cases
  SCN="$1"; local kind="$2" proc="$3" c a; shift 3
  setup "$kind" "$proc"
  echo "== $SCN ($kind, process-filter=$proc): WRAPPER (expect no canary) =="
  for c in "$@"; do
    a="${c//C1/$C1}"
    for tty in 0 1; do
      # shellcheck disable=SC2086
      run wrap "$tty" $a
      if [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
      printf '%s %s wrap tty=%s rc=%-3s %-28s canaries: %s\n' "$st" "$SCN" "$tty" "$RC" "$c" "${FIRED:-none}"
    done
  done
  if [ "$kind" != full ]; then
    if GIT_NO_LAZY_FETCH=1 git -C "$R" cat-file -e "$C1:a.txt" 2>/dev/null; then echo "NOTE $SCN c1 blob present before raw controls (lazy-fetch control vacuous)"
    else echo "INFO $SCN c1 blob still missing after all wrapper runs: no lazy fetch happened"; fi
  fi
  echo "== $SCN: RAW git positive controls =="
  for c in "$@"; do
    a="${c//C1/$C1}"
    for tty in 0 1; do
      # shellcheck disable=SC2086
      run raw "$tty" $a
      printf 'raw %s tty=%s rc=%-3s %-28s canaries: %s\n' "$SCN" "$tty" "$RC" "$c" "${FIRED:-none}"
      fired_any="$fired_any $FIRED"
    done
  done
}
scenario S1 full 0 "${CASES_FULL[@]}"
scenario S2 full 1 "status" "diff" "describe --always --dirty" "ls-files"
scenario S3 full 0 "status" "diff" "log -1" "show HEAD~3" "diff HEAD~4 HEAD~3"
scenario S4 full 0 "status" "diff" "log -1" "show HEAD~3" "diff HEAD~4 HEAD~3"
scenario S5 partial 0 "${CASES_LAZY[@]}"
scenario S6 partial-ssh 0 "${CASES_LAZY[@]}"
# S7: no pager.<cmd> and no gpg.openpgp.program, so core.pager and gpg.program are not shadowed
scenario S7 full 0 "log -1" "log --show-signature -3" "status" "show HEAD~3"
# S8: partial clone with ssh promisor URL and inherited GIT_SSH_COMMAND
scenario S8 partial-ssh 0 "show C1:a.txt" "diff HEAD~4 HEAD~3"

SCN=S1; setup full 0
echo "== WRAPPER refusals (expect rc=64, no canary) =="
for c in "diff --ext-diff" "diff --textconv" "log --output=$S/x" "cat-file --filters HEAD:b.dat" "cat-file --textconv HEAD:b.dat" "grep -O cat v2" "grep --open-files-in-pager=cat v2" "status --ignore-submodules=none" "diff --submodule=diff" "ls-files --recurse-submodules" "remote -v" "remote get-url origin" "commit -m x" "config --list" "push" "fetch" "checkout ." "-c core.pager=x log" "--git-dir=x log" "status --output=x"; do
  # shellcheck disable=SC2086
  run wrap 0 $c
  if [ "$RC" -eq 64 ] && [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s refuse rc=%-3s %-36s canaries: %s\n' "$st" "$RC" "$c" "${FIRED:-none}"
done
[ -e "$S/x" ] && { echo "FAIL refused --output still wrote a file"; fail=$((fail+1)); }
echo "== ROUND 6: abbreviated / unknown / forbidden option refusals (expect rc=64, no canary, no file) =="
OPEN="$(mkc open.pager 'exit 0')"
for c in "grep --open=$OPEN foo" "grep --op=$OPEN foo" "grep --open-files=$OPEN foo" "grep -O$OPEN foo" "grep -nO $OPEN foo" "log --out=$S/x6" "log --outp=$S/x6" "show --output=$S/x6 HEAD" "diff --ext" "show --tex HEAD~3" "diff --no-index a.txt b.dat" "grep --untracked foo" "describe --dirty" "log --show-signature -1" "blame --contents a.txt b.dat" "log --unknown-option" "status -sO" "log -n"; do
  # shellcheck disable=SC2086
  run wrap 0 $c
  if [ "$RC" -eq 64 ] && [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s r6-refuse rc=%-3s %-48s canaries: %s\n' "$st" "$RC" "${c//$CB\//}" "${FIRED:-none}"
done
if [ -e "$S/x6" ]; then echo "FAIL a refused output option still wrote a file"; fail=$((fail+1)); else echo "PASS no file written by refused output options"; pass=$((pass+1)); fi
echo "-- raw git positive controls for the abbreviations (real git 2.54 behaviour; expected to fire / write)"
for c in "grep --open=$OPEN foo" "grep --op=$OPEN foo"; do
  # shellcheck disable=SC2086
  run raw 0 $c
  printf 'raw-control rc=%-3s %-40s canaries: %s\n' "$RC" "${c//$CB\//}" "${FIRED:-none}"
  fired_any="$fired_any $FIRED"
done
run raw 0 show --output="$S/x6raw" HEAD
if [ -e "$S/x6raw" ]; then echo "raw-control show --output=FILE wrote the file (positive control)"; else echo "raw-control show --output=FILE wrote nothing"; fi
echo "-- allowed forms still run under the wrapper (expect rc=0, no canary)"
for c in "status --short" "status -sb" "status --porcelain=v1" "diff --stat" "diff --name-only HEAD~1" "log --oneline -3" "log -n 2 --format=%H" "show --stat HEAD" "grep -n foo" "grep -o foo" "ls-files -o --exclude-standard" "rev-parse --abbrev-ref HEAD" "blame -L 1,1 b.dat" "describe --always" "rev-list --count HEAD" "shortlog -sn HEAD" "remote"; do
  # shellcheck disable=SC2086
  run wrap 0 $c
  if [ "$RC" -eq 0 ] && [ -z "$FIRED" ]; then pass=$((pass+1)); st=PASS; else fail=$((fail+1)); st=FAIL; fi
  printf '%s r6-allowed rc=%-3s %-36s canaries: %s\n' "$st" "$RC" "$c" "${FIRED:-none}"
done
echo "== keys exercised by raw git (a key never fired raw is NOT demonstrated by this fixture) =="
for k in $(ls "$CB"); do
  case " $fired_any " in *" $k "*) echo "FIRED-RAW  $k" ;; *) echo "NOT-FIRED  $k" ;; esac
done
echo "SUMMARY safe-git: $pass passed, $fail failed"
