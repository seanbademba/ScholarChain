#!/usr/bin/env bash
# Offline self-test for fetch_dblp.sh. Puts a fake `curl` first on PATH inside a mktemp directory and
# uses a SCHOLARCHAIN_DATASET_CACHE inside it. Never touches the network or the real cache.
# Exit 0 = every case behaved as expected, 1 = at least one failed.
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(mktemp -d "${TMPDIR:-/tmp}/fetch-dblp-test.XXXXXX")" || { echo "FAIL cannot create temp dir"; exit 1; }
trap 'cd / && find "$ROOT" -depth -delete' EXIT
mkdir "$ROOT/bin"
head -c 3000 /dev/zero | tr '\0' 'a' > "$ROOT/remote.bin"
# Fake curl: behaviour chosen by SHIM_MODE. Asserts the script passes --fail and --max-filesize on ranges.
cat > "$ROOT/bin/curl" <<'SHIM'
#!/usr/bin/env bash
head=0; D=""; O=""; R=""; MF=""; FAILF=0; URL=""
while (( $# )); do
  case "$1" in
    -I) head=1;; -D) D="$2"; shift;; -o) O="$2"; shift;; -r) R="$2"; shift;;
    --max-filesize) MF="$2"; shift;; --fail) FAILF=1;;
    -m|-A) shift;;
    http*) URL="$1";;
  esac; shift
done
SIZE=$(wc -c < "$SHIM_REMOTE" | tr -d ' ')
if (( head )); then printf 'HTTP/1.1 200 OK\r\nContent-Length: %s\r\nLast-Modified: %s\r\n\r\n' "$SIZE" "$SHIM_LM"; exit 0; fi
case "$URL" in
  *.md5) echo "deadbeef" > "$O"; exit 0;;
  *.dtd) echo "<!-- dtd -->" > "$O"; exit 0;;
esac
if [[ $FAILF != 1 || -z "$MF" ]]; then echo "shim: range request without --fail/--max-filesize" >&2; exit 2; fi
s=${R%-*}; e=${R#*-}; len=$((e - s + 1))
if [[ "$MF" != "$len" ]]; then echo "shim: --max-filesize $MF != range length $len" >&2; exit 2; fi
body() { tail -c +$((s + 1)) "$SHIM_REMOTE" | head -c "$1"; }
case "$SHIM_MODE" in
  ok)      printf 'HTTP/1.1 206 Partial Content\r\nContent-Range: bytes %s-%s/%s\r\n\r\n' "$s" "$e" "$SIZE" > "$D"; body "$len" > "$O";;
  full200) printf 'HTTP/1.1 200 OK\r\nContent-Length: %s\r\n\r\n' "$SIZE" > "$D"; cat "$SHIM_REMOTE" > "$O";;
  badcr)   printf 'HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 1-%s/%s\r\n\r\n' "$len" "$SIZE" > "$D"; body "$len" > "$O";;
  short)   printf 'HTTP/1.1 206 Partial Content\r\nContent-Range: bytes %s-%s/%s\r\n\r\n' "$s" "$e" "$SIZE" > "$D"; body "$((len - 10))" > "$O";;
  err416)  printf 'HTTP/1.1 416 Range Not Satisfiable\r\n\r\n' > "$D"; exit 22;;
  err503)  printf 'HTTP/1.1 503 Service Unavailable\r\n\r\n' > "$D"; exit 22;;
esac
exit 0
SHIM
chmod +x "$ROOT/bin/curl"

FAILS=0; CASES=0
# run_case NAME MODE WANT_EXIT WANT_BYTES [PREFIX_BYTES] [LAST_MODIFIED] [KEEP_CACHE]
run_case() {
  local name="$1" mode="$2" want="$3" wantb="$4" pb="${5:-1000}" lm="${6:-Tue, 24 Nov 2026 00:53:55 GMT}" keep="${7:-0}"
  local got gb=0 leftover
  CASES=$((CASES + 1))
  if [[ "$keep" != 1 ]]; then rm -rf "$ROOT/cache"; mkdir "$ROOT/cache"; fi
  PATH="$ROOT/bin:$PATH" SCHOLARCHAIN_DATASET_CACHE="$ROOT/cache" SHIM_REMOTE="$ROOT/remote.bin" SHIM_MODE="$mode" SHIM_LM="$lm" \
    bash "$HERE/fetch_dblp.sh" --prefix-bytes "$pb" >"$ROOT/out.txt" 2>&1; got=$?
  if [[ -f "$ROOT/cache/dblp.xml.gz.prefix" ]]; then gb=$(wc -c < "$ROOT/cache/dblp.xml.gz.prefix" | tr -d ' '); fi
  leftover=$(ls "$ROOT/cache" | grep -c '\.new$\|\.hdr$' || true)
  if [[ "$got" == "$want" && "$gb" == "$wantb" && "$leftover" == 0 ]]; then echo "PASS  $name (exit $got, prefix bytes $gb)"
  else echo "FAIL  $name (exit $got want $want; prefix bytes $gb want $wantb; leftover tmp $leftover)"; tail -n 4 "$ROOT/out.txt"; FAILS=$((FAILS + 1)); fi
}
run_case "a: correct 206 with matching Content-Range accepted" ok 0 1000
run_case "b: 200 full body rejected, nothing appended"        full200 3 0
run_case "c: 206 with wrong Content-Range rejected"           badcr 3 0
run_case "d: 206 short body rejected"                         short 3 0
run_case "e1: HTTP 416 rejected"                              err416 3 0
run_case "e2: HTTP 503 rejected"                              err503 3 0
run_case "f1: initial prefix (1000 bytes)"                    ok 0 1000
run_case "f2: Last-Modified changed, resume rejected"         ok 4 1000 2000 "Wed, 25 Nov 2026 01:00:00 GMT" 1
run_case "g: resume with unchanged remote appends"            ok 0 2000 2000 "Tue, 24 Nov 2026 00:53:55 GMT" 1
CASES=$((CASES + 1))
if head -c 2000 "$ROOT/remote.bin" | cmp -s - "$ROOT/cache/dblp.xml.gz.prefix"; then echo "PASS  g2: resumed prefix equals remote bytes"; else echo "FAIL  g2: content mismatch"; FAILS=$((FAILS + 1)); fi
echo
if (( FAILS == 0 )); then echo "FETCH-DBLP TEST RESULT: PASS ($CASES cases)"; exit 0; else echo "FETCH-DBLP TEST RESULT: FAIL ($FAILS failing of $CASES)"; exit 1; fi
