#!/usr/bin/env bash
# Common lifecycle checks. Called with a fresh server directory and a verified server.jar.
set -Eeuo pipefail
root="$1"
version="$2"
platform="$3"
db_profile=LOCAL-SQLITE
db_mode=LOCAL
if [[ ${CLOVERCHAT_TEST_DATABASE:-sqlite} == mysql ]]; then
  db_profile=REMOTE-MYSQL
  db_mode=REMOTE
fi
plugin_version="$(sed -n 's/^pluginVersion=//p' gradle.properties)"
mkdir -p "$root/plugins/CloverChat"
cp build/libs/CloverChat.jar "$root/plugins/CloverChat.jar"
cat > "$root/plugins/CloverChat/config.yml" <<EOF
language: en
censor:
  words: [LegacyRule]
update-checker:
  enabled: false
local-chat:
  radius: 128
mention:
  sound: "cloverchat:ci_mention"
group-chat:
  enabled: true
  channels:
    test:
      enabled: true
      prefix: "@test "
      send-permission: ""
      view-permission: "cloverchat.test.restricted"
message-inspector:
  enabled: true
  database:
    mode: $db_mode
    remote:
      host: 127.0.0.1
      port: 13306
      username: clover
      password: fixture-only
      database: cloverchat
      ssl-mode: REQUIRED
  writer:
    flush-interval-ticks: 1200
    batch-size: 10
proxy-sync:
  enabled: true
  transport: REDIS
  server-id: ci-$platform
  shared-secret: ci-only-secret-012345678901234567890123456789
  redis:
    mode: STANDALONE
    channel: cloverchat:test:$platform
    username: clover
    password: test-only-password
    standalone:
      host: 127.0.0.1
      port: 16379
EOF
printf 'eula=true\n' > "$root/eula.txt"
cat > "$root/server.properties" <<'EOF'
online-mode=false
white-list=true
enforce-secure-profile=false
server-ip=127.0.0.1
server-port=25565
network-compression-threshold=-1
view-distance=2
simulation-distance=2
difficulty=peaceful
level-type=minecraft:flat
generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}
EOF
# Offline UUIDs for the only two test clients on the loopback interface.
cat > "$root/whitelist.json" <<'EOF'
[
  {"uuid":"455890f5-44f7-3f63-8f52-2aa8027144de","name":"CloverOne"},
  {"uuid":"5757094a-4b7c-3f01-92a4-10f9c8e7cea1","name":"CloverTwo"}
]
EOF
log="$root/server.log"
mkfifo "$root/console-in"
(cd "$root" && exec java -Xms512M -Xmx2G -jar server.jar nogui < console-in > server.log 2>&1) &
pid=$!
exec 3>"$root/console-in"
cleanup() {
  if kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
  fi
  tail -n 180 "$log"
}
trap cleanup EXIT

wait_for() {
  local marker="$1" count="$2" seconds="$3"
  for ((i=0; i<seconds; i++)); do
    if [[ $(grep -Fc "$marker" "$log" || true) -ge "$count" ]]; then return 0; fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 1
  done
  echo "Missing marker ($count): $marker" >&2
  return 1
}

wait_for 'Done (' 1 240
grep -Fq "[CloverChat] Enabling CloverChat v$plugin_version" "$log"
wait_for '[Redis] Connected: STANDALONE' 1 30
wait_for "[MessageInspector] Database connection is ready ($db_profile)" 1 20
if [[ $version == 26.4 ]]; then
  if [[ $platform == cardboard ]]; then
    grep -Fq 'AsyncPlayerChatEvent (Fabric/Cardboard)' "$log"
    if grep -Eq '\[CloverChat\].*org\.bukkit\.event\.player\.PlayerChatEvent' "$log"; then
      echo 'Legacy chat listener registered on Cardboard 26.4' >&2
      exit 1
    fi
  fi
  dict="$root/plugins/CloverChat/dictionaries"
  for file in ru-profanity ru-rude ru-insults en-profanity en-insults custom exceptions; do
    test -s "$dict/$file.txt"
  done
  wait_for '[Censor] Activated' 1 10
  python3 -u scripts/chat-smoke.py
  printf 'CloverReload\nAllowedRule\n' >> "$dict/custom.txt"
  printf 'AllowedRule\n' >> "$dict/exceptions.txt"
  cp "$dict/custom.txt" "$root/expected-custom.txt"
  # A malformed localization on the disposable server must survive a reload unchanged.
  lang="$root/plugins/CloverChat/langs/en"
  printf 'malformed: [\n' > "$root/invalid.yml"
  cp "$root/invalid.yml" "$lang/hovers.yml"
  printf '\n# Local customization\n' >> "$lang/messages.yml"
  cp "$lang/messages.yml" "$root/messages-before.yml"
  printf 'cloverchatreload confirm\n' >&3
  wait_for '[Redis] Connected: STANDALONE' 2 30
  wait_for "[MessageInspector] Database connection is ready ($db_profile)" 2 20
  grep -Fq 'Cannot read hovers.yml' "$log"
  cmp "$root/invalid.yml" "$lang/hovers.yml"
  cmp "$root/messages-before.yml" "$lang/messages.yml"
  echo "Localization files preserved after reload"
  wait_for '[Censor] Activated' 2 15
  cmp "$root/expected-custom.txt" "$dict/custom.txt"
  # With a 60-second flush interval these 11 rows must span two batches on reload.
  if [[ $db_mode == REMOTE ]]; then
    docker exec -e MYSQL_PWD=fixture-only cloverchat-mysql mysql --default-character-set=utf8mb4 -uclover -NB -r cloverchat \
      -e 'SELECT JSON_ARRAY(chat_mode,raw_input,view_permission,HEX(raw_input)) FROM cloverchat_message_audit' > "$root/rows.jsonl"
  fi
  python3 - "$root" "$db_mode" <<'PY'
