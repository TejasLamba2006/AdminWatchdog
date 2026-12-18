# Repository Guidelines

## Project Overview
AdminWatchdog: Paper/Folia plugin (Java 25, Maven, Paper API 26.2+; supported: Paper 26.2/26.3/26.4.x, Folia 26.2/26.3) that monitors admin actions (commands, gamemode changes, creative-inventory item taking/dropping, vanish toggles) and posts them to a Discord webhook. Also keeps a SQLite audit log queried via `/adminwatchdog history <player> [1-50]` and an optional `commands.log`. Proprietary license: no code PRs, no modification/redistribution (`LICENSE`, `README.md` "Contributing").

## Architecture & Data Flow
Single package `com.github.tejaslamba2006.adminwatchdog` under `src/main/java/`. No DI framework: `AdminWatchdog` (JavaPlugin) holds managers, exposes `getInstance()` + getters; classes reach each other via `plugin.getX()`.

```
Bukkit event -> CommandListener (gates: bypass perm, blacklist, monitoring rules, custom-response match)
             -> DiscordManager (webhook, async)  + AuditLogStorage (file log + SQLite, async)
```

- `AdminWatchdog` — `onEnable` order: `ConfigManager` -> `DiscordManager` -> `UpdateChecker` -> `AuditLogStorage`; registers listeners, `/adminwatchdog`, bStats (ID 29010). Any enable exception disables the plugin. `onDisable` stops `UpdateChecker`, then shuts down `DiscordManager` and `AuditLogStorage` (each owns its executor).
- `CommandListener` — all event hooks + decisions. Creative drop->pickup correlation uses `Item.getUniqueId()` in a `ConcurrentHashMap`, cleaned every 60s by an async task (window: `creative-item-drops.tracking-duration`). Per-sender sliding-window rate limit on custom-response triggers.
- `ConfigManager` — owns `config.yml`/`messages.yml`, config-version migration, command alias expansion (`getCommandVariants` via `Server.getCommandMap()`), custom-response matcher. Canonical placeholder constants (`%time%`, `%player%`, `%command%`, `%sender%`) are public statics here.
- `DiscordManager` — webhook JSON (plain/embed), mentions, batching, 429 backoff.
- `AuditLogStorage` — SQLite `adminwatchdog.db` table `audit_log(id, ts epoch-ms, player, type, detail)`, retention (default 30d, daily), `commands.log` appends.
- `Commands` — `/adminwatchdog` (aliases `aw`, `awdog`): `version`, `reload`, `update`, `history`.
- `UpdateChecker` — polls Modrinth `/v2/project/adminwatchdog/version`; no executor of its own.
- `VanishListener` — vanish notifications; nested `SuperVanishHandler`/`EssentialsHandler`.
- `MinecraftApiHelper` — final stateless static utility (item names/image URLs).

## Fabric port (`fabric/`)
Separate Gradle project, not part of the Maven build. Build: `cd fabric && gradle build [-Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1]` (JDK 25, Gradle 9.8+, Loom `net.fabricmc.fabric-loom`, unobfuscated Mojang names, no refmap). Packages `...adminwatchdog.fabric` (`AdminWatchdogMod`, `CommandMonitor`, `AdminCommand`, `mixin/`) and `...fabric.service` (ports of `ConfigManager`, `DiscordManager`, `AuditLogStorage`, `UpdateChecker`, `MinecraftApiHelper`; no Bukkit types). Per-MC-version code lives in `fabric/src/mc26_3` and `fabric/src/mc26_4` (`CommandsMixin`, `CommandCompat`); add a new dir when a Minecraft update breaks a hook. Mixins use `defaultRequire: 1`; run a server with `-Dadminwatchdog.mixinAudit=true` to verify all hooks resolve. Entrypoint is `main` (`ModInitializer`), mod environment `server` (`*` under `-Pawtest`) — a `server`-key entrypoint would not run in the client gametest JVM. Keep Fabric `config.yml`/`messages.yml` keys aligned with Paper's. Real-client tests: `fabric/src/gametest/.../CreativeEventsGameTest.java`; run `gradle runClientGameTest -PnoXvfb -Pawtest -Pminecraft_version=<mc> -Pfabric_api_version=<api>` (opens a client window; `-Pawtest` loads the mod in the client JVM). With `AWTEST_EXTERNAL=host:port` it drives an already running Paper/Folia server instead (see CHANGELOG 1.5.0).

## Key Directories
- `src/main/java/com/github/tejaslamba2006/adminwatchdog/` — all code (9 classes).
- `src/main/resources/` — `plugin.yml`, `config.yml`, `messages.yml`.
- Ignore: `folia-test-server/`, `.github/`, `graphify-out/`, `bin/`, `hs_err_pid*.log`, `pom.xml.versionsBackup`, `.omc`, `.remember`, `.claude`, stray `download…sort=version` file.

## Development Commands
```bash
mvn clean package   # -> target/AdminWatchdog.jar (default goal)
```
No test, lint, or format commands exist. Manual run: copy jar to `folia-test-server/plugins/` and restart that server.

