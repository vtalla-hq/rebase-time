#!/usr/bin/env bash
# Rebuilds src/test/resources/reference-transitions.txt.gz: what IANA's own zic and zdump say
# about every zone in every bundled release. Needs gcc, make, curl and python3 (run in WSL/Linux).
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
code=2026f
code_sha=5a18da01393679ef2559214dc687563f7f3d05691f6f58b7fbc0166f3e796cd6
curl -sfo "$work/tzcode.tar.gz" "https://data.iana.org/time-zones/releases/tzcode$code.tar.gz"
echo "$code_sha  $work/tzcode.tar.gz" | sha256sum -c -
mkdir "$work/code"
tar xzf "$work/tzcode.tar.gz" -C "$work/code"
tar xzf "$here/src/main/resources/tzdata/tzdata$code.tar.gz" -C "$work/code"
make -s -C "$work/code" zic zdump >/dev/null
for tar in "$here"/src/main/resources/tzdata/tzdata*.tar.gz; do
  release=$(basename "$tar" .tar.gz); release=${release#tzdata}
  mkdir -p "$work/src/$release"
  tar xzf "$tar" -C "$work/src/$release"
  (cd "$work/src/$release" && "$work/code/zic" -b fat -d "$work/zi/$release" \
    africa antarctica asia australasia europe northamerica southamerica etcetera factory backward)
done
python3 -I "$here/tools/reference.py" "$work/code/zdump" "$work/zi" \
  "$here/src/test/resources/reference-transitions.txt.gz"
