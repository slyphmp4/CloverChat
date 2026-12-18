# CloverChat 1.12.0 on Minecraft 26.4

## Upgrade

1. Stop the server and back up the existing plugin JAR, `plugins/CloverChat/`
   and any external audit database.
2. Replace the old CloverChat JAR in `plugins/`. Keep a single copy and start
   the Minecraft 26.4 server with Java 25. On Fabric, install matching Fabric API
   and Cardboard releases in `mods/`.
3. Check that CloverChat enables once and that the configured database and
   sync transport connect. Test local chat, global chat, a private message and
   any restricted channel with two accounts before opening the server.

The update keeps the existing audit schema and configuration keys. SQLite is
the default. For remote storage, check server compatibility with
[MySQL Connector/J 26.10](https://dev.mysql.com/doc/connector-j/en/connector-j-versions.html)
before deployment. The test target is MySQL 8.4 with TLS. Keep SQLite and
backup paths inside the plugin data folder without symlinks. Invalid paths
fall back to the default location only if it passes the same checks.
Malformed language files are preserved on disk. Check the log for a warning
and fix the YAML before reloading.

For proxy sync, use unique server IDs matching `[A-Za-z0-9][A-Za-z0-9_.-]{0,23}`
and a random shared secret of at least 32 UTF-8 bytes. Check IDs after
normalization. A leading punctuation mark adds a prefix and long IDs are
truncated. The per-session cache keeps IDs for the configured retention or
the packet lifetime plus clock tolerance, whichever is longer. At capacity
the receiver drops new messages until a slot expires. Reloading resets the
in-memory cache. Update all backends for consistent permission checks.

## Reproducible checks

Run `./gradlew clean build --no-daemon --dependency-verification=strict` with
JDK 25. The main sources target Paper 1.16.5 and Java 11 bytecode. The plugin
keeps `api-version: 1.16`. Separate Java 25 tasks compile those sources against
each Paper API below. The server supplies the API classes at runtime.

| Minecraft | Server | Storage | Coverage |
| --- | --- | --- | --- |
| 26.2 | Paper 135 | SQLite | Startup and shutdown |
| 26.3 | Paper 277 | SQLite | Startup and shutdown |
| 26.3 | Fabric API 0.166.2 + Cardboard 26.3.1 | SQLite | Startup and shutdown |
| 26.4 | Paper 71 (alpha) | SQLite and MySQL 8.4 in separate runs | Two clients and reload |
| 26.4 | Fabric API 0.169.3 + Cardboard 26.4.1 | SQLite | Two clients and reload |

[CI](../.github/workflows/ci.yml) runs Redis integration tests with ACLs,
verified TLS, Sentinel and Cluster. It checks the SHA-256 of one packaged JAR
before each server run and verifies Redis and database connections. The Fabric
tests use Loader 0.20.1. On Cardboard for 26.4, CloverChat listens to
`AsyncPlayerChatEvent` without registering the deprecated `PlayerChatEvent`
fallback. The 26.3 fallback stays in place.

The [client test](../scripts/chat-smoke.py) uses two whitelisted loopback
clients on protocol 778. It checks delivery counts, channel permissions,
mention sounds, private messages and a cooldown. After a reload, CI compares
11 messages across two batches with JSONL backups, verifies four-byte Unicode
and checks that private messages are absent. The reload clears cached records.
CI then retrieves the global message by ID through `/cloverchat inspect`.
It also checks that a malformed localization and a complete customized
localization survive the reload.

The server scripts use disposable worlds, offline loopback networking,
Python 3.11+ and the fixtures from CI. They set `eula=true` in the temporary
server directories. Only run them if you accept the Minecraft EULA.

## Checks for a staging server

Use the production plugin mix to check PlaceholderAPI expansions, badges,
chat formatting and hover actions. Verify signed delivery between separate
backends through your actual Redis or Velocity setup. The automated server
matrix excludes Folia, online authentication and external plugins beyond
the listed dependencies. Paper 71 is an alpha build for Minecraft 26.4.
