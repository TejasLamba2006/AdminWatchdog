# Repository Guidelines

## Project Overview
AdminWatchdog reports Minecraft admin activity (commands, gamemode changes, creative-inventory takes/drops, vanish toggles) to a Discord webhook. It also keeps a SQLite audit log (`/adminwatchdog history <player> [limit]`, default 10, clamped to 1-50) and an optional `commands.log`.

Two independent builds share behaviour but no code:

| Build | Location | Tool | Targets |
|---|---|---|---|
| Paper/Folia plugin | repo root, `src/` | Maven | Paper 26.2, 26.3, 26.4.x; Folia 26.2, 26.3 |
| Fabric server mod | `fabric/` | Gradle + Loom | Minecraft 26.3, 26.4.x |

A behaviour change usually has to be made in both. License is proprietary: no source reuse or modification, compiled jar redistributable only unmodified with `LICENSE`; outside code PRs are not accepted.

## Architecture & Data Flow
No DI framework. The entry class owns the managers and exposes getters; everything else reaches them through it (`plugin.getConfigManager()`, or `AdminWatchdogMod` statics on Fabric).

```
Paper:  Bukkit event -> CommandListener --\
Fabric: mixin -> static CommandMonitor ----> gates (ConfigManager) -> DiscordManager (webhook)
                                                                   -> AuditLogStorage (SQLite + commands.log)
```

Both construct `ConfigManager` -> `DiscordManager` -> `UpdateChecker` -> `AuditLogStorage`; later ones depend on earlier ones.

**Gate order for player commands** (`CommandListener`):
1. Custom response: needs no bypass permission and an eligible player (all-commands, op, or a monitored permission). If it matches and `suppress-normal-logging` is on, processing stops here.
2. Blacklist.
3. Normal monitoring: bypass permission, `//` WorldEdit, `monitoring.by-plugin`, all-commands, op, configured permissions.

Console commands: console-monitoring switch, custom response, blacklist.

### Paper plugin (`com.github.tejaslamba2006.adminwatchdog`)
- `AdminWatchdog`: lifecycle, optional-integration probes, bStats. An exception in `onEnable` disables the plugin.
- `CommandListener`: all event hooks. Creative drop-to-pickup tracking is keyed by `Item.getUniqueId()` and expires after `creative-item-drops.tracking-duration`; a pickup by the dropper is ignored.
- `ConfigManager`: config and messages, migration, alias expansion, custom-response matcher, placeholder constants (`%time%`, `%player%`, `%command%`, `%sender%`).
- `DiscordManager`: webhook JSON, mentions, batching, HTTP 429 backoff.
- `AuditLogStorage`: table `audit_log(id, ts, player, type, detail)` in `adminwatchdog.db`, retention, `commands.log` appends and rotation (`rotate`, same code in both projects). `logging.log-file-format` is in the config but nothing reads it.
- `VanishListener`: SuperVanish/PremiumVanish and EssentialsX, in nested handler classes.
- `UpdateChecker` (Modrinth API), `Commands`, `MinecraftApiHelper` (item names and image URLs).

### Fabric mod (`...adminwatchdog.fabric`)
- `AdminWatchdogMod` starts services at `SERVER_STARTING` and stops them at `SERVER_STOPPING`. `fabric.service` holds ports of the Paper managers plus `YamlConfig` and `MiniText` (a subset of MiniMessage). Config lives in `config/adminwatchdog/`.
- Hooks: `CommandsMixin` (`performCommand`), `ServerPlayerMixin` (`setGameMode`, `drop`), `ServerGamePacketListenerImplMixin` (`handleSetCreativeModeSlot`), `ItemEntityMixin` (`playerTouch`).
- `fabric/src/mc26_3` and `fabric/src/mc26_4` hold what differs per Minecraft version (`CommandsMixin`, `CommandCompat`). `build.gradle` picks one from `minecraft_version`; anything not starting with `26.4` gets `mc26_3`. Change both together, and add a directory when a Minecraft update breaks a hook.