## Code Conventions & Common Patterns
- **Folia scheduling**: `plugin.yml` has `folia-supported: true`. NEVER use `getServer().getScheduler()`. Use `getAsyncScheduler()` (background/repeating), `getGlobalRegionScheduler()` (global work, console replies), `player.getScheduler()` (messaging a player). Async callbacks in `Commands` must route replies through these schedulers.
- **No blocking on tick threads**: Discord POSTs run on daemon `AdminWatchdog-Discord`; DB access and `commands.log` appends are serialized on daemon `AdminWatchdog-AuditLog` (avoids "database is locked"). Async scheduler tasks only enqueue work onto these executors.
- **Bukkit objects stay on caller thread**: `DiscordManager.sendEmbed` clones `ItemStack` and builds JSON on the caller, posts on the executor.
- **Optional integrations**: SuperVanish/EssentialsX are `provided` + soft-depend; guard with `Class.forName`/plugin checks before registering nested handlers so absent plugins never class-load.
- **Config is live**: managers read `plugin.getConfig()` directly; `/adminwatchdog reload` calls `ConfigManager.reloadConfigs()` (re-migrates, reloads messages, recompiles patterns) and reloads Discord batching.
- **Messages**: user-facing text via `ConfigManager.getMessage`/`getMessageComponent` with `%placeholder%` replacement; add new strings to `messages.yml` (missing keys merge automatically on every load).
- **Custom-response matching** (`ConfigManager.findMatchingCustomResponse`, single entry point): case-insensitive; sorted by word count desc, then advanced (`*`/comparators) patterns; `*` = one argument; `>`,`<`,`>=`,`<=`,`==` compare numeric args; separate player/console lists with legacy flat-section fallback; typed + canonical alias variants are tried.
- **Blacklist**: prefix match on typed and canonical variants; legacy `monitoring.command-blacklist.commands` used when player/console lists empty; `//` (WorldEdit) commands skip alias expansion.
- **Permissions**: bypass nodes `adminwatchdog.bypass.*` are checked on the `Player` in `CommandListener`; subcommand perms `adminwatchdog.reload`, `.history`, `.update.check`, `.update.notify`. Full tree in `plugin.yml`. (`adminwatchdog.monitor` is declared but monitoring uses configured permission names.)
- **Error handling**: startup/migration failures log message + stack trace; DB/file/Discord/optional-API errors log warnings, stack traces only when debug is on. Discord warnings throttled to 1 per 30s. `MinecraftApiHelper.getCustomName` returns `""` on any exception; callers treat empty as "no custom name"; preserve this.
- **Shutdown**: executors wait up to 5s; `AuditLogStorage` queues connection close after pending work.

## Important Files
- `pom.xml` — Java 25, Shade 3.6.1, resource filtering OFF; `paper.api.version` property picks the API to compile against.
- `src/main/resources/plugin.yml` — commands, permissions, softdepend (`SuperVanish`, `PremiumVanish`, `Essentials`).
- `src/main/resources/config.yml` — top-level keys: `discord`, `custom-responses`, `monitoring`, `logging`, `update-checker`, `general`, `config-version`.
- `src/main/resources/messages.yml` — namespaces `plugin`, `commands`, `history`, `vanish`, `creative-action`, `logging`, `discord`, `update`, `errors`, `prefixes`.
- `CHANGELOG.md` (technical), `modrinith.md` (player-facing Modrinth copy; filename spelled this way; may lag the current version), `CLAUDE.md`.

## Runtime/Tooling Preferences
- JDK 25, Maven. Repos: PaperMC, JitPack (SuperVanish), EssentialsX.
- Deps: Paper API (provided); Gson 2.10.1, bStats 3.1.0, sqlite-jdbc 3.46.1.3 (bundled); SuperVanish, EssentialsX (provided).
- Shade relocates `org.bstats` only. Do NOT relocate sqlite-jdbc (native loader breaks).
- Version lives in TWO places: `pom.xml` `<version>` and `plugin.yml` `version:` (currently 1.5.0). Bump both on release.
- Config schema change: bump `config-version` in `config.yml` AND `CURRENT_CONFIG_VERSION` in `ConfigManager.java` (currently 6). Migration recursively injects missing keys, keeps existing values, only warns if on-disk version is newer.
- Commits: conventional-ish prefixes (`feat:`, `docs:`, `refactor:`, `chore:`). NEVER add `Co-Authored-By: Claude` trailers. Keep `CHANGELOG.md` technical (class/API names, root cause); keep Modrinth copy separate and plain-language.

## Testing & QA
No automated tests (`src/test` absent, no test deps, no surefire/checkstyle/spotless). Verify manually:
1. `mvn clean package`
2. Copy `target/AdminWatchdog.jar` to `folia-test-server/plugins/`, restart, confirm no `onEnable` errors.
3. Run monitored commands as op and non-op; check Discord output and `/adminwatchdog history <player>`.
4. For config changes, edit files and run `/adminwatchdog reload`.
