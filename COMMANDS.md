# Plugin Portal commands

Use `/pp`, `/pluginportal`, or `/ppm`. In the server console, omit `/`.
Use `/pp help <command>` for instructions, for example `/pp help update`.
Quote names, filenames, or version labels that contain spaces.

Plugin Portal uses one JAR for free and Premium features.
Search, view, list, install, update, and uninstall are free.
Premium commands require a valid key: `updateAll`, `recognize`, `recognizeAll`, `external`, `editor`, `import`, `export`, and `scan`.
Network management requires an active account entitlement. The hosted API checks this entitlement.
A permission does not grant network access. On Velocity, replace `/pp` with `/ppv`.

Help, hover hints, and command buttons use the alias that you entered.
For example, `/ppm help` suggests `/ppm list`, and `/ppv help` suggests `/ppv list`.
In chat, `/pp help <command>` shows the common options.
Hover over the advanced options line or `ⓘ Notes` to see the rest.
The console shows every option and note.
If arguments are absent or invalid, Plugin Portal shows the required syntax and the help command.
For example, `/ppv platform` shows `/ppv platform <plugin> --from <marketplace>` and `/ppv help platform`.

Command discovery and help require `pluginportal.view`.
For limited roles, grant this permission with the permissions for each action.
Players without it cannot see or complete the command root.
On Bukkit, operators and `pluginportal.admin` have local command access by default.
Velocity uses its permission provider. Give proxy administrators `pluginportal.admin`.

Network commands still require `pluginportal.network` and a hosted entitlement.

## Start here

1. Put `PluginPortal-<version>.jar` in `plugins/`.
2. Start the server.
3. Run `/pp info` to check the version, platform, and network connection.
4. Run `/pp search ViaVersion` to find a plugin.
5. Run `/pp install ViaVersion --from modrinth` to download it.
6. Restart the server to load the new JAR.

On Spigot, the first start needs HTTPS access to `repo.maven.apache.org`, where the server downloads Adventure.
If the console shows `Could not load 'plugins/PluginPortal.jar'` and `Error resolving libraries`, allow that host. Then restart the server.

Plugin Portal supports marketplace plugins from Modrinth, Hangar, SpigotMC, and free Voxel Shop (formerly Polymart) entries.
A marketplace entry must supply a JAR that you can download.
Plugin Portal does not support paid Voxel Shop downloads.

Plugin Portal manages Bukkit-compatible plugins and Velocity proxy plugins.
The experimental Sponge JAR (`PluginPortal-Sponge-<version>.jar`, in `mods/`) manages Sponge plugins from Modrinth and Ore, with the same `/pp` commands. It does not manage mods.
This release does not support BungeeCord or datapacks.

## Find and list plugins

| Command | Purpose |
| --- | --- |
| `/pp help [page or command]` | Shows help pages 1 to 3, or help for a command. |
| `/pp search <query> [--from <marketplace>] [--exact] [--page <number>] [--full]` | Searches the marketplace catalog. |
| `/pp view <name> [--from <marketplace>] [--byId] [--exact] [--page <number>]` | Shows marketplace details and available actions. |
| `/pp list [--all] [--untracked] [--outdated] [--external] [--detailed] [--page <number>] [--full]` | Lists local plugins and configured external plugins. |
| `/pp info` | Shows the exact version, platform, plan (Free or Premium), network connection, and number of changes that require a restart. Alias: `/pp version`. |

These commands require `pluginportal.view`.

Lists, search results, and the choices from `view` and `install` show eight entries per page in chat.
Use the page buttons or `--page 2` to continue.
Use `--full` to show every entry.
Unless you request a page, the console shows every entry.
Page numbers start at 1. Do not combine `--page` and `--full`.

List options:

- `--untracked` shows only JARs that Plugin Portal does not manage. It uses local files and does not check remote sources. Do not combine it with `--all`, `--outdated`, or `--external`.
- `--all` includes unrecognized JARs. Do not combine it with `--outdated` or `--external`.
- `--outdated` shows available marketplace and external updates. It shows failed checks separately.
- `--external` shows only configured external plugins.
- `--detailed` includes versions, IDs, and source details. Console output includes these details by default.

Use `modrinth`, `hangar`, `spigotmc`, or `polymart` (Voxel Shop) for `--from`. Case does not matter. The short form is `-F`.
For `/pp view` and `/pp install`, `--byId` requires `--from`.
They also take a Plugin Portal project ID, such as `prj_2VRe5PGysND9`, without `--byId` or `--from`.
Tab completion offers only the marketplaces that list the plugin you named.
On Modrinth, use the project ID, such as `P1OZGk5p`, instead of the URL slug.
For `search`, `view`, and `install`, `--exact` or `-e` matches the full plugin name without case sensitivity.
They look for plugins that fit this server. If none has the name, `view` and `install` still find a plugin with exactly that name, and `install` says why it does not fit.