Intentional differences from Paper:
- No vanish integration (so no `monitoring.vanish-changes` key) and no bStats.
- `monitoring.by-plugin` and `%plugin%` only work for commands typed as `modid:command`.
- Only the server console and RCON count as console; command blocks and functions are ignored.
- Creative `take`/`place`/`drop` labels are guesses on both platforms and can disagree.

## Key Directories
- `src/main/java/...`, `src/main/resources/`: Paper plugin.
- `fabric/src/main/`: Fabric code shared by all versions; `fabric/src/mc26_*/`: per-version code; `fabric/src/gametest/`: real-client tests.
- `folia-test-server/`: local manual-test server (gitignored).
- Ignore: `graphify-out/`, `graft/`, `bin/`, `.omc/`, `.remember/`, `hs_err_pid*.log`, `pom.xml.versionsBackup`.

## Development Commands
`JAVA_HOME` must point to JDK 25 for both builds.

```bash
# Paper -> target/AdminWatchdog.jar
mvn clean package
mvn clean package -Dpaper.api.version=<paper-api-version>   # compile against another Paper API

# Fabric -> fabric/build/libs/AdminWatchdog-Fabric-<version>+mc<minecraft>.jar
cd fabric
gradle build                                                                      # 26.3 (default)
gradle build -Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1       # one jar per Minecraft version
```

Use an installed `gradle` (9.8.2 works): there is no wrapper, although a comment in `fabric/gradle.properties` mentions `./gradlew`. No lint, format, or CI configuration exists.

## Code Conventions & Common Patterns
**Threading**
- Paper must stay Folia-safe: use `getAsyncScheduler()` for background work, `getGlobalRegionScheduler()` for console and global work, `player.getScheduler()` for anything touching a player. `getServer().getScheduler()` throws on Folia.
- Discord HTTP and database/file work each run on their own single-thread daemon executor (`AdminWatchdog-Discord`, `AdminWatchdog-AuditLog`). Send all DB access through the audit executor; a second thread brings back "database is locked". Both get up to 5s to drain on shutdown.
- Read Bukkit objects on the calling thread. `DiscordManager.sendEmbed` clones the `ItemStack` and builds the JSON before handing off.
- Fabric returns to the server thread with `MinecraftServer.execute()`. Packet handlers run first on the network thread and are then re-queued, so a HEAD hook on one needs the `isSameThread()` guard used in `ServerGamePacketListenerImplMixin`, or events are logged twice.

**Config and messages**
- `/adminwatchdog reload` re-reads both files, recompiles custom-response patterns, and restarts Discord batching. State derived from config must be rebuilt there too.
- New config key: add it to both `config.yml` files, then bump `config-version` in both and `CURRENT_CONFIG_VERSION` in both `ConfigManager` classes (all currently 6). Migration adds missing keys and keeps user values.
- User-facing text goes in both `messages.yml` files and is read with `getMessage`/`getMessageComponent`. Missing keys merge on load with no version bump. A key that is absent from the shipped file is posted to Discord as `Message not found: ...`.

**Command matching** (`ConfigManager.findMatchingCustomResponse`)
- Case-insensitive. More words win; at equal word count, patterns with `*` or comparators win. `*` matches one argument; `>`, `<`, `>=`, `<=`, `==` compare numbers.
- Typed and canonical alias forms are both tried (`/lp` and `/luckperms`), except for `//` commands.
- The legacy flat `custom-responses` layout is a fallback for players only.

**Permissions**
- Bypass nodes: `adminwatchdog.bypass.{commands,creative,customresponses,gamemode}`. Commands and update notices: `adminwatchdog.{reload,history,update.check,update.notify}`.
- On Fabric these go through the Fabric permission API; bypass nodes default to denied.

**Error handling**
- Monitoring must never break the server: Fabric hooks catch and log `Throwable`, and Discord warnings are throttled to one per 30s.
- DB and file write failures are only logged when debug is on. Turn debug on before concluding that logging works.
- `MinecraftApiHelper.getCustomName` returns `""` on failure and callers read that as "no custom name".

