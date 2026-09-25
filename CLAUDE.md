# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

AdminWatchdog is a Paper/Folia plugin (Java 21) that monitors admin actions (commands, gamemode changes, creative-inventory item taking/dropping) and posts notifications to a Discord webhook, plus keeps a SQLite audit log queryable via `/adminwatchdog history <player>`. Proprietary license — no PRs accepted for code changes (see README "Contributing").

## Build

```bash
mvn clean package        # -> target/AdminWatchdog.jar (shaded; bStats relocated, sqlite-jdbc intentionally NOT relocated)
```

There is no test suite (`src/test` doesn't exist) and no lint config — verification is manual, by dropping the built jar into the local test server at `folia-test-server/` (gitignored contents; a `folia.jar` and `plugins/` dir live there).

Requires Paper API 1.21.11-R0.1-SNAPSHOT (provided scope, from `repo.papermc.io`). Other deps: Gson, bStats (relocated), sqlite-jdbc, plus **optional runtime integrations** SuperVanish (`com.github.LeonMangler`, JitPack) and EssentialsX (`net.essentialsx`) — both `provided` scope so builds don't require them and a server without the plugin never loads its classes. Note the shade config deliberately does **not** relocate sqlite-jdbc — its native library loader breaks under relocation.

## Architecture

Single package: `com.github.tejaslamba2006.adminwatchdog`. Nine classes, all wired together in `AdminWatchdog` (the `JavaPlugin` entrypoint) via a static `getInstance()` plus getters — there's no DI framework, classes reach each other through `plugin.getX()`.

- **AdminWatchdog** — `onEnable`/`onDisable` lifecycle. Constructs `ConfigManager` → `DiscordManager` → `UpdateChecker` → `AuditLogStorage` in that order, registers `CommandListener`, wires `Commands` as executor/tab-completer for `adminwatchdog`, starts bStats metrics (plugin ID 29010, custom charts reflect feature flags). `onDisable` must shut down: `UpdateChecker`, `DiscordManager`, `AuditLogStorage` — each owns its own executor/scheduler.
- **CommandListener** — the core `Listener`. Hooks `PlayerCommandPreprocessEvent`, `ServerCommandEvent`, `InventoryCreativeEvent`, `PlayerGameModeChangeEvent`, `PlayerDropItemEvent`/`EntityPickupItemEvent` (creative item drop→pickup tracking, correlated by item UUID in a `ConcurrentHashMap` with a periodic async cleanup task). All decisions on *whether* to log/notify are delegated to `ConfigManager`; this class only reads config and dispatches to `DiscordManager` + async file logging + `AuditLogStorage.record`.
- **ConfigManager** — owns `config.yml` and `messages.yml`, plus the custom-response pattern matcher. On construction it diffs the shipped default config against the on-disk one and injects missing keys (auto-migration keyed by `config-version`). `findMatchingCustomResponse` implements the wildcard/comparator pattern language (`*` wildcard, `>`/`<`/`>=`/`<=`/`==` numeric comparisons on args, "player"/"console" sections with legacy flat-section fallback) — patterns are ranked by word count then wildcard-specificity before matching. Messages go through `getMessage`/`getMessageComponent` with `%placeholder%` substitution; the canonical placeholder constants (`%time%`, `%player%`, `%command%`, `%sender%`) live here as public statics — other classes alias them.
- **DiscordManager** — builds and posts webhook JSON (embeds or plain text) async; role/user mention parsing. Uses message batching/serialization config options.
- **AuditLogStorage** — SQLite (`adminwatchdog.db` in the plugin data folder). Single daemon `ExecutorService` thread serializes all DB access (avoids "database is locked"); retention cleanup runs periodically. Writes are gated by `logging.database-logging`; reads serve `/adminwatchdog history <player> [limit]` (1–50 entries).
- **MinecraftApiHelper** — stateless static utility for item display metadata (formatted material name, image URL, plain-text display name) used in creative-inventory embeds and log lines. No state, no lifecycle.
- **VanishListener** — notifies on vanish toggles. Holds the shared logic; nested `SuperVanishHandler`/`EssentialsHandler` are registered from `AdminWatchdog` only after a `Class.forName` probe succeeds.
- **Commands / UpdateChecker** — `/adminwatchdog` (aliases `aw`, `awdog`) subcommands (`version`, `reload`, `update`, `history`) with alias spellings, permission-gated (`adminwatchdog.reload`, `.update.check`, `.history`); `UpdateChecker` polls Modrinth for new releases.

### Config model

`config.yml` and `messages.yml` are both resources copied to the plugin data folder on first run; `ConfigManager` reads live values off `plugin.getConfig()` (no in-memory config object of its own) so editing the file and calling `/adminwatchdog reload` picks up changes immediately. Bypass permissions (`adminwatchdog.bypass.*`) are checked directly on the `Player` in `CommandListener`, not routed through `ConfigManager`. Full permission tree in `src/main/resources/plugin.yml`.

## Key patterns to preserve

- **Folia scheduling** — `plugin.yml` declares `folia-supported: true`. Never use `getServer().getScheduler()` (legacy BukkitScheduler, throws on Folia). Use `getAsyncScheduler()` for background/repeating tasks, `getGlobalRegionScheduler()` for global-thread work, `player.getScheduler()` to message/touch a player.
- **Version lives in two places** — `pom.xml` `<version>` and `plugin.yml` `version:` (resource filtering is off, so they don't sync). Bump both on release.
- **No blocking calls on the main thread** — Discord POSTs, file writes, and DB ops all go through `CompletableFuture.runAsync` or the dedicated daemon threads.
- **Vanish integrations use lazy class loading** — `Class.forName` checks guard `registerEvents` calls so the plugin never crashes on servers without SuperVanish/Essentials; the nested handler classes (`VanishListener.SuperVanishHandler`, `VanishListener.EssentialsHandler`) only load when the target plugin is present.
- **Creative item drop/pickup correlation** — uses `Item.getUniqueId()` as the key in a `ConcurrentHashMap<UUID, DroppedItemInfo>`, cleaned up every 60s by an async scheduled task. The lookup window is config-controlled (`creative-item-drops.tracking-duration`).
- **Pattern matching is deterministic** — `findMatchingCustomResponse` sorts keys by word count descending, then by whether the pattern is advanced (contains `*` or a comparator); this is the single entry point for all custom-response decisions and the right place to change matching semantics.
- **SQLite is not relocated** — the shade plugin skips `org.xerial.sqlite` because the native library loader depends on its original package path.

## Testing

No automated tests exist. After any change, verify manually by:

1. `mvn clean package`
2. Copy `target/AdminWatchdog.jar` to `folia-test-server/plugins/`
3. Restart the server and confirm no `onEnable` errors in console
4. Run a few monitored commands as both op and non-op to check Discord output and `/adminwatchdog history`