## Install and update

| Command | Permission | Purpose |
| --- | --- | --- |
| `/pp install <name> [--from <marketplace>] [--channel <channel>] [--byId] [--exact] [--version <version>] [--ignoreServerType] [--ignoreMinecraftVersion] [--page <number>]` | `pluginportal.manage.install` | Downloads a compatible plugin JAR. |
| `/pp update <name> [--byId] [--ignoreOutdated] [--refresh] [--channel <channel>] [--version <version>] [--ignoreServerType] [--ignoreMinecraftVersion]` | `pluginportal.maintain.update` | Updates one tracked plugin. |
| `/pp updateAll [--ignoreOutdated]` | `pluginportal.maintain.update` | Updates tracked marketplace plugins. Premium. |
| `/pp blacklist [name] [--byId] [--page <number>] [--full]` | `pluginportal.maintain.update` | Changes the exclusion from `updateAll`. If you omit the name, lists exclusions. |
| `/pp platform <name> --from <marketplace> [--byId]` | `pluginportal.maintain.update` | Downloads a compatible version from another linked marketplace. |
| `/pp uninstall <name> [--byId]` | `pluginportal.manage.uninstall` | Removes a tracked plugin JAR. You can also use `/pp delete` or `/pp remove`. |
| `/pp install-url <url>` | `pluginportal.manage.install-url` | Downloads a JAR from a direct URL. Requires the console. |
| `/pp upgrade [--yes] [--channel <stable\|beta>]` | `pluginportal.admin` | Checks for a Plugin Portal update. Add `--yes` to download it. Add `--channel beta` to get beta releases. |

`/pp update` checks the tracked JAR before reporting that a plugin is current or already on the requested version.
If it cannot verify the file, check the permissions on the JARs it names.

If a tracked plugin's JAR is missing, run `/pp install <name>` again. Plugin Portal checks both the plugins folder and the update folder before reinstalling it.
After an install, update, uninstall, platform change, or self-upgrade, restart the server or proxy.
Plugin Portal stages Paper updates in its update folder, normally `plugins/update/`.
It stages Velocity updates in `plugins/pluginportal/pending-updates/`, and Sponge updates in `config/pluginportal/pending-updates/`.

`/pp list` marks installs, updates, and removals that require a restart with `Restart to apply`.
For updates, it also shows the staged version.
A tracked JAR that was in the plugins folder at the last start but did not load shows `not loaded at the last start; check the console`. A restart does not fix it; the server log says why it did not load.
While the server or proxy still has a removed plugin loaded, the plugin stays in the list.
`/pp info` reports how many changes apply after a restart.
`/pp reload` does not load JARs.

The Plugin Portal API picks the version and the file. Plugin Portal sends the server type, Minecraft version, Java version and your options, then installs the file in the answer.
It checks the file against the SHA-512 or SHA-256 in the answer before it stages the JAR, and refuses a file that does not match.
It also refuses a JAR that needs a newer Java version than the server runs, because the server would not load it.
If the answer has no hash, Plugin Portal downloads only over HTTPS from a marketplace host (Modrinth, Hangar or Spiget), checked again after redirects, and records the hashes of the file it got.
Plugin Portal tells the API which marketplaces `DownloadPlatforms.Disabled` turns off, and the API never picks them. An update stays on the marketplace you track the plugin on when that marketplace has the same version.
After an install or update, Plugin Portal shows the API's reason for the pick, for example `5.5.71: newest stable build for paper, listed for 1.21.4.`
If the plugin has no direct download, such as a paid plugin, Plugin Portal names the marketplace page to download it from.

Without a channel, the API picks the newest stable build. `--channel beta` (or `alpha`) also allows prereleases, and updates stay on that channel.
Plugin Portal never installs a build for another server type or another Minecraft version on its own.
If no build qualifies, the message gives the API's reason, then the skipped versions in three lines at most, stable builds first.
Versions with the same reason share a line, for example `5.12.3, 5.12.2, 5.12.1: built for folia/paper/velocity, not spigot.`
With `--from`, if another marketplace has a build for the server, the message names it and gives the install command for it. It leaves out prereleases.
Otherwise it gives the command for the alternative when there is one.
After an install, Plugin Portal reads the new JAR's `plugin.yml`, `paper-plugin.yml`, or `velocity-plugin.json`.
For each required dependency that is not on the server, it shows one line.
If the catalog knows the dependency's project, the line gives the exact install, for example `Multiverse-Portals needs Multiverse-Core. Install it: /pp install Multiverse-Core`.
Otherwise it gives a search, for example `WorldGuard needs WorldEdit. Find it: /pp search WorldEdit`.
It never installs dependencies on its own and ignores optional ones.
Click the command to fill it in. The console shows it as text, with the project ID and `--byId` for an exact install.

