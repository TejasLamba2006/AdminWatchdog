# Changelog

All notable changes to AdminWatchdog will be documented in this file.

## [1.5.2] - 2026-12-27

### Fixed

- **`logging.max-file-size` and `logging.keep-old-logs` had no effect** - no code read either key, so `commands.log` grew without limit. `AuditLogStorage#rotate` (Paper and Fabric) now runs before each append on the audit executor: at `max-file-size` MB (default 10) `commands.log` becomes `commands.log.1`, existing numbered files shift up by one, and files numbered above `keep-old-logs` (default 5) are deleted. `0` means no limit for either key. If a rename fails, entries keep going to the current file.
- On the first logged action after updating, a `commands.log` already over the limit is renamed to `commands.log.1`. Nothing in it is deleted.

### Known limits

- `logging.log-file-format` is still not read; the file is always `commands.log`. The comment in `config.yml` now says so.

## [1.5.1] - 2026-12-27

### Fixed

- **Paper: false "update available" notice** - `UpdateChecker` took the newest Modrinth version of any loader, so Paper servers were pointed at Fabric files (`1.5.0+mc26.4.1`). The API query is now filtered by the `paper` and `folia` loaders.
- **Fabric: whole inventory logged as "placed" in creative** - opening the creative inventory makes the vanilla client re-send every filled slot (`CreativeInventoryListener#slotChanged`), and `CommandMonitor#handleCreativeSlot` logged each packet. Packets whose stack already matches the slot (`ItemStack.matches`) are now ignored. The Paper plugin is not affected; CraftBukkit skips unchanged slots before firing `InventoryCreativeEvent`.
- **Fabric: false "update available" notice** - `UpdateChecker` took the newest Modrinth version of any loader and Minecraft version, and `isNewerVersion` failed to parse the `+mc<version>` suffix and reported it as newer. The API query is now filtered by `fabric` and the jar's Minecraft version, and the suffix is ignored when comparing. `/adminwatchdog version` now shows the full version, e.g. `1.5.1+mc26.3`.

## [1.5.0] - 2026-12-18

### Changed

- **Minecraft 26.x support** - Built against Paper API `26.2.build.135-stable`; verified loading and running `/adminwatchdog version|history|reload` on Paper 26.2, 26.3, 26.4.1 and Folia 26.2, 26.3. `plugin.yml` `api-version` is `26.2`. No source changes were needed in the plugin classes; the Paper API surface used here is unchanged across 26.2-26.4.
- **Java 25 required** - Paper 26.x ships class files for Java 25, so `maven.compiler.release` is 25. Servers on 1.21.x / Java 21 are no longer supported; stay on 1.4.5 for those.
- **Build** - `paper.api.version` Maven property selects the API to compile against (`-Dpaper.api.version=26.3.build.277-stable`). `maven-shade-plugin` 3.6.1 (older versions reject Java 25 class files) and `maven-compiler-plugin` 3.14.0.

### Added

- **Fabric port (`fabric/`)** - Server-side Fabric mod for Minecraft 26.3 and 26.4.x (Gradle, Loom 1.19, Fabric API 0.170.0). Same `config.yml`/`messages.yml` keys, SQLite audit log, Discord webhook, and `/adminwatchdog|aw|awdog version|reload|update|history`. Hooks are mixins on `Commands#performCommand`, `ServerPlayer#setGameMode`, `ServerGamePacketListenerImpl#handleSetCreativeModeSlot`, `ServerPlayer#drop` and `ItemEntity#playerTouch`. `Commands#performCommand` and the command argument types changed in 26.4, so `CommandsMixin` and `CommandCompat` exist per version under `fabric/src/mc26_3` and `fabric/src/mc26_4`, selected by `-Pminecraft_version`. Verified on a Fabric 26.3 and a 26.4.1 dedicated server: startup, mixin audit, console command logging, `aw version|history|reload`.
- Fabric limits: no vanish integration, no bStats; `monitoring.by-plugin` matches only explicit `modid:command` labels; bypass nodes use the Fabric permission API (default: denied).

### Fixed

- **Gamemode notifications** - `messages.yml` had no `logging.gamemode-change` / `discord.gamemode-change` entries, so every gamemode change logged and posted the literal text `Message not found: ...`. Both keys restored (found by the real-client gametest below).
- **Fabric creative inventory logged twice** - `ServerGamePacketListenerImpl#handleSetCreativeModeSlot` first runs on the network thread, re-queues itself and throws; the HEAD hook counted both runs. It now acts only on the server thread.

