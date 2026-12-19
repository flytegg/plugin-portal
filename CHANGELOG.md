# Changelog

## 4.0.0-beta.3 (unreleased)

- Show the build's Minecraft range next to **Version** in `/pp view`, as in `Version: 5.4.150 (1.18.2 - 26.3)`. Hover over it for Folia support, and for the range when a long version number leaves no room.
- Name managed JARs with `JarNames` in `config.yml`: a format with `{plugin-name}`, `{source}` and `{version}`, and groups per plugin. Updates are staged under the installed name. Plugin Portal renames only the JARs it named, only when the server stops, and never onto a file that exists.
- Follow a plugin's JAR when the owner replaces it by hand. Two JARs for one plugin hold its updates, and `list`, `update` and `recognize` name both files.
- Download into a `.part` file, so a crash never leaves a half-written JAR in `plugins/`.
- Keep tracked plugins when a JAR or the plugins folder can't be read, and let other plugins install, update and uninstall. Name the file and give permission advice. Verify the tracked JAR before reporting a plugin is current. Let `/pp install` reinstall it if both the installed and staged copies are gone.
- Check both the installed and the staged JAR before an external uninstall, and say how to finish a refused one.
- Refuse `/pp reload` while a plugin change is saving.
- Accept `remove` as an alias for `uninstall`.
- Say when a search got no answer, instead of "No plugin matches".
- Check for Plugin Portal updates every 12 hours, not only at startup.
- Check that Plugin Portal can load a downloaded JAR. Withdraw pulled updates and skip releases below the minimum safe version.
- On Velocity and Sponge, apply Plugin Portal's own updates only at a clean stop during normal operation. Check an interrupted update against the latest signed release list before keeping it. Tell the owner when it will apply. Count a new download and send the Discord notice only when Plugin Portal stages the JAR.
- Cancel a staged self-update at the next check or clean stop if you replace or remove the installed JAR. On Paper, Folia and Spigot, a crash before then can still let the server apply the staged update over your replacement.
- Check staged JARs against the installed JAR before contacting the update service after a reload. A server or plugin reload can apply an update immediately. If a manual upgrade stays pending, run it again after a reload when automatic updates are off, you retried a failed version or you chose another channel.
- Pause self-updates for an owner's JAR in the update folder. Paper and Folia match the plugin name in the descriptor. Spigot matches the installed filename. If Plugin Portal had staged an update, the warning says it removed it. Warn again if the running release is pulled. Name invalid files to delete before a restart.
- Count failed starts on Sponge too. After two unfinished starts, try a staged fix, then the last working JAR of a different version. Skip backups that failed twice. Velocity and Sponge put the restored JAR in place at once. Paper, Folia and Spigot apply it from the update folder at the next restart.
- Skip the rest of startup only when recovery placed a replacement. Restart the server or proxy to load it. Otherwise Plugin Portal warns you and tries to start. If the move failed, stop the server or proxy and copy the JAR between the paths in the console before starting again. If startup keeps failing, replace the Plugin Portal JAR by hand.
- Keep the older working backup when startup fails with a fix pending. Close only resources that started. Re-enabling Plugin Portal no longer waits for a cancelled download.
- Prefer the newest release that has not failed twice here in the console, `/pp info` and `/pp upgrade`. Only `/pp upgrade` offers a retry when no other update fits. It warns before the retry.
- Explain rollback after the first failed start. Give manual replacement steps once when there is no backup. Show any skipped update notice at the next check after recovery.
- Write installs to the action history again, and name the Sponge console there.
- The `/pp upgrade` button fills in `/pp upgrade --yes` for you to confirm instead of running it.
- Turn automatic updates off for empty or unknown `AUTOMATICALLY_UPDATE_PPP` values. Omitting the setting keeps them on.
- Send no license key data with telemetry. Without a key, or with one the API rejects, `/pp info` and a refused Premium command link to the account's API keys. The console warning for a rejected key gives the address.
- Support Minecraft 26.4.

## 4.0.0-beta.2 (2026-12-12)

