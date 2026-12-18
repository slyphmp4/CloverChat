#!/usr/bin/env bash
# The experimental Purpur build for the same Minecraft protocol as Paper 26.4.
set -Eeuo pipefail
version="$1"
[[ $version == 26.4 ]]
build=2667
root="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/cloverchat-purpur-$version.XXXXXX")"
echo "=== Purpur $version build $build ==="
url="https://api.purpurmc.org/v2/purpur/$version/$build"
fetch=(curl -fsSL --retry 3 --connect-timeout 20 --max-time 180
  -A "CloverChat-CI/1.13.0 (slyphmp4@users.noreply.github.com)")
"${fetch[@]}" "$url/download" -o "$root/server.jar"
sha='0a0720b1cb2f372c6f4c9019b390e5eb38fbfa30a222c6e79798ccd571733b03'
printf '%s  %s\n' "$sha" "$root/server.jar" | sha256sum --check --strict
bash scripts/server-smoke.sh "$root" "$version" purpur