### Tests

- **Real-client gametests (`fabric/src/gametest`)** - `CreativeEventsGameTest` uses Fabric's client gametest API: a real Minecraft client joins, runs `/gamemode creative`, takes and drops creative items, and the test asserts the audit log, `commands.log` and a local webhook receiver. In-process Fabric dedicated server: `gradle runClientGameTest -PnoXvfb -Pawtest -Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1`. Against an external server (the Paper plugin): same task with `AWTEST_EXTERNAL=host:port AWTEST_HOOK_PORT=<webhook port> AWTEST_LOGDIR=<plugins/AdminWatchdog>`; the player `Player0` must be op. Passed: Fabric 26.3 and 26.4.1; Paper 26.3 and 26.4.1; Folia 26.3. Paper/Folia 26.2 are smoke-tested only (server start, `version|history|reload`) because the Fabric project does not build for 26.2.

### Known limits

- Creative `take`/`place` labels are heuristics and differ: the Paper plugin reports a synthetic hotbar-slot packet as `placed`, the Fabric mod as `took`.
- Item thumbnails in creative-inventory embeds use `mc.nerothe.com/img/1.21.8`, which has no images for items added after 1.21.8; those embeds render without a thumbnail.

## [1.4.5] - 2026-09-25

### Fixed

- **Folia startup failure** - `CommandListener` creative-drop cleanup task used the legacy `BukkitScheduler` (`runTaskTimerAsynchronously`), which throws `UnsupportedOperationException` on Folia and aborted `onEnable`. Now uses `getAsyncScheduler().runAtFixedRate`.
- **Audit log retention task** - Retention `DELETE` now runs on the single DB executor thread (triggered by the async scheduler) instead of on a tick thread, so it neither blocks the server nor races other SQLite writes.
- **Reported plugin version** - `plugin.yml` version was stuck at 1.4.3; now kept in sync with `pom.xml`.

## [1.4.4] - 2026-09-12

### Added

- **Vanish state monitoring** - Track when players go hidden/visible via SuperVanish/PremiumVanish or EssentialsX vanish integrations. The `VanishListener` conditionally registers only when the providing plugin is installed, with `softdepend` declarations. Vanish state changes post to Discord with the actual on/off state (not just the command being run).
- **Creative inventory action labels** - `creative-action: take/place/drop` added to `messages.yml`. Creative inventory Discord embeds and log lines now report whether an item was taken, placed, or dropped. Best-effort heuristic via `InventoryCreativeEvent` slot analysis.
- **WorldEdit `//` command monitoring** - `monitoring.worldedit-commands: true` config option monitors any command starting with `//` regardless of who runs it, respecting bypass permissions and blacklist.
- **By-plugin command monitoring** - `monitoring.by-plugin: []` config to monitor commands owned by specific plugins (matched by owning plugin name, so aliases like `/lp`, `/luckperms`, `/perm:lp` are all covered).
- **`%plugin%` placeholder** - Added to all player-command and console-command messages, defaults to "unknown" when the owning plugin can't be resolved.
- **`/adminwatchdog history` command** - Query the SQLite audit log via `/adminwatchdog history <player> [limit]` (1-50 entries). Single daemon thread serializes all DB access.

### Changed

- **Config auto-migration** - `ConfigManager` now merges new keys from shipped `messages.yml` into existing on-disk config on first load, so plugin updates reach existing installs (e.g. `%plugin%` placeholder).
- **`findMatchingCustomResponse` pattern expansion** - Now uses `getCommandVariants()` to expand commands against the Paper command map, so config patterns like `lp` match `/luckperms user Steve` and vice versa. Blacklist also uses variant expansion.
- **Discord embed builder simplified** - Removed async `apiHelper` chain; embeds build synchronously from `MinecraftApiHelper.getItemData(item)` for all creative inventory actions.
- **Vanish event handlers** - Two nested listeners (`SuperVanishHandler`, `EssentialsHandler`) only load when their respective API classes are found via `Class.forName()`, preventing `NoClassDefFoundError` on servers without the plugin.
- **`sendCreativeInventoryAction` signature** - Now accepts `String action` parameter ("took"/"placed"/"dropped") passed from `inferCreativeAction()`.
- **`sendPlayerCommand` signature** - Now passes `pluginName` to Discord. `%plugin%` placeholder in messages resolves to the owning plugin name or "unknown".
- **`getOwningPluginName()`** - Resolves command ownership via `Server#getCommandMap()` + `PluginIdentifiableCommand.getPlugin()`, with explicit `plugin:command` syntax support.
- **`MinecraftApiHelper.getCustomName()`** - Simplified to delegate to `MinecraftApiHelper.getItemDisplayName()`.
- **`Commands.java`** - Updated to pass plugin name to `sendPlayerCommand`.
- **`AdminWatchdog.java`** - `onDisable` no longer calls `MinecraftApiHelper.shutdown()` (no-op since it had no state).
- **`plugin.yml`** - Added `softdepend: [SuperVanish, PremiumVanish, Essentials]`.

