# AdminWatchdog

![AdminWatchdog logo](logo.png)
<div align="center">

![License](https://img.shields.io/badge/License-Proprietary-red?style=for-the-badge)
![Java](https://img.shields.io/badge/Java-25+-orange?style=for-the-badge&logo=java)
![Minecraft](https://img.shields.io/badge/Minecraft-26.2_to_26.4-green?style=for-the-badge&logo=minecraft)
![Downloads](https://img.shields.io/modrinth/dt/adminwatchdog?style=for-the-badge&logo=modrinth)
![Stars](https://img.shields.io/github/stars/tejaslamba2006/AdminWatchdog?style=for-the-badge)
![Sponsor](https://img.shields.io/github/sponsors/TejasLamba2006?style=for-the-badge&logo=github&logoColor=white)

**See what your staff do, in Discord and in game**

[Download](https://modrinth.com/plugin/adminwatchdog/versions) | [Changelog](CHANGELOG.md) | [Issues](https://github.com/tejaslamba2006/AdminWatchdog/issues)

</div>

---

AdminWatchdog reports what admins do on a Minecraft server to a Discord webhook: commands, gamemode changes, creative inventory items and vanish toggles. It also stores each action in a local database, so `/adminwatchdog history <player>` can show what someone did last week.

It runs as a plugin on Paper, Folia and Purpur, and as a server-side mod on Fabric.

## Supported versions

| Server | Minecraft | Java | Download |
|--------|-----------|------|----------|
| Paper, Purpur | 26.2 to 26.4.1 | 25 | `1.5.2` |
| Folia | 26.2, 26.3 | 25 | `1.5.2` |
| Fabric | 26.3, 26.4, 26.4.1 | 25 | `1.5.2+mc<your Minecraft version>` |
| Paper, Folia, Purpur, Spigot | 1.21 to 26.1.2 | 21 | `1.4.5` |

## Installation

1. Download the file for your server from [Modrinth](https://modrinth.com/plugin/adminwatchdog/versions).
2. Put it in `plugins/` on Paper, Folia or Purpur. On Fabric, put it in `mods/` together with [Fabric API](https://modrinth.com/mod/fabric-api). Players do not need to install anything.
3. Start the server once to create the config.
4. In Discord, open the channel settings, go to Integrations, then Webhooks, and create a webhook.
5. Paste its URL into `discord.webhook-url` in `config.yml`, then run `/adminwatchdog reload`.

The config is in `plugins/AdminWatchdog/` on Paper, Folia and Purpur, and in `config/adminwatchdog/` on Fabric.

## What gets monitored

| Action | Default | Setting under `monitoring` |
|--------|---------|----------------------------|
| Player commands | on, for ops and players with a monitored permission | `ops`, `permissions`, `all-commands` |
| Console commands | on | `console` |
| WorldEdit `//` commands | on, for everyone | `worldedit-commands` |
| Every command of a chosen plugin | off | `by-plugin` |
| Gamemode changes | on | `gamemode-changes` |
| Items taken from or placed with the creative inventory | on | `creative-inventory` |
| Creative items dropped, and who picks them up | off | `creative-item-drops` |
| Vanish on and off (SuperVanish, PremiumVanish, EssentialsX) | on | `vanish-changes` |

Commands in `command-blacklist` are never logged. `login`, `register`, `password` and `2fa` are listed by default. Add any other command that takes a password.

### Fabric differences

- There is no vanish tracking.
- `by-plugin` only matches commands typed with their mod ID, such as `modid:command`.
- Permission nodes need a permissions mod that supports the Fabric permission API. Without one, ops can use every command and nobody is exempt from monitoring.

## Screenshots

**Creative inventory**

<img width="421" height="433" alt="Discord embed showing the player, item, amount and material of a creative inventory action" src="https://github.com/user-attachments/assets/86ed1745-3765-43f7-b030-d618a49c4d44" />

**Commands**

<img width="993" height="150" alt="Discord messages listing commands run by the console and by a player" src="https://github.com/user-attachments/assets/31d78544-8499-4ab1-89ea-0edcb153023a" />

**Custom alerts**

<img width="806" height="70" alt="Discord message from a custom alert for the ban command" src="https://github.com/user-attachments/assets/e64af8ac-be4c-403a-b376-a0694cce6191" />

**Gamemode changes**

<img width="641" height="144" alt="Discord messages showing a player switching between creative and spectator" src="https://github.com/user-attachments/assets/de961a9e-2f48-41a2-b208-d2fe41ddab50" />

## Custom alerts

A custom alert sends your own message when a monitored player or the console runs a matching command.

```yaml
custom-responses:
  enabled: true
  player:
    ban: "**BAN** %player% ran %command% at %time%"
    op: "**OP** %player% used /op <@&YOUR_ROLE_ID>"
    "lp user * permission set *": "**PERMISSION** %player%: %command%"
    "give * * >=5": "**LARGE GIVE** %player%: %command%"
  console:
    stop: "**SHUTDOWN** %sender% stopped the server at %time%"
```

- `ban` matches `/ban` with anything after it.
- `*` matches one argument.
- `>`, `<`, `>=`, `<=` and `==` compare a number.
- If several patterns match, the one with the most words wins.
- Aliases match too, so a pattern for `luckperms` also catches `/lp`.

| Placeholder | Value |
|-------------|-------|
| `%player%` | Player name, in `player` alerts |
| `%sender%` | Sender name, in `console` alerts |
| `%command%` | The full command |
| `%time%` | Time of the command |

Use `<@&ROLE_ID>` to ping a role and `<@USER_ID>` to ping a user. Each sender can trigger 5 alerts per 60 seconds by default. Change this under `custom-responses.rate-limit`.

## Commands

`/aw` and `/awdog` work in place of `/adminwatchdog`.

| Command | Permission | Description |
|---------|------------|-------------|
| `/adminwatchdog version` | none | Show the installed version |
| `/adminwatchdog reload` | `adminwatchdog.reload` | Reload `config.yml` and `messages.yml` |
| `/adminwatchdog update` | `adminwatchdog.update.check` | Check Modrinth for a new version |
| `/adminwatchdog history <player> [limit]` | `adminwatchdog.history` | Show a player's recent actions, 10 by default and 50 at most |

## Permissions

| Permission | Default | Description |
|------------|---------|-------------|
| `adminwatchdog.reload` | op | Reload the config |
| `adminwatchdog.history` | op | View player history |
| `adminwatchdog.update.check` | op | Check for updates |
| `adminwatchdog.update.notify` | op | Get a message in game when an update is available |
| `adminwatchdog.monitor` | op | Players with this are monitored |
| `adminwatchdog.bypass.commands` | nobody | Commands are not logged |
| `adminwatchdog.bypass.creative` | nobody | Creative inventory actions and drops are not logged |
| `adminwatchdog.bypass.customresponses` | nobody | Custom alerts are not triggered |
| `adminwatchdog.bypass.gamemode` | nobody | Gamemode changes are not logged |

On Paper, Folia and Purpur, `adminwatchdog.bypass.*` grants all four bypass permissions.

## Stored data

Actions are saved in `adminwatchdog.db`, an SQLite file next to the config, and in `commands.log`. Database entries are deleted after 30 days by default. Set `logging.database-retention-days` to `0` to keep them.

When `commands.log` reaches 10 MB (`logging.max-file-size`), it is renamed to `commands.log.1` and a new one is started. The 5 newest old files are kept (`logging.keep-old-logs`) and older ones are deleted. Set either option to `0` for no limit.

The server contacts your Discord webhook, and Modrinth for the update check. The Paper plugin also sends anonymous usage statistics to [bStats](https://bstats.org/plugin/bukkit/AdminWatchdog/29010). Turn these off with `update-checker.enabled: false` and in `plugins/bStats/config.yml`.

Webhook requests, file writes and database access all run outside the server's main thread.

## Building from source

Both builds need JDK 25.

```bash
# Paper, Folia and Purpur plugin: target/AdminWatchdog.jar
mvn clean package

# Fabric mod: fabric/build/libs/
cd fabric
gradle build -Pminecraft_version=26.4.1 -Pfabric_api_version=0.170.0+26.4.1
```

There is no Gradle wrapper, so install Gradle 9.8 or newer. Build one Fabric jar per Minecraft version.

## Contributing

Bug reports, feature requests and documentation fixes are welcome as [issues](https://github.com/tejaslamba2006/AdminWatchdog/issues). Pull requests with code changes are not accepted because of the license.

For help, join the [Discord server](https://discord.gg/msEkYDWpXM).

## License

AdminWatchdog is proprietary software. You can run it on any server, including commercial ones, and share the unmodified jar together with the license file. You can read the source code, but you cannot modify or reuse it. See [LICENSE](LICENSE) for the full terms.
