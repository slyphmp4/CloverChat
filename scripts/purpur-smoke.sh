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
meta="$("${fetch[@]}" "$url")"
jq -e '.version=="26.4" and (.build|tonumber)==2667' <<< "$meta"
"${fetch[@]}" "$url/download" -o "$root/server.jar"
md5="$(jq -er '.md5' <<< "$meta")"
printf '%s  %s\n' "$md5" "$root/server.jar" | md5sum --check --strict
sha256sum "$root/server.jar"
bash scripts/server-smoke.sh "$root" "$version" purpur
