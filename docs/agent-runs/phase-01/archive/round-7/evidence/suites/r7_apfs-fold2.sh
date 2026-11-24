#!/bin/bash
# Round 7: survey of non-ASCII code points that the scratch APFS volume folds onto
# ASCII file names (scratch only). Creates ASCII files a..z, "st", "ff", "fi", "fl",
# "ffi", "ffl" and probes candidate code points.  Usage: bash apfs-fold2.sh <scratch>
D="$1/r7/apfs2"; rm -rf "$D"; mkdir -p "$D"
for n in a b c d e f g h i j k l m n o p q r s t u v w x y z st ff fi fl ffi ffl ss; do : > "$D/n$n"; done
probe() { # $1 label, $2 printf-escaped name suffix
  local nm; nm="n$(printf "$2")"
  if [ -e "$D/$nm" ]; then printf 'FOLDS    %-34s -> %s\n' "$1" "$(cd "$D" && ls | while read -r f; do [ "$f" -ef "$nm" ] && echo "$f"; done)"; else printf 'distinct %s\n' "$1"; fi
}
probe "U+212A KELVIN SIGN"               '\xe2\x84\xaa'
probe "U+017F LONG S"                    '\xc5\xbf'
probe "U+0131 DOTLESS I"                 '\xc4\xb1'
probe "U+0130 I WITH DOT ABOVE"          '\xc4\xb0'
probe "U+FB00 LIGATURE FF"               '\xef\xac\x80'
probe "U+FB01 LIGATURE FI"               '\xef\xac\x81'
probe "U+FB02 LIGATURE FL"               '\xef\xac\x82'
probe "U+FB03 LIGATURE FFI"              '\xef\xac\x83'
probe "U+FB04 LIGATURE FFL"              '\xef\xac\x84'
probe "U+FB05 LIGATURE LONG S T"         '\xef\xac\x85'
probe "U+FB06 LIGATURE ST"               '\xef\xac\x86'
probe "U+00DF SHARP S"                   '\xc3\x9f'
probe "U+1E9E CAPITAL SHARP S"           '\xe1\xba\x9e'
probe "U+FF41 FULLWIDTH a"               '\xef\xbd\x81'
probe "U+0251 LATIN ALPHA"               '\xc9\x91'
probe "U+212B ANGSTROM (->a ring)"       '\xe2\x84\xab'
probe "U+0399 GREEK IOTA"                '\xce\x99'
probe "U+1FBE GREEK PROSGEGRAMMENI"      '\xe1\xbe\xbe'
probe "U+0345 COMBINING YPOGEGRAMMENI"   '\xcd\x85'
probe "e + U+0301 (decomposed e acute)"  'e\xcc\x81'
probe "U+200B ZERO WIDTH SPACE"          'a\xe2\x80\x8b'
probe "U+00AD SOFT HYPHEN"               'a\xc2\xad'
