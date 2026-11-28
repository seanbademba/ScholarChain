#!/bin/bash
set -euo pipefail
scratch="$(cd "$(dirname "$0")" && pwd -P)"
export PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin
cd "$scratch/build"
shasum -a 256 -c "$scratch/evidence/rpm.sha256"
/opt/homebrew/bin/python3 - aws-publishing.asc <<'PY'
import base64
import hashlib
import pathlib
import sys

key = pathlib.Path(sys.argv[1]).read_text()
assert key.startswith("-----BEGIN PGP PUBLIC KEY BLOCK-----")
body = key.split("\n\n", 1)[1].split("-----END PGP PUBLIC KEY BLOCK-----", 1)[0]
binary = base64.b64decode("".join(line for line in body.splitlines() if not line.startswith("=")), validate=True)
# Decode the AWS publishing key's new-format tag 6 and two-octet length.
assert binary[0] == 0xC6 and 192 <= binary[1] <= 223 and binary[3] == 4
length = ((binary[1] - 192) << 8) + binary[2] + 192
assert len(binary) >= length + 3
fingerprint_input = bytes([0x99]) + length.to_bytes(2, "big") + binary[3:length + 3]
fingerprint = hashlib.sha1(fingerprint_input).hexdigest().upper()
assert fingerprint == "98BCF336A3BE53B734E967C52E5BF49BD940F624", fingerprint
print("AWS OpenPGP v4 primary key fingerprint:", fingerprint)
PY
/usr/bin/env -i PATH="$PATH" /usr/local/bin/docker --config "$scratch/docker-config" --host "unix://$HOME/.docker/run/docker.sock" \
  run --rm --pull never --network none --platform linux/arm64 \
  --mount "type=bind,source=$scratch/build,target=/pkg,readonly" \
  "$(cat "$scratch/evidence/base-image.txt")" /bin/sh -ec \
  'rpm --import /pkg/aws-publishing.asc; rpm -Kv /pkg/emulator.rpm'
