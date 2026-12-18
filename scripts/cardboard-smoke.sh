#!/usr/bin/env bash
# Disposable Fabric + Cardboard server using the same build as the Paper checks.
set -Eeuo pipefail

MC_VERSION="${1:-26.4}"
FABRIC_LOADER="0.20.1"
FABRIC_INSTALLER="1.1.2"
case "$MC_VERSION" in
  26.3)
    FABRIC_API_VERSION="0.166.2+26.3"
    CARDBOARD_VERSION="26.3.1"
    CARDBOARD_SHA256="3b9d4fee10978c2317ab3232100ddfaedd913f62d620ed59a11d4e8173ab2b68"
    ;;
  26.4)
    FABRIC_API_VERSION="0.169.3+26.4"
    CARDBOARD_VERSION="26.4.1"
    CARDBOARD_SHA256="518486d3156979914e6d65e08733d67fad05c4fbb6cbaf2622fc6ee3667ea8dc"
    ;;
  *) echo "Unsupported Fabric test version $MC_VERSION" >&2; exit 2 ;;
esac
ROOT="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/cloverchat-fabric-$MC_VERSION.XXXXXX")"
echo "=== Fabric $MC_VERSION + Cardboard $CARDBOARD_VERSION ==="
mkdir -p "$ROOT/mods"

curl -fsSL --retry 3 \
  "https://meta.fabricmc.net/v2/versions/loader/$MC_VERSION/$FABRIC_LOADER/$FABRIC_INSTALLER/server/jar" \
  -o "$ROOT/server.jar"
jar tf "$ROOT/server.jar" >/dev/null

curl -fsSL --retry 3 \
  "https://github.com/slyphmp4/Cardboard/releases/download/v$CARDBOARD_VERSION/Cardboard-$CARDBOARD_VERSION.jar" \
  -o "$ROOT/mods/Cardboard-$CARDBOARD_VERSION.jar"
printf '%s  %s\n' "$CARDBOARD_SHA256" "$ROOT/mods/Cardboard-$CARDBOARD_VERSION.jar" | sha256sum --check --strict

FABRIC_API_META="$(curl -fsSL --retry 3 \
  -H 'User-Agent: CloverChat-CI/1.0 (slyphmp4@users.noreply.github.com)' \
  "https://api.modrinth.com/v2/project/P7dR8mSH/version?game_versions=%5B%22$MC_VERSION%22%5D&loaders=%5B%22fabric%22%5D")"
FABRIC_API_URL="$(jq -r --arg v "$FABRIC_API_VERSION" '[.[] | select(.version_number == $v) | .files[] | select(.primary == true)][0].url // empty' <<< "$FABRIC_API_META")"
FABRIC_API_SHA512="$(jq -r --arg v "$FABRIC_API_VERSION" '[.[] | select(.version_number == $v) | .files[] | select(.primary == true)][0].hashes.sha512 // empty' <<< "$FABRIC_API_META")"
test -n "$FABRIC_API_URL"
test -n "$FABRIC_API_SHA512"
test "$FABRIC_API_SHA512" != "null"
curl -fsSL --retry 3 "$FABRIC_API_URL" -o "$ROOT/mods/fabric-api.jar"
printf '%s  %s\n' "$FABRIC_API_SHA512" "$ROOT/mods/fabric-api.jar" | sha512sum --check --strict

bash scripts/server-smoke.sh "$ROOT" "$MC_VERSION" cardboard