### Fixed

- **Essentials vanish event swap** - `EssentialsHandler` correctly uses `event.getController().getName()` (not `getAffected()`) per Essentials issue #2604, since `getController()` returns the player whose vanish status changed.
- **Config version bump** - Updated to CURRENT_CONFIG_VERSION 2 with migration logic for new keys.

### Under the hood

- **Build system** - `pom.xml` updated with Jitpack + EssentialsX repositories, SuperVanish/EssentialsX provided deps.
- **`VanishListener.java`** (new) - Core vanish logging class with SuperVanish and EssentialsX integration.
- **`DiscordManager.sendVanishChange()`** (new) - Posts vanish state changes to Discord with player, state, cause, and provider plugin name.

### Upgrade notes

- New config keys: `monitoring.vanish-changes`, `monitoring.worldedit-commands`, `monitoring.by-plugin`, `logging.vanish-change`.
- New messages.yml keys: `vanish.state-hidden`, `vanish.state-visible`, `creative-action.take`, `creative-action.place`, `creative-action.drop`.
- New permission: `adminwatchdog.history` (defaults to op) for `/adminwatchdog history` command.
- New `softdepend` declarations may cause plugin startup warnings on servers without SuperVanish/Essentials — these are benign and self-resolve.
- The jar size increases slightly due to bundled sqlite-jdbc native library (same as 1.4.3).
- Existing `config.yml` will auto-migrate on restart; existing `messages.yml` will have new keys merged by `ConfigManager`.

## [1.4.3] - 2026-07-09

The last few versions focused on Discord. This one focuses on the question that comes right after a Discord alert fires: "okay, but what has this person actually been doing?" Right now the honest answer is "scroll through commands.log and squint." Not anymore.

### Added

- Audit history you can actually query. Every event AdminWatchdog already tracks (commands, gamemode changes, creative-inventory grabs, item drops and pickups) now also lands in a small local SQLite database. Run `/adminwatchdog history <player>` and you get their last 10 actions with timestamps, right in chat. Add a number to see more, up to 50. No more digging through log files when someone asks "wait, what did Steve actually do?"
- A brake on custom-response spam. If a monitored player finds a pattern that triggers your custom alerts and decides to mash it, your Discord channel used to mash right along with them. Each player (and the console) is now capped at 5 triggers per 60 seconds by default. Both numbers are yours to change in `config.yml`.

### Changed

- Old audit rows clean themselves up. Default retention is 30 days; set `logging.database-retention-days: 0` if you'd rather keep everything forever.
- Config auto-migrates like it always has. Update the jar, restart, and the new keys show up in your existing `config.yml` without you touching anything.

### Under the hood

- Rewrote the Discord embed builder around Gson instead of hand-assembled JSON strings. Same messages, less code duplicated across the three embed types.
- Dropped a Guava cache that was caching something cheaper to just recompute. One less moving part.

### Upgrade notes

- New config keys: `logging.database-logging`, `logging.database-retention-days`, `custom-responses.rate-limit.*`. All optional, all have sane defaults, nothing breaks if you ignore them.
- New permission: `adminwatchdog.history` (defaults to op).
- The jar is noticeably bigger this release because it now bundles sqlite-jdbc, native database drivers included, so you don't have to install anything extra on the server.

## [1.4.2] - 2026-04-13

This release adds native Folia support while preserving Paper compatibility.

### Added

- Marked plugin metadata as Folia-supported so the plugin can load on Folia.

### Changed