| Reason | Alternative |
| --- | --- |
| Only a beta or alpha build is compatible. | Install with that channel, for example `/pp install <id> --from modrinth --channel beta --byId`. The message shows the command. |
| The builds are listed only for other Minecraft versions. | Add `--ignoreMinecraftVersion`. The message shows the command. Plugin Portal warns that the build may not load. |
| Only a build for another server type is compatible, such as a Paper-only build on Spigot. | Add `--ignoreServerType`. The message names the server type, but does not show the command. The build may not load. |

`--ignoreServerType` tells the API the server is Purpur, so it accepts builds for Purpur, Paper, Spigot, and Bukkit.
It never accepts proxy or modded builds, and does nothing on Velocity.
On Folia, Plugin Portal still refuses a JAR that is not marked as supporting Folia.
`--ignoreMinecraftVersion` skips only the Minecraft version check. Add `--version <version>` to pick an exact build.
Marketplaces often list fewer Minecraft versions than a plugin supports, so the build may still work.
Plugin Portal does not save these options. `/pp update <name> --ignoreServerType` or `--ignoreMinecraftVersion` skips the check for one update. `updateAll` keeps both checks.
Short forms: `-T` for `--ignoreServerType`, `-M` for `--ignoreMinecraftVersion`, and `-S` for `--servers`.

Use `release`, `beta`, or `alpha` for `--channel`. Case does not matter. The API treats `alpha` like `beta`.
Tab completion offers all three channels.
For `--version`, tab completion offers the versions the API lists for the plugin, those that fit this server first.
While the list loads, it shows `(Loading versions...)`.

```text
/pp install P1OZGk5p --from modrinth --byId
/pp install "Plugin Name" --from modrinth --channel beta
/pp update "Plugin Name" --channel beta --refresh
/pp update "Plugin Name" --version "1.2.3"
```

Commands from 3.x still work. `/pp install "Plugin Name" MODRINTH beta` is the same as the `--from` and `--channel` form.
If you give a marketplace or channel both ways and they differ, Plugin Portal refuses the command.

Plugin Portal saves the selected channel for future updates.
Without a channel, it saves `release`. Plugin Portal 3.x reads that as stable builds only, so a downgrade keeps the plugin on stable builds.
An exact version must still be compatible.
If a version label exists on more than one channel, specify the channel too.
`updateAll` excludes exact versions that you select through a command.
The dashboard also excludes exact installs from automatic updates.
To permit bulk updates again, use `/pp blacklist <name>` to remove that exclusion.
To skip a plugin in every bulk update, add its name to `UpdateAll.Exclude` in `config.yml`.
`/pp blacklist` lists both kinds of exclusion. Config entries show `config.yml`.

The dashboard's **Install anyway** option bypasses Minecraft-version metadata, like `--ignoreMinecraftVersion`.
It still requires a JAR for the correct server platform.
The review step records this choice. The choice does not change future compatibility checks.

`--refresh` still parses and changes nothing. Every update asks the API, whose catalog checks the marketplaces for new versions every 15 minutes.
Even when the installed version is current, `--ignoreOutdated` permits a reinstall.
It does not bypass compatibility.

`updateAll` checks every tracked plugin in one request and uses exclusions.
It installs only updates that the API marks as within the same major version.
It lists other updates with the command to install each one, for example a new major version.
It reports excluded plugins, unavailable compatible versions, lookup failures, and download failures.
It does not check or count Plugin Portal itself. When a Plugin Portal upgrade is available, it shows one line with `/pp upgrade`.
One failed check does not stop checks for the other plugins.
It does not update external plugins. Use `/pp external updateAll` for those plugins.

A blacklist entry only affects marketplace bulk updates.
A manual update for one plugin still works. Plugin Portal refuses to uninstall itself.

After startup, Plugin Portal checks tracked plugins for updates in the background.
If updates are available, the console shows the count and the command to apply them, once per startup.
On Bukkit, players with `pluginportal.maintain.update` see the same notice when they join.
The count skips excluded plugins. Disable `EnabledFeatures.UPDATE` to turn off the notice.

## JAR names and manual replacements