**Optional plugins**: register SuperVanish and EssentialsX handlers only after the `Class.forName` probe, so their classes never load when the plugin is absent.

**Naming**: mixin handler methods are prefixed `adminwatchdog$`.

## Important Files
- `pom.xml`, `src/main/resources/plugin.yml` (commands, permission tree, soft dependencies).
- `src/main/resources/{config,messages}.yml` and their copies in `fabric/src/main/resources/`.
- `fabric/build.gradle`, `fabric/gradle.properties`, `fabric/src/main/resources/{fabric.mod.json,adminwatchdog.mixins.json}`.
- `CHANGELOG.md`: technical (class names, root cause).
- `modrinith.md` (sic): the exact Modrinth project description, in plain language. After editing it, paste it into the project's description settings.
- `README.md` and `modrinith.md` both list supported versions, defaults, and permissions. Update them when those change. The version numbers in the image at the top of `modrinith.md` are part of the picture.
- `CLAUDE.md` only imports this file.

## Runtime/Tooling Preferences
- Java 25, Maven for the plugin, Gradle for the mod. Do not merge the builds.
- Shade relocates only `org.bstats`. Leave `sqlite-jdbc` unrelocated, because relocation breaks its native loader.
- Mixins use `defaultRequire: 1`, so a hook that no longer matches fails at load instead of silently doing nothing.
- The Fabric entrypoint is `main`, not `server`, so the mod also loads in the client gametest JVM.

**Release**
1. Bump the version: plugin in `pom.xml` and `src/main/resources/plugin.yml`, mod in `mod_version` in `fabric/gradle.properties`. Either can be released alone. Both share one Modrinth project, and `UpdateChecker` in 1.5.0 and older takes the newest `release` of any loader. When releasing both, publish the Paper jar last, so those servers are pointed at a Paper file.
2. Update `CHANGELOG.md`, and the version tables in `README.md` and `modrinith.md`.
3. Commit, and check that `git status --short src fabric pom.xml` lists no source changes, so the published jars can be rebuilt from git.
4. Build the plugin jar and one Fabric jar per Minecraft version.

**Commits**: prefixes such as `feat:`, `fix(fabric):`, `docs:`, `build:`, `test:`. Never add a `Co-Authored-By: Claude` trailer.

## Testing & QA
There are no unit tests and no coverage target. The automated test is `CreativeEventsGameTest` (Fabric client gametest API), which drives a real Minecraft client: gamemode change, creative take, creative drop. It opens a window; drop `-PnoXvfb` on a machine without a display.

**Fabric mod**: starts its own dedicated server and webhook receiver. Checks the audit DB, `commands.log`, webhook bodies, and pickup by a fake player.

```bash
cd fabric
gradle runClientGameTest -PnoXvfb -Pawtest -Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1
```

**Paper/Folia plugin**: the same test against a server you have already started. It checks only `commands.log` and webhook bodies.

```bash
AWTEST_EXTERNAL=127.0.0.1:25565 AWTEST_HOOK_PORT=8765 AWTEST_LOGDIR=/path/to/server/plugins/AdminWatchdog \
  gradle runClientGameTest -PnoXvfb -Pawtest -Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1
```

The server needs `online-mode=false`, `Player0` as op and in survival, file logging on, and `webhook-url` set to `http://127.0.0.1:8765/`. Clear old `commands*.log` files first, because the test counts every matching line. The client version must match the server, so 26.2 cannot be tested this way.

`-Pawtest` widens the mod's environment and Minecraft range to `*`. Never publish a jar built with it.

**Which check to run**
- Fabric mixin or per-version code: build for 26.3 and 26.4.1, then start a server on each with `-Dadminwatchdog.mixinAudit=true` and look for `Mixin audit passed`.
- Creative, gamemode, or logging code: the gametest for the platform you changed.
- Anything else on Paper (vanish, console commands, custom responses, reload, Folia scheduling): copy the jar to `folia-test-server/plugins/`, restart, run the feature, then check the console and `/adminwatchdog history <player>`.
