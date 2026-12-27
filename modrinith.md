![AdminWatchdog feature overview: command alerts, custom responses, creative inventory, gamemode changes, vanish tracking, drop and pickup tracking, audit history, WorldEdit and plugin rules. Supports Minecraft 1.21 to 26.4 on Paper, Folia, Purpur and Fabric.](https://cdn.modrinth.com/data/cached_images/65b5523232978939b2ece46515ae7865aacf1fe3.png)

AdminWatchdog tells your Discord channel when staff run commands, change gamemode, take items from creative or go into vanish. It also saves every action on your server, so you can look up what someone did last week with `/aw history <player>`.

## Which file to download

| Your server | Minecraft | Java | Version |
|---|---|---|---|
| Paper, Purpur | 26.2 to 26.4.1 | 25 | `1.5.1` |
| Folia | 26.2, 26.3 | 25 | `1.5.1` |
| Fabric | 26.3, 26.4, 26.4.1 | 25 | `1.5.1+mc` followed by your Minecraft version |
| Paper, Folia, Purpur, Spigot | 1.21 to 26.1.2 | 21 | `1.4.5` |

## Install

1. Put the file in `plugins/`. On Fabric, put it in `mods/` together with [Fabric API](https://modrinth.com/mod/fabric-api). Players do not need to install anything.
2. Start the server once.
3. In Discord, open your channel's settings, go to Integrations, then Webhooks, and create a webhook.
4. Paste the webhook URL into `config.yml`. It is in `plugins/AdminWatchdog/`, or in `config/adminwatchdog/` on Fabric.
5. Run `/aw reload`.

## Commands

| Command | What it does |
|---|---|
| `/aw history <player> [limit]` | Shows a player's last 10 actions, or up to 50 |
| `/aw reload` | Reloads the config |
| `/aw update` | Checks for a new version |
| `/aw version` | Shows the installed version |

Everything except `/aw version` is for ops by default.

## Custom alerts

Write your own message for the commands you care about, and ping a role if you want:

```yaml
custom-responses:
  player:
    op: "**OP** %player% used /op <@&YOUR_ROLE_ID>"
    "lp user * permission set *": "**PERMISSION** %player%: %command%"
    "give * * >=5": "**LARGE GIVE** %player%: %command%"
```

`*` matches any one word, and `>=5` matches 5 or more.

## Good to know

- Ops are monitored by default. To leave out someone you trust, give them `adminwatchdog.bypass.commands`, `.creative`, `.gamemode` or `.customresponses`.
- Drop and pickup tracking is off by default. Turn it on with `monitoring.creative-item-drops.enabled`.
- Commands that contain passwords should not be logged. `login`, `register`, `password` and `2fa` are already skipped. Add your own under `command-blacklist`.
- The Fabric version has no vanish tracking, and the bypass permissions need a permissions mod that supports the Fabric permission API.
- History is stored in a file on your server and deleted after 30 days. You can change that or keep it forever.
- The Paper version sends anonymous usage statistics to bStats. You can turn that off in `plugins/bStats/config.yml`.

Found a bug or need help? [Open an issue](https://github.com/TejasLamba2006/AdminWatchdog/issues) or join the [Discord server](https://discord.gg/msEkYDWpXM).
