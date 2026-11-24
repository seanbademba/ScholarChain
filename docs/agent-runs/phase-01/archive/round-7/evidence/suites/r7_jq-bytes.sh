#!/bin/bash
# Round 7: what jq (the hooks' JSON decoder) does with invalid UTF-8 inside a JSON
# string, and with a lone surrogate escape. Scratch only; prints bytes with od.
echo "jq: $(jq --version)"
printf '{"c":"a\xffb"}' | jq -r .c | od -An -tx1
printf '{"c":"a\\ud800b"}' | jq -r .c | od -An -tx1
printf '{"c":"a\xe2\x80\x93b"}' | jq -r .c | od -An -tx1