Use `JarNames` in `config.yml` to name marketplace downloads. This example gives two plugins versioned filenames.

```yaml
JarNames:
  Format: "[PP] {plugin-name} ({source}).jar"
  RenameExisting: true
  Groups:
    Network:
      Format: "{plugin-name}-{version}.jar"
      Plugins: [ViaVersion, LuckPerms]
```

The first group that lists a plugin wins. Use names from `/pp list`. Capitalization does not matter.
`{source}` is the marketplace name, such as `MODRINTH`. `{version}` is the tracked version label.
Plugin Portal adds `.jar` if needed. Choose a pattern that gives each plugin a unique name.

Run `/pp reload` to use new names for future installs. An update keeps the installed filename until the server applies it.
When the server or proxy stops, Plugin Portal renames the files it named. Set `RenameExisting` to `false` to keep current names. It waits for the stop because a running plugin can still read its JAR by the old name.
Spigot cannot report a stop, so on Spigot existing files keep their names. New installs still use the format.
A file with a staged update keeps its name until a stop after the server applies the update.
Plugin Portal names a file when it installs it or when you run `/pp recognize` or `/pp recognizeAll`. A file you named stays as it is if you added it by hand, renamed it, or Plugin Portal found it on first start.
A rename never overwrites a file. If the destination exists, check the console and resolve the conflict by hand.
Plugin Portal does not use a filename that an external plugin uses.

If you replace a tracked JAR by hand, restart the server. Plugin Portal finds the new JAR by the plugin ID or name inside it and tracks it.
If no JAR has that ID or name, Plugin Portal stops tracking the plugin.
If two JARs have it, Plugin Portal does not update or remove that plugin. The console and `/pp list` name both files. Remove one and restart.
A copy left next to the tracked JAR also counts as a second JAR.

## Recognize installed JARs

These commands require a Premium key and `pluginportal.manage.recognize`.

```text
/pp recognize "Example.jar" [--channel <name>]
/pp recognizeAll [--channel <name>]
```

Recognition identifies files in `plugins/` by their hashes, in one request to the API, or by supported Voxel Shop metadata.
Plugin Portal tracks each file on the marketplace it came from, so its updates stay there.
If the same file is on several marketplaces, it uses one that `DownloadPlatforms.Disabled` does not turn off.
A partial filename must match one JAR.
Plugin Portal tracks recognized files and can rename them to its managed filename format.
Recognition skips Plugin Portal, tracked files, and configured external files.
`--channel` sets the future update channel for files that Plugin Portal recognizes by hash.

An unrecognized file does not prove that a plugin is defective.
The marketplace or API possibly does not have its hash.
If necessary, install the correct marketplace entry through Plugin Portal.
Before you replace manually installed files, make a backup of your server.

## External plugins

External sources require a Premium key and `pluginportal.manage.external`.
They use `external-plugins.yml`, separate from the marketplace records.
Plugin Portal supports GitHub Releases and GeyserMC. It does not support Jenkins.
See [external source configuration](docs/adapters.md) for complete examples.

| Command | Purpose |
| --- | --- |
| `/pp external add github <id> <owner> <repo> <asset> [--prereleases]` | Adds a GitHub source. The asset selector can be a name fragment or a regular expression. |
| `/pp external add geysermc <id> <project> <artifact>` | Adds a GeyserMC source. Use a server-compatible artifact, such as `spigot`. |
| `/pp external import github <id> <owner> <repo> <asset> <file> [--prereleases]` | Tracks an installed JAR from GitHub. |
| `/pp external import geysermc <id> <project> <artifact> <file>` | Tracks an installed JAR from GeyserMC. |
| `/pp external check <id>` | Checks the selected artifact without a download. |
| `/pp external install <id>` | Installs a configured entry. |
| `/pp external update <id>` | Stages an installed entry's update. |
| `/pp external uninstall <id>` | Checks each JAR against its saved hash before removing the plugin and any staged update. Keeps the configuration. |
| `/pp external invalidate <id>` | Makes the next eligible update download the artifact again. |
| `/pp external updateAll` | Updates installed entries with `manual` or `auto` policies. |
| `/pp external reload` | Reloads the external configuration. |

The `manual` policy requires an explicit update command.
The `auto` policy also checks and updates at startup.
The `disabled` policy prevents updates.

Use unique filenames. Plugin Portal rejects ambiguous asset matches and checks SHA-256 digests from the provider.
It also supports GitHub assets without a digest.
Do not add new entries to the old `adapters.yml` file.

## Premium key

