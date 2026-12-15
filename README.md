# Plugin Portal

Plugin Portal installs, updates, and manages plugins on Bukkit-compatible Minecraft servers and Velocity proxies.
One JAR contains both platforms and every feature. Sponge servers use a separate, experimental JAR (see [Sponge](#sponge-experimental)).
Search Modrinth, Hangar, SpigotMC, and free Voxel Shop (formerly Polymart) entries from chat or the server console.

## Start

1. Download the Plugin Portal JAR from the [releases page](https://github.com/flytegg/plugin-portal/releases).
2. Put it in `plugins/`.
3. Start the server.
4. Run `/pp search ViaVersion`.
5. Run `/pp install ViaVersion --from modrinth`.
6. Restart the server to load the plugin.

On Velocity, use `/ppv` instead of `/pp` for the same local and network commands.
The proxy leaves the server's `/pp` commands available.

Use `/pp help <command>` for command details.
Use `/pp list --outdated` to check for updates.
Chat results have page controls. Console lists show all entries by default.

See the [command reference](COMMANDS.md) for every command, permission, configuration option, and procedure to correct problems.
See [external sources](docs/adapters.md) for GitHub Releases and GeyserMC configuration.

## Sponge (experimental)

Support for Sponge is experimental. Sponge servers use `PluginPortal-Sponge-<version>.jar` from the same releases page.

1. Put `PluginPortal-Sponge-<version>.jar` in `mods/`.
2. Start the server.
3. Run `/pp search <name>`, then `/pp install <name>`.
4. Restart the server to load the plugin.

On Sponge, Plugin Portal manages Sponge plugins from Modrinth and Ore. It does not manage mods.
It was tested on SpongeVanilla and SpongeNeo.

## Version selection

Plugin Portal installs the newest release that has a build for the server software and Minecraft version.
Without a channel, it prefers release builds. If no release is compatible, it installs the newest compatible beta (or alpha) and says so. Folia only gets builds marked for Folia.
If nothing qualifies, it explains why and shows the command for the alternative: another channel, `--ignoreServerType`, or `--ignoreMinecraftVersion`.
It never makes that choice for you.
`--ignoreMinecraftVersion` works without `--version`: it installs the newest build for the server type and warns if that build lists other Minecraft versions.
After an install, Plugin Portal lists each missing required dependency with its install command, or a search when the marketplace does not name the project.
You can select a release channel or an exact compatible version.
Bulk updates exclude exact versions until you remove the exclusion with `/pp blacklist`.
To skip a plugin in every bulk update, add its name to `UpdateAll.Exclude` in `config.yml`.
Updates apply after a server restart.

The shared plugin code targets Java 17 or later.
Use the Java version that your server requires.
Local checks start the plugin and run its commands on Paper 1.18.2 (Java 17), 1.21.11 (Java 21), and 26.2 (Java 25), and on Spigot 1.21.11.
The network checks use Paper 1.21.11 and Velocity 3.4.0 with Java 21.
Paper 1.17 is not supported.
On Spigot, the first start downloads Adventure from Maven Central. Paper, Folia, and Velocity use their own Adventure.
For that first start, the Spigot server must reach `repo.maven.apache.org` on HTTPS (port 443).
If it cannot, the console shows `Could not load 'plugins/PluginPortal.jar'` and `Error resolving libraries`, and `pp` is an unknown command.
Allow HTTPS to `repo.maven.apache.org`. Then restart the server.
Spigot keeps the download in its `libraries/` folder, so later starts do not need that host.
Other Bukkit-family servers can run the plugin, but their runtime checks are separate.

This release does not support Java 8, BungeeCord, datapacks, or paid Voxel Shop downloads.
A marketplace entry must supply a compatible JAR that you can download.

## Free, Premium, and paid networks

Search, view, list, install, update, and uninstall are free.
Premium commands require a valid key: `updateAll`, recognition, external sources, import/export, JAR scans, and the web editor.
A JAR from BuiltByBit or Voxel Shop contains your key. Plugin Portal saves it at the first start.
For other purchases, run `/pp key set <key>`. `/pp info` shows `Plan: Premium` or `Plan: Free`.
Command permissions still apply.

Paid network management uses your account on the hosted Plugin Portal API.
The dashboard lists your proxy and servers across networks.

1. Open [the dashboard](https://pluginportal.link/dashboard) with your account.
2. Link a purchase.
3. Run `/pp link` in the server console. Add `--name <name>` to choose the name.
4. Open the link that the console prints. It has a one-use code, such as `KX7P-42MD`, that expires in 10 minutes.
5. Check the server details on the page, pick the network, and approve.
6. The console prints `Linked to <network> as <name>.`

Use `/ppv` on Velocity.
Link each server separately. A proxy never links servers automatically.
The platform determines the role. A Velocity proxy can send plugin changes to servers that allow them.
A Paper server reports its plugins.

Remote plugin changes start disabled.
On each server, run `pp control enable` in the console to approve plugin changes from the dashboard and proxy.
On a proxy, use `ppv control enable`.

Use `/pp servers`, `/pp history`, and the plugin commands with `--servers`.
Use `/ppv servers` to see names and UUIDs on Velocity.
Select targets with `--servers <names>`, or every server with `--servers all`. `/ppv list --servers all` shows the plugins that need attention across the network.
On the proxy, tab completion also lists the servers in `velocity.toml` that are not linked yet. Link each of them in its own console before you target it.
Results appear in chat when the servers answer. Use `/ppv history` or the dashboard to inspect them later.
See [commands](COMMANDS.md).

The network skips offline nodes. It does not automatically retry plugin changes.
Restart each affected server or proxy to apply file changes.
See [network configuration and security](docs/network-mvp.md).

Premium commands and network access require a valid entitlement from the hosted API.
A modified client cannot grant itself access to the hosted service.
Source is available under [LICENSE.md](LICENSE.md). The license forbids the use of
Premium or network features without a valid entitlement, also in private forks.
It forbids the removal or bypass of entitlement checks, and the distribution of
builds or patches that unlock these features.

## Support and contributions

Report reproducible bugs in [GitHub issues](https://github.com/flytegg/plugin-portal/issues) or ask for help in [Discord](https://flyte.gg/discord).
Include `/pp info`, the server version, and the exact command and error.
Do not share API keys or editor links.

Read [CONTRIBUTING.md](CONTRIBUTING.md) for build and test commands.
For a persistent local proxy and server, see the companion API repository's `docs/network-playground.md`.
The universal candidate is `4.0.0-beta.2`. It is not yet a published release.
Report security problems as described in [SECURITY.md](SECURITY.md).

This repository contains the Minecraft plugin.
The hosted API, dashboard, release storage, and entitlement services are separate closed-source infrastructure.

The code uses the [Plugin Portal Source Available License](LICENSE.md). It is not
an OSI-approved open-source license. The license includes the merged free and
Premium code and historical names. [Trademark terms](TRADEMARKS.md) apply separately.

Dashboard installs of exact versions report absent releases, absent platform JARs, and Minecraft compatibility mismatches separately.
After you select an exact release, **Install anyway** bypasses only its Minecraft-version metadata check.
The selected channel, Paper/Velocity artifact validation, marketplace controls, and console approval on each server still apply.
This requires the updated dashboard, shared API contract, and universal JAR.