- Replaced Bukkit scheduler usage with Folia-compatible AsyncScheduler and GlobalRegionScheduler APIs.
- Updated update-notification delivery to use per-player entity schedulers.
- Made async command update responses scheduler-safe for both player and console senders.
- Updated docs/build instructions and Paper API baseline to current 1.21 Folia-compatible versions.

### Notes

- The new scheduler usage works on both Paper and Folia.

## [1.4.1] - 2026-04-08

This update is mostly about clarity. The plugin behavior stays familiar, but the text around it should feel easier to read and edit when you are moving fast.

### Added

- Creative material triggers for creative inventory, drop, and pickup events.
- New placeholders for material-trigger messages: `%matched_material%` and `%material_pattern%`.
- Dedicated update download message template for command output.

### Changed

- Player-facing message rendering now uses MiniMessage.
- `config.yml` comments and user-facing response strings were rewritten in a more natural tone.
- `messages.yml` comments and message strings were rewritten to be clearer and less robotic.
- Legacy section-sign formatting in update logs was removed.

### Notes

- Key names and configuration structure were not changed.
- If your existing custom messages still use legacy color codes, convert them to MiniMessage tags.

## [1.4.0] - 2026-03-18

This release is focused on real-world moderation load: fewer duplicate pings, better abuse detection, and less webhook spam when people start command-flooding.

### Added

- Threshold matching in custom responses. You can now match numeric arguments with `>=`, `<=`, `>`, `<`, and `==`.
- Repeat-time triggers for burst detection (for both player and console commands).
- Discord batching system to merge multiple logs into fewer webhook requests.

### Changed

- Custom responses are now split cleanly into:
  - `custom-responses.player`
  - `custom-responses.console`
- Command blacklist is now split too:
  - `monitoring.command-blacklist.player`
  - `monitoring.command-blacklist.console`
- Added `custom-responses.suppress-normal-logging` so you can avoid duplicate log lines when a custom alert already fired.
- Pattern matching now accepts config keys with or without leading `/`.

### Examples

Custom response for large gives only:

```yaml
custom-responses:
 enabled: true
 player:
  "give * * >=5": "⚠️ Large give detected by %player%: %command%"
```

Burst detection for repeated `/smg`:

```yaml
custom-responses:
 repeat-triggers:
  enabled: true
  player:
   - pattern: "smg"
    count: 3
    interval-seconds: 10
    response: "⚠️ %player% repeated /smg %count%x in %interval%s"
```

Separate console blacklist (useful for menu automation noise):

```yaml
monitoring:
 command-blacklist:
  enabled: true
  player:
   - "msg"
  console:
   - "dm open"
```

Discord batching for spam-heavy servers:

```yaml
discord:
 batching:
  enabled: true
  interval-ms: 1000
  max-messages: 10
  max-combined-length: 1800
```

### Notes

- If you want only alert messages and no duplicate normal command logs, set:
  - `custom-responses.suppress-normal-logging: true`
- For key-give monitoring, pair threshold patterns with repeat triggers to catch both suspicious amount and suspicious frequency.

## [1.3] - 2026-02-13

### Fixed

- **Fixed wildcard pattern matching in custom command responses** - Wildcard patterns like `ban * *` now properly match commands with arguments
- **Fixed Discord mention support** - Added `allowed_mentions` to webhook payload to enable role/user pings (use `<@&ROLE_ID>` for roles, `<@USER_ID>` for users)
- **Fixed pattern priority** - More specific patterns (with more words) are now checked before simpler patterns, ensuring correct matching when both exist

### Improvements

- **Build system migrated from Gradle to Maven** - Improved build performance and compatibility
- **Update checker optimization** - Now only checks for updates on server startup instead of every 60 minutes
- Added detailed debug logging for pattern matching (enable with `debug: true` in config.yml)

### Technical Changes

- Improved wildcard regex generation by properly escaping pattern parts
- Enhanced pattern sorting algorithm to prioritize longer, more specific patterns
- Removed unnecessary forward slash escaping in JSON payloads

## [1.2] - Previous Release

Initial release with comprehensive admin monitoring features.

### Features

- Command monitoring for ops and permission holders
- Creative inventory tracking with rich Discord embeds
- Custom command responses with wildcard support
- Discord webhook integration
- Gamemode change monitoring
- Creative item drop tracking
- Configurable monitoring permissions
- Command blacklist system
- File logging
- Update checker
- bStats metrics integration