import json, pathlib, sqlite3, sys
root = pathlib.Path(sys.argv[1])
plugin = root / "plugins/CloverChat"
if sys.argv[2] == "REMOTE":
    rows = []
    for line in (root / "rows.jsonl").read_text(encoding="utf-8").splitlines():
        mode, message, permission, encoded = json.loads(line)
        assert message.encode("utf-8") == bytes.fromhex(encoded), (message, encoded)
        rows.append((mode, message, permission))
else:
    path = plugin / "storage/message-inspector.db"
    with sqlite3.connect(path.as_uri() + "?mode=ro", uri=True) as db:
        rows = db.execute("SELECT chat_mode,raw_input,view_permission FROM cloverchat_message_audit").fetchall()
assert len(rows) == 11, rows
assert {row[1] for row in rows if row[1].startswith('AuditBatch')} == {f'AuditBatch{n}' for n in range(8)}, rows
assert {row[0] for row in rows} == {"GLOBAL", "LOCAL", "GROUP"}, rows
assert ("GLOBAL", "!GlobalCheck 🍀 pizdec", "") in rows, rows
assert all("PrivateCheck" not in row[1] for row in rows), rows
assert ("GROUP", "@test RestrictedCheck @CloverTwo б.л.я.т.ь", "cloverchat.test.restricted") in rows, rows
backups = [json.loads(line) for f in (plugin / "backups/message-inspector").glob("*.jsonl")
           for line in f.read_text().splitlines()]
assert sorted(entry["message_raw"] for entry in backups) == sorted(row[1] for row in rows), backups
assert any("pizdec" in entry["message_raw"] and "p****c" in entry["message_final"] for entry in backups)
global_id, = [entry["message_id"] for entry in backups if entry["chat_mode"] == "GLOBAL"]
(root / "inspect-id").write_text(global_id)
print(sys.argv[2], "audit and JSONL backup verified after reload")
PY
  # Reload clears the recent-ID cache. This lookup must reach the database.
  printf 'cloverchat inspect %s\n' "$(cat "$root/inspect-id")" >&3
  wait_for 'Raw:' 1 15
  grep -Eq 'Raw:.*!GlobalCheck 🍀' "$log"
  echo "Message Inspector verified through the server console"
  wait_for 'Final:' 1 10
  grep -F 'Final:' "$log" | grep -Fq 'p****c'
  # A subsequent malformed file must retain the successful custom snapshot.
  printf '\303\050' > "$dict/custom.txt"
  printf 'cloverchatreload confirm\n' >&3
  wait_for '[Censor] Reload rejected. Previous rules retained.' 1 15
  wait_for '[Redis] Connected: STANDALONE' 3 30
  python3 -u scripts/chat-smoke.py --reloaded
fi
printf 'stop\n' >&3
wait "$pid"
grep -Fq "[CloverChat] Disabling CloverChat v$plugin_version" "$log"
if grep -Eiq 'Error occurred while (loading|enabling|disabling) CloverChat|Could not load.*CloverChat|NoClassDefFoundError|NoSuchMethodError|AbstractMethodError|UnsupportedClassVersionError|LinkageError|\[CloverChat\].*(generated an exception|Message audit .*failed)' "$log"; then
  exit 1
fi
grep -E '\[CloverChat\] (Enabling|Disabling)|\[Redis\] Connected|\[MessageInspector\] Database|Done \(|Чат режим' "$log"
trap - EXIT
exec 3>&-
