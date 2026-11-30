#!/usr/bin/env bash
set -euo pipefail
umask 077
if [[ $# != 1 || $1 != *.zip || -e $1 || -L $1 ]]; then
  printf 'Usage: %s <new-output.zip>\n' "$0" >&2
  exit 64
fi
source_dir="$(cd -- "$(dirname -- "$0")" && pwd -P)"
python="$(command -v python3)"
scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT
mkdir -p "$scratch/home" "$scratch/tmp"
# Do not load the operator's pip settings, caches or credentials.
env -i PATH="$PATH" HOME="$scratch/home" TMPDIR="$scratch/tmp" \
  PIP_CONFIG_FILE=/dev/null "$python" -B -m pip --disable-pip-version-check --no-cache-dir \
  install --index-url https://pypi.org/simple --only-binary=:all: \
  --platform manylinux2014_aarch64 --python-version 3.12 --implementation cp --abi cp312 \
  --target "$scratch/site" --no-compile --require-hashes -r "$source_dir/requirements.lock"
"$python" -B - "$scratch/site" "$source_dir/src" "$scratch/final.zip" "$1" <<'PY'
from pathlib import Path
import hashlib
import shutil
import stat
import sys
import zipfile

site, sources, staged, output = map(Path, sys.argv[1:])
files = {}
for root in (site, sources):
    for path in root.rglob("*"):
        relative = path.relative_to(root)
        if (
            not path.is_file() or "__pycache__" in relative.parts
            or path.suffix == ".pyc" or relative.parts[0] == "bin"
            or (
                path.parent.name.endswith(".dist-info")
                and path.name in {"INSTALLER", "RECORD", "REQUESTED", "direct_url.json"}
            )
        ):
            continue
        name = relative.as_posix()
        if name in files:
            raise RuntimeError(f"duplicate Lambda bundle entry: {name}")
        files[name] = path

# Stored entries avoid compression-version differences between build hosts.
with zipfile.ZipFile(staged, "w", compression=zipfile.ZIP_STORED) as archive:
    for name, path in sorted(files.items()):
        entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
        entry.create_system = 3
        entry.external_attr = (stat.S_IFREG | 0o644) << 16
        archive.writestr(entry, path.read_bytes())
if staged.stat().st_size > 50 * 1024 * 1024:
    raise RuntimeError("Lambda bundle exceeds 50 MiB")
with staged.open("rb") as stream:
    digest = hashlib.file_digest(stream, "sha256").hexdigest()
with output.open("xb") as destination, staged.open("rb") as stream:
    shutil.copyfileobj(stream, destination)
print(f"SHA256 {digest}  {output}")
PY