A JAR from BuiltByBit or Voxel Shop contains your key. Plugin Portal saves it at the first start.
For other purchases, use `/pp key set <key>` to validate and save a key.
Access refreshes in the same session. A restart is not normally necessary.
Use `/pp info` to check the result. If no key is set, or the API rejected the key, it links to [Account](https://pluginportal.link/dashboard?tab=account). A refused Premium command shows the same link.
If you replaced a Premium JAR before its first start, link your purchase there. Under **API keys**, select **New key**. Run `pp key set <key>` in the console.
Key commands require `pluginportal.manage`.

| Command | Purpose |
| --- | --- |
| `/pp key` | Shows key instructions. |
| `/pp key set <key>` | Validates and saves a key. |
| `/pp key get` | Shows masked key status. In chat, the copy action contains the full key. |
| `/pp key clear` | Clears configured authentication and refreshes access. |

At startup, Plugin Portal checks `Authentication.ApiKey` in `config.yml`, then `pluginportal.txt`, then `mclicense.txt` on disk, then the key in a marketplace JAR.
These files are in `plugins/PluginPortal/`.
Keys never link a server or grant remote control.
See [marketplace license import](docs/marketplace-license-import.md).

Do not post a key, editor link, or token in a public issue.
Support only needs the plan from `/pp info`.

## Temporary web editor

Editor commands require a Premium key and `pluginportal.manage.editor`.

| Command | Purpose |
| --- | --- |
| `/pp editor` | Creates a temporary editor session and shows its link. |
| `/pp editor status` | Shows the connection and session status. |
| `/pp editor url` | Shows the active session link. |
| `/pp editor reconnect` | Reconnects the previous session. |
| `/pp editor stop` | Stops the session. |

In the console, these commands print the URL as text that you can copy.
Protect the link. It is a credential.
If the session expires or the editor reports no connected plugin, run `/pp editor` again.
Plugin Portal does not support `/pp connect`.

## Import, export, and diagnostics

| Command | Permission | Purpose |
| --- | --- | --- |
| `/pp export` | `pluginportal.manage.export` | Uploads tracked plugins with their marketplace, channel and hold to MCLogs. Premium. |
| `/pp import <mclogs-url>` | `pluginportal.manage.import` | Installs the exported plugins on their channels. Held plugins come back at their held version. Premium. |
| `/pp scan <file>` | `pluginportal.manage.scan` | Runs the bundled Hangar JAR scanner locally. Premium. |
| `/pp dump` | `pluginportal.dump` | Uploads a support dump to MCLogs. |
| `/pp support <code>` | `pluginportal.admin` | Uploads a diagnostic bundle with the 8-digit code from support. The bundle expires in 24 hours. |
| `/pp reload` | `pluginportal.manage.config` | Reloads the configuration and local plugin records. |

Export lists each tracked plugin with its marketplace, channel, and hold. A held plugin also records its version.
Import installs each plugin on its channel. A held plugin comes back at its held version and stays held; the others get the newest version.
Export is not a backup of configuration, plugin data, or external sources.
Make a separate backup of those files.
Import accepts an MCLogs URL and skips plugins that are already installed.

Review the scanner results. An alert does not prove that a JAR is malicious.
A result without an alert does not prove that a JAR is safe.

For a bug report, include the Plugin Portal version, server software, and Minecraft version.
Include the exact command, exact error, and steps to reproduce it.
Before you share a support dump link, review the dump.

## Configuration and files

| Path in `plugins/PluginPortal/` | Purpose |
| --- | --- |
| `config.yml` | Stores authentication, feature flags, disabled platforms, `updateAll` exclusions, telemetry, and webhook options. |
| `plugins.json` | Records tracked marketplace plugins, versions, channels, and exclusions from bulk updates. 4.0 adds each plugin's catalog project and version IDs and still reads files written by 3.x. |
| `external-plugins.yml` | Defines external sources and update policies. |
| `external-plugins-state.json` | Records installed and staged external versions, hashes, and check results. |
| `telemetry.json` | Counts installs, updates and Plugin Portal updates that succeeded or failed, by reason. Telemetry sends these counts when it is on. |

While an operation is in progress, do not edit the plugin records.
Before manual changes, make a backup of the files.
Use commands for normal maintenance.

`EnabledFeatures` contains `INSTALL`, `UPDATE`, `DELETE`, `LIST`, `RECOGNISE`, `IMPORT`, `EXPORT`, and `AUTOMATICALLY_UPDATE_PPP`.
A disabled feature blocks its related commands.
`AUTOMATICALLY_UPDATE_PPP` controls updates for Plugin Portal itself.
It does not schedule updates for all installed marketplace plugins.

Plugin Portal checks for its own update at each start, before the rest of the plugin loads, and again about every 12 hours while it runs.
It installs only releases signed by the Plugin Portal release keys, and it checks the SHA-256 of each download.
It checks the platform descriptor, the entry classes and the Java version before staging a JAR.
Stable installs get stable releases. Beta installs get beta and stable releases.
A release can roll out to a share of servers first; `/pp upgrade` skips that wait.
Automatic updates are on when `AUTOMATICALLY_UPDATE_PPP` is absent or set to `true`, `yes` or `on`.
Set it to `false` to turn updates off. An empty or unknown value also turns them off.
With automatic updates off, the console announces each new version once. It names the newest release that `/pp upgrade` can install without retrying a failed build. Run `/pp upgrade --yes` to download it.
If recovery skips that notice and Plugin Portal starts, the next check can still show it.
Plugin Portal still looks for a replacement if its version was pulled or falls below the minimum safe version.
Each check removes an update Plugin Portal staged if the signed release list pulls it or raises the minimum above it.
If you replace or remove the installed JAR while Plugin Portal runs, the next check or clean stop cancels its staged update.
On Paper, Folia and Spigot, a crash before that check or clean stop can still let the server overwrite your replacement. The server applies updates before Plugin Portal starts.
To replace Plugin Portal safely, stop the server first. Check the update folder for a staged copy before starting again.
On Paper, Folia and Spigot, Plugin Portal records the staged version and the SHA-256 of both the staged and installed JARs. It checks that record before contacting the update service, even after a plugin reload.
A full server `/reload` or a plugin manager loading the JAR can apply a staged update immediately. Paper and Folia can skip it on a plugin-only reload if the update folder was missing at startup.
If the update already loaded and the release is later pulled, the next automatic check stages a safe release when one is listed.
If a plugin reload leaves your `/pp upgrade --yes` update pending, the next successful check withdraws it when automatic updates are off, it was a retry or it used another channel. Run the command again after the reload with the same channel.
If you put a Plugin Portal JAR in the update folder yourself, self-updates pause until it loads or you delete it. The console warns you again if the running version is pulled.
Paper and Folia match the name `PluginPortal` in the JAR's descriptor under any filename. Spigot matches only the installed filename.
If a file with the installed name is unreadable or belongs to another plugin, delete it before restarting the server. A verified update can replace it.
Velocity and Sponge apply Plugin Portal's own update only at a clean stop during normal operation.
After an interrupted stop, they keep a pending JAR only if the latest verified release list still selects it for automatic installation. The console says when the verified update will apply. Keeping it does not send another Discord notice or count another update.

### Recovering from a failed start

After two unfinished starts in a row, Plugin Portal tries a verified fix first, then the last working JAR of a different version.
It skips backups that also failed twice. It can restore a working backup even if it was pulled or falls below the minimum, then check again on the next start.
Velocity and Sponge put the replacement in place immediately during recovery.
Paper, Folia and Spigot apply it from the update folder at the next restart.
If the updater placed a replacement during startup, it skips the rest of Plugin Portal for that start. Restart the server or proxy again to load the replacement.
If it could not place a replacement, it warns you and tries to start the installed version so you can still use the commands.

- Check the console for startup errors. If the console names two paths for a failed move, stop the server or proxy. Copy the first JAR over the installed JAR at the second path. Start the server or proxy again.
- After the first failed start, restart the server or proxy to try again. If it still fails and Plugin Portal has no replacement, stop it. Replace the Plugin Portal JAR in `plugins/` with another release by hand. On Sponge, use `mods/`. Start the server or proxy again.
- `/pp info` and `/pp upgrade` prefer the newest compatible release that has not failed twice here. If only retries are available, `/pp info` shows no offer and `/pp upgrade` warns you before a retry.
- When the upgrade offers a retry, run `/pp upgrade --yes` or `/ppv upgrade --yes` on Velocity. Restart after the download finishes.
- A successful start clears that version's failure record. Plugin Portal keeps recovery files in `self-update` inside its data folder.

### Other configuration settings

- `DownloadPlatforms.Disabled` lists marketplace names to exclude from downloads.
- `UpdateAll.Exclude` lists plugin names that `updateAll` skips. Names ignore case. The default is empty.
- `LastRunVersion` records the last Plugin Portal version that started. Plugin Portal writes it. After an upgrade, the console shows a short summary of changes once.
- `Onboarding.Done` records that the first start ran. On its first start, Plugin Portal looks up the plugins in the plugins folder by their exact file and prints a summary. With Premium, it tracks the ones the catalog knows and checks them for updates. Without Premium, it does nothing and runs on the first start after a key is added. It installs and updates nothing. If the catalog cannot be reached, it tries again on the next start. Remove the line to run it again.
- `Telemetry.Enabled` controls telemetry. At startup and when it queues its own update, Plugin Portal sends a random server ID, its current and queued versions, the platform, server software, Minecraft and Java versions, plugin counts and the outcome totals in `telemetry.json`. It sends no plugin names or license key data.
- `DiscordWebhook.Url` sets the notification destination. Keep it private.
- `Authentication.ApiKey` stores the configured key.

After you change supported configuration values, run `/pp reload`.
Use the key commands to change authentication.
Restart the server to apply JAR changes.

## Problems and solutions

| Problem | Action |
| --- | --- |
| Plugin Portal does not track a plugin | Run recognition, or install the plugin through Plugin Portal. Check `/pp list --all`. |
| A new upstream release is absent | Try `/pp update <name> --refresh`. If the release is still absent, report the marketplace URL and version. API catalog scans can have delays. |
| No compatible version is available | Read the reason in the message. Use the suggested command only if you accept the risk. Do not put a client mod or datapack in the plugin folder. |
| The download succeeded but the old code still runs | Restart the server to apply the staged update. |
| The API denies network access | Check the account purchase, node role, and link. Do not share the node credential or link code. |
| The editor session is absent | Run `/pp editor` again. |
| The external asset is ambiguous | Change the asset selector to match one JAR. |
| A command is disabled | Check `EnabledFeatures`. Run `/pp reload`. |

## Paid network management

1. Open the dashboard with your account.
2. Link your MC License key under Purchases, or use your verified purchase.
3. Run `/pp link` in the server console. Add `--name <name>` to choose the name. The default is the server folder name. To change the name later, click it on the server's panel in the dashboard.
4. The console prints `Open <url> and approve this server. Code: KX7P-42MD. Expires in 10 minutes.`
5. Open the link. Check the name, platform, versions, IP address, and time. Pick the network, then approve or deny.
6. The console prints `Linked to <network> as <name>. Remote plugin changes are off; run pp control enable to allow them.`

You can also enter the code in the dashboard under **Add server**.
Run `/pp link` again while the request waits to see the same code. Run `/pp link cancel` to stop it.
Networks are optional. The website creates the first network when you approve the first server.
API keys do not link servers.
The platform determines the role. A Velocity proxy uses `controller` and can send plugin changes to servers that allow them.
A Paper server uses `node` and reports its plugins.

Link and unlink require the console.
Network commands require `pluginportal.network` or the platform admin permission.
The proxy requires a current paid owner entitlement to list the network and send plugin changes.

Commands without a target flag remain local.
Remote commands require the action permission, `pluginportal.network`, and a proxy linked in the same network.
Use exact server names or UUIDs, or `all` for every linked server that is not revoked.
If names are duplicates, use UUIDs. Always specify the targets; type `all` on its own.
With `all`, plugin changes go only to servers that allow them, and `update` and `uninstall` skip servers without the plugin.

On a proxy, a server can also use its name from `velocity.toml`.
The proxy compares addresses: the ports must be equal, and the hosts must be equal or local (`127.0.0.1`, `localhost`, `0.0.0.0`, or empty).
If more than one server matches, the name does not apply.
Tab completion for `--servers` lists `all`, the linked servers, then the `velocity.toml` servers that are not linked.
Type `--servers` before the plugin name, and Tab completion lists plugins for every server type.
`--server` still works, but help and Tab completion show only `--servers`.
A server that is not linked cannot be a target. Run `/pp link` in that server's console.
The proxy never links a server or approves plugin changes on it.
If this proxy is not linked, tab completion shows `(link this proxy first: /ppv link)`.

| Command | Purpose |
| --- | --- |
| `/pp link [--name <name>]` | Prints a website link and a one-use code to approve this server. Requires the console. |
| `/pp link` | On a linked server, shows the account, network, node ID, role, connection, last error, approval for plugin changes, and restart count. |
| `/pp link cancel` | Stops the waiting link request. |
| `/pp unlink` | Disconnects this server in the dashboard, then removes the local credential and clears approval for plugin changes. If the dashboard cannot be reached, it unlinks locally and says so. Requires the console. |
| `/pp servers [--page <number>] [--full]` | Lists linked servers and proxies with their connection status. Marks servers with changes waiting for a restart as Restart needed. Run it on the proxy. |
| `/pp refresh --servers lobby,proxy` | Refreshes inventories on explicit targets, or every server with `--servers all`. Run it on the proxy. |
| `/pp history [operationId] [--page <number>] [--full]` | Shows operations and results for each target. Run it on the proxy. |
| `/pp list --servers lobby` | Shows a remote inventory. |
| `/pp list --servers all` | Shows only the plugins that need attention: updates with an [Update] button, out of sync, and pending restarts. A line counts the rest, with [Show all]. `--page` or `--full` lists every plugin. The console prints a table of every plugin. |
| `/pp install LuckPerms --from modrinth --servers lobby,proxy` | Installs a plugin on explicit targets. |
| `/pp update LuckPerms --servers lobby` | Updates one tracked remote plugin. |
| `/pp update LuckPerms --servers all` | Updates it on every server that has it and allows plugin changes. |
| `/pp uninstall LuckPerms --servers lobby` | Removes a tracked remote plugin. Keeps its data. |
| `/pp control [enable\|disable\|status]` | Approves or disables plugin changes from the dashboard and proxy on this target. Requires admin permission and the console. |

On Velocity, use `/ppv`. The server's `/pp` command remains available.
Remote `list` supports `--page`, `--full`, `--untracked`, `--all`, and `--detailed`.
Remote commands do not support `--outdated`, `--external`, `install --ignoreServerType`, `update --refresh`, or `update --ignoreOutdated`.
Remote installs and updates support `--ignoreMinecraftVersion`, with or without `--version`. Remote updates support `--ignoreServerType`.
A remote install finds the plugin for every server type, not only the proxy's. Each target installs its own build or gives the reason it cannot.
Remote results give the same reasons. To install a build for another server type, run the install in that server's console. To update to one, add `--ignoreServerType`.
After an install, update, uninstall, or refresh, each server's result appears in chat once every server has answered. After about a minute without an answer, one line says which servers are still pending, with a [Results] button for `/pp history <id>`.
For other Minecraft versions, the result says to retry with `--ignoreMinecraftVersion`, or to select **Install anyway** in the dashboard.
After a remote install or update, the result also gives the Minecraft version warning, the prerelease notice, and one line for each missing dependency.
A missing dependency names the project and marketplace when the marketplace lists it, for example `Multiverse-Portals needs Multiverse-Core. Install Multiverse-Core from Modrinth.` Otherwise it says to search.
Exact versions and release channels use the same install/update arguments as local commands.

The dashboard starts in read-only mode. It shows each linked server's status and plugin inventory.
Each target separately approves plugin changes from the dashboard and proxy through `RemoteControl.AllowWrites`.
The default is `false`. One approval covers both sources of plugin changes.

On a server, run `pp control enable` in the console.
On a proxy, run `ppv control enable` in the console.
The browser and editor cannot enable this option.
The API and JAR both enforce it. Use `disable` to remove approval.
Proxy command permissions still apply.

The old `dashboard` command is a compatibility alias for `control`.
Normal restarts retain approval. Unlink and a new link clear approval.
Plugin Portal removes the old `Dashboard` section and clears its approval.

Exclude `network-node.json` from server templates and shared backups. It is a credential, not configuration.
Plugin Portal keeps a waiting link request in memory only. The server receives only its own node credential, never a user session or API key.

Network lists show eight entries per chat page.
Hover for full IDs and result messages.
Click **Copy ID** to copy a full UUID.
Console output includes full IDs and messages.
Use `--page` or `--full` as with local lists.

For `--servers`, use server names or UUIDs with commas between them.
Quote names with spaces. Tab completion adds the quotes, and after `lobby,` it offers the other names. `refresh` always requires explicit targets.
For example, on Velocity:

```text
ppv refresh --servers lobby,proxy
ppv install Vebnzrzj --from modrinth --byId --servers lobby,proxy
ppv history
```

On a linked server, run `pp link` or `ppv link` to check the local link status without an API request.
If an older identity has no saved network name, the command shows the network UUID.

The dashboard also supports release channels, node revocation, inventory, operation history, and review of retry targets.
Each retry creates a new operation. Before a retry, inspect unknown results on disk.
The network skips offline nodes. It never queues work for a future connection or automatically retries plugin changes.

Network operations support catalog inventory, install, update, and uninstall.
Manage Plugin Portal itself with the local upgrade command.
Remote operations do not support arbitrary URLs, console commands, restarts, or configuration changes.
Local feature switches still apply. As locally, the blacklist only affects `updateAll`.

Restart each affected server or proxy to apply JAR changes.
Velocity applies staged replacements at graceful shutdown.
After a crash, the replacements stay staged until the next successful graceful shutdown.

See the [network architecture and operation guide](docs/network-mvp.md).