- Give `--from` the short form `-F` on install, view, search, and platform.
- Add `--exact` (`-e`) to `search`. It keeps only plugins with the full name, as on view and install.
- Add `--ignoreServerType` (`-T`) to `update`, with the same rules as install. Remote updates refuse it, like remote installs.
- Complete `--version` on install and update with the plugin's versions, newest first, versions that fit the server first. Completion reads a cached version list and never waits.
- Remove `--isConsole` from `/pp editor` and `/pp editor url`. The console always gets the link as text.
- Show only `/pp reload` in help and tab completion. `/pp config reload` and `/pp config refresh` still work.
- Name a missing dependency by its project name in remote results, not its marketplace ID.
- Name `--ignoreMinecraftVersion` in remote refusals for other Minecraft versions, as well as the dashboard's **Install anyway**.
- Describe `/pp support <code>` correctly in help, and list every flag and short form in help.
- Let `--ignoreMinecraftVersion` work alone on install and update, locally and on remote targets. It picks the newest build for the server type, and Plugin Portal warns after the install when the build lists other Minecraft versions.
- Install the newest compatible beta (or alpha) when a plugin has no compatible release, and say so. Releases still win when one fits; `--channel` still forces a channel. Updates follow the same rule.
- After an install, name each required dependency that is not on the server, with the install command. Dependencies are never installed automatically.
- Add server inventory to the account dashboard and support links to MC License purchases.
- Link a server by running `pp link` (or `ppv link`) in its console and approving the printed code on the website. Do not import embedded keys.
- Use read-only remote control by default. Console approval on each target permits plugin changes from the dashboard and proxy.
- Add install/update/uninstall from the inventory with catalog search, review of fixed targets, and explicit retries.
- Preserve stable downloads and offer an explicit v4 beta download.
- Separate linking, transport, durable execution, and storage into network files.
- Add link, unlink, servers, history, and control commands. Retain the dashboard alias.
- Support explicit names or UUIDs for targets on install, update, uninstall, and list.
- Complete quoted server names and targets with commas. Do not block Bukkit while network requests execute.
- Keep Plugin Portal self-upgrades local. Report duplicate installs clearly.
- Preserve configuration, plugin records, blacklists, key files, and plugin data from released 3.x versions on upgrade.
- Add link status and explicit inventory refresh through `refresh --servers`.
- Report loaded plugins and staged installs, updates, and removals. Show changes that require a restart in list, info, and link output.
- Remove `/pp network …` and `/ppnetwork` in this beta. Use `link`, `unlink`, `servers`, `history`, `refresh`, and plugin commands with explicit targets.
- Tell the console once per startup, and Bukkit operators on join, how many tracked plugins have updates.
- Add `UpdateAll.Exclude` to `config.yml`. `updateAll` skips listed plugin names and says why.
- Page the plugin choices from `view` and `install`, and the `blacklist` list, eight per chat page. The console still shows every entry.
- Show a short summary of 4.0 changes in the console once after an upgrade, with a link to the upgrade notes.
- Choose a marketplace with `--from <marketplace>` and a channel with `--channel <channel>` on install, view, search, and platform, in any case. The 3.x positional forms still work. Tab completion offers only marketplaces that list the plugin and channels with a build for the server.

## Unreleased

### 4.0.0-beta.1 universal network candidate

- Hide command roots, completions, and help from players without view access.
- Add compact help pages and paged network results with copyable IDs.
- Show the exact beta version and connection immediately in the info command.
- Match the centered Bukkit info card and keep detail lines at normal weight.
- Keep the invoked command alias in help, hover hints, and action buttons.
- Show help for the attempted command when arguments are missing or invalid.
- Package one JAR with shared core and Bukkit and Velocity entrypoints.
- Make all local tools free, including recognition, bulk updates, and the editor.
- Add paid network enrollment and scoped proxy commands for inventory, install,
  update, and uninstall across explicit backend and proxy targets.
- Select artifacts for each platform and stage Velocity updates at shutdown.
- Persist operation results and recover connections without replaying mutations.
- Fix cache removal and uninstalling installed plus pending plugin versions.
- Enforce hosted authorization rather than embedding account keys in universal JARs.
- Publish the architecture, recovery, security, and local integration workflow.

The candidate is built and tested locally on Paper 1.21.11 and Velocity 3.4.0 with
Java 21. It is not published or deployed to production.

### 3.8.9 candidate

Prepared for release. The JAR is not published yet.

- Fix startup and marketplace access on legacy Paper servers, including 1.8.8.
- Add `/pp list --untracked` for local JARs that Plugin Portal does not manage.
- Add chat pagination for lists and search results. Use `--full` for all results.
- Show usable commands and details in the server console.
- Fix command-specific help and install option ordering.
- Honor explicit reinstalls of the current version.
- Explain skipped plugins during bulk updates.
- Update command, setup, and contributor documentation.

Use Java 17 or later, and meet your server's Java requirements. Tests cover Paper
1.8.8 and 1.21.11 with Java 21, and Paper 26.2 and 26.3 beta with Java 25.
The API metadata fix and marketplace refresh for Paper 26.3 are deployed.
Existing Plugin Portal 3.8.7 works with the corrected API without a plugin upgrade.
The 3.8.9 JAR also preserves its saved installation data on upgrade.
