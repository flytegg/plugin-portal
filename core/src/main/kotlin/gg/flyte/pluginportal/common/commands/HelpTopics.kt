package gg.flyte.pluginportal.common.commands

/**
 * One option or sub-form of a command. [flag] is what the player types (`--from`, `confirm`, `<code>`),
 * [value] its placeholder, [text] a short description and [note] the detail shown on hover.
 */
data class HelpOption(
    val flag: String,
    val value: String? = null,
    val text: String,
    val note: String? = null,
    val advanced: Boolean = false,
) {
    val usage get() = if (value == null) flag else "$flag $value"
}

/** Help for one `/pp` subcommand. [args] lists only the required arguments. */
data class CommandHelp(
    val name: String,
    val brief: String,
    val summary: String,
    val args: String = "",
    val options: List<HelpOption> = emptyList(),
    val notes: List<String> = emptyList(),
    val example: String? = null,
    val permission: String = "pluginportal.view",
    val aliases: List<String> = emptyList(),
) {
    val title get() = "/pp $name" + if (args.isEmpty()) "" else " $args"
    /** Required positional arguments only, for the one-line overview. */
    val shortTitle get() = "/pp $name" + args.split(' ').takeWhile { it.isNotEmpty() && !it.startsWith("--") }.joinToString("") { " $it" }
    /** What a click fills in: the command plus any leading required flag. */
    val suggestion get() = if (args.isEmpty() && options.isEmpty()) "/pp $name"
        else "/pp $name " + args.split(' ').takeWhile { it.startsWith("--") }.joinToString("") { "$it " }
    val common get() = options.filterNot { it.advanced }
    val advanced get() = options.filter { it.advanced }

    fun suggestion(option: HelpOption) =
        if (option.flag.startsWith("<")) "/pp $name " else "/pp $name ${option.flag} "
}

private const val MARKETPLACES = "Marketplaces: modrinth, hangar, spigotmc or polymart."
private val from = HelpOption("--from", "<marketplace>", "Choose the marketplace", "Short form -F. $MARKETPLACES")
private val byId = HelpOption("--byId", text = "Treat <plugin> as an ID", note = "Requires --from. On Modrinth, use the project ID, not the slug.")
private val exact = HelpOption("--exact", text = "Match the full name", note = "Short form -e. Case does not matter.")
private fun page(advanced: Boolean = false) = HelpOption("--page", "<number>", "Show another page", "Chat shows eight entries per page.", advanced)
private fun full(advanced: Boolean = false) = HelpOption("--full", text = "Show every entry", note = "Use --full or --page, not both. Console shows every entry.", advanced = advanced)
/** `--server` still works but is left out of help and completion: `--servers` takes one name or many. */
private fun servers(action: String, note: String? = null) =
    HelpOption("--servers", "<names|all>", "$action other servers", listOfNotNull("Short form -S. One name or UUID, several with commas, or all. On a proxy, velocity.toml names work too.", note).joinToString(" "), advanced = true)
private val channel = HelpOption("--channel", "<channel>", "Allow beta or alpha builds", "Channels: release, beta or alpha. Without --channel the newest release installs, or a beta if no release fits.")
private val savedChannel = HelpOption("--channel", "<channel>", "Save a channel for updates", "Channels: release, beta or alpha.")

/** Every help topic, in overview order within [helpPages]. */
val helpTopics: List<CommandHelp> = listOf(
    CommandHelp(
        "list", "Installed plugins", "Show installed plugins and their sources.",
        options = listOf(
            HelpOption("--outdated", text = "Check for updates", note = "Shows marketplace and external updates without installing. Failed checks show separately."),
            HelpOption("--all", text = "Include unrecognized JARs", note = "Do not combine with --outdated or --external."),
            HelpOption("--untracked", text = "Only unmanaged JARs", note = "Uses local files only. Do not combine with --all, --outdated or --external."),
            HelpOption("--external", text = "Only external plugins"),
            HelpOption("--detailed", text = "Versions, IDs and sources", note = "Console output includes these details by default."),
            page(advanced = true), full(advanced = true),
            servers("View", "Several servers show only plugins with an update, different versions or a pending restart; --page or --full lists all. Remote lists do not support --outdated or --external."),
        ),
        notes = listOf("Pending changes show Restart to apply, with the staged version for updates."),
        example = "list --outdated",
    ),
    CommandHelp(
        "manual-update", "Review JARs", "Review a JAR replaced by hand.", "<action>",
        options = listOf(
            HelpOption("list", text = "Show possible matches"),
            HelpOption("accept", text = "Track the selected JAR"),
            HelpOption("reject", text = "Stop tracking and keep the JAR"),
        ),
        notes = listOf("Use list to get the full command for each JAR.",
            "After accept or reject, give the marketplace, plugin ID and hash prefix."),
        example = "manual-update list",
        permission = "pluginportal.maintain.update",
    ),
    CommandHelp(
        "search", "Find a plugin", "Search the marketplace catalog.", "<query>",
        options = listOf(from.copy(text = "Search one marketplace"), exact, page(), full()),
        notes = listOf("Quote queries with spaces."),
        example = "search ViaVersion --from modrinth",
    ),
    CommandHelp(
        "view", "Plugin details", "Show marketplace details for a plugin.", "<plugin>",
        options = listOf(from, byId, exact, page(advanced = true).copy(text = "Show more matches", note = "Use it when several plugins match.")),
        example = "view LuckPerms --from modrinth --exact",
    ),
    CommandHelp(
        "install", "Install a plugin", "Download a compatible plugin JAR.", "<plugin>",
        options = listOf(
            from, channel,
            HelpOption("--version", "<version>", "Install an exact version", "An exact version is excluded from updateAll."),
            byId, exact,
            HelpOption("--ignoreServerType", text = "Allow other server types", note = "Short form -T. Accepts Purpur, Paper, Spigot and Bukkit builds. They may not load. Not with --servers.", advanced = true),
            HelpOption("--ignoreMinecraftVersion", text = "Skip the version check", note = "Short form -M. Installs the newest build for this server type, whatever Minecraft version it lists. Add --version to pick one.", advanced = true),
            page(advanced = true).copy(text = "Show more matches"),
            servers("Install on"),
        ),
        notes = listOf(
            "Restart the server to load the plugin.",
            "Quote names with spaces.",
            "A refusal shows why and the command for the alternative.",
        ),
        example = "install LuckPerms --from modrinth",
    ),
    CommandHelp(
        "update", "Update a plugin", "Update one tracked plugin.", "<plugin>",
        options = listOf(
            HelpOption("--refresh", text = "Kept for 3.x", note = "Every update asks the API. Local only."),
            channel.copy(note = "Channels: release, beta or alpha."),
            HelpOption("--version", "<version>", "Pick an exact version", "An exact version is excluded from updateAll."),
            HelpOption("--ignoreOutdated", text = "Reinstall", note = "Reinstalls the version the API picks, even when it is the installed one. Local only."),
            byId,
            HelpOption("--ignoreServerType", text = "Allow other server types", note = "Short form -T. Accepts Purpur, Paper, Spigot and Bukkit builds. They may not load.", advanced = true),
            HelpOption("--ignoreMinecraftVersion", text = "Skip the version check", note = "Short form -M. Updates to the newest build for this server type, whatever Minecraft version it lists. updateAll keeps the check.", advanced = true),
            servers("Update on"),
        ),
        notes = listOf("Restart the server to apply the update."),
        example = "update LuckPerms --refresh",
    ),
    CommandHelp(
        "blacklist", "Skip bulk updates", "List or toggle plugins that updateAll skips.",
        options = listOf(
            HelpOption("<plugin>", text = "Toggle one plugin", note = "The plugin stays tracked. A deliberate /pp update still works."),
            byId, page(), full(),
        ),
        notes = listOf("The list includes names from UpdateAll.Exclude in config.yml."),
        example = "blacklist LuckPerms",
    ),
    CommandHelp(
        "uninstall", "Remove a plugin", "Delete a tracked plugin JAR.", "<plugin>",
        options = listOf(byId, servers("Remove from")),
        notes = listOf("The plugin data folder stays.", "Restart the server to unload the plugin.", "Alias: /pp delete."),
        example = "uninstall LuckPerms",
        aliases = listOf("delete"),
    ),
    CommandHelp(
        "info", "Version and connection", "Show version, platform, plan and network.",
        notes = listOf("Also shows how many changes wait for a restart.", "Alias: /pp version."),
        aliases = listOf("version"),
    ),
    CommandHelp(
        "editor", "Open the browser editor", "Open a temporary browser editor session.",
        options = listOf(
            HelpOption("status", text = "Check the connection"),
            HelpOption("url", text = "Show the editor link", note = "Treat the editor URL as a secret."),
            HelpOption("reconnect", text = "Reconnect the session"),
            HelpOption("stop", text = "End the session"),
        ),
        notes = listOf("Premium.", "Treat the editor URL as a secret.", "/pp connect is not supported."),
        example = "editor status",
    ),
    CommandHelp(
        "updateAll", "Update tracked plugins", "Update every tracked marketplace plugin.",
        options = listOf(HelpOption("--ignoreOutdated", text = "Reinstall current versions")),
        notes = listOf(
            "Premium. Restart to apply updates.",
            "Installs only updates within the same major version; lists the rest with their update command.",
            "Excluded plugins are skipped. See /pp blacklist.",
            "Names in UpdateAll.Exclude in config.yml are skipped too.",
            "External plugins use /pp external updateAll.",
        ),
        example = "updateAll",
    ),
    CommandHelp(
        "recognize", "Track a local JAR", "Track a JAR that a marketplace recognizes.", "<file>",
        options = listOf(savedChannel),
        notes = listOf("Premium.", "The file must be in plugins/.", "Plugin Portal renames the file at the next stop."),
        example = "recognize LuckPerms.jar",
    ),
    CommandHelp(
        "recognizeAll", "Track unrecognized JARs", "Recognize every untracked JAR in plugins/.",
        options = listOf(savedChannel),
        notes = listOf("Premium.", "Plugin Portal skips itself and managed external files.", "An unknown file stays untracked."),
        example = "recognizeAll --channel beta",
    ),
    CommandHelp(
        "external", "GitHub and GeyserMC plugins", "Manage GitHub Releases and GeyserMC plugins.", "<action>",
        options = listOf(
            HelpOption("check", "<id>", "Check without downloading"),
            HelpOption("install", "<id>", "Install a configured entry"),
            HelpOption("update", "<id>", "Stage an update"),
            HelpOption("add github", "<id> …", "Add a GitHub source", "/pp external add github <id> <owner> <repo> <asset> [--prereleases]"),
            HelpOption("add geysermc", "<id> …", "Add a GeyserMC source", "/pp external add geysermc <id> <project> <artifact>"),
            HelpOption("import github", "<id> …", "Track an installed JAR", "Same as add, with <file> before flags.", advanced = true),
            HelpOption("import geysermc", "<id> …", "Track an installed JAR", "Same as add, with <file> at the end.", advanced = true),
            HelpOption("uninstall", "<id>", "Remove the JAR", "Keeps the configuration.", advanced = true),
            HelpOption("invalidate", "<id>", "Download again next update", advanced = true),
            HelpOption("updateAll", text = "Update every entry", note = "Entries with manual or auto policies.", advanced = true),
            HelpOption("reload", text = "Reload the configuration", advanced = true),
        ),
        notes = listOf(
            "Premium.",
            "Configuration: plugins/PluginPortal/external-plugins.yml",
            "Uninstall keeps configuration. Restart after file changes.",
        ),
        example = "external update geyser",
    ),
    CommandHelp(
        "import", "Import an exported list", "Install plugins from a /pp export link.", "<mclogs-url>",
        notes = listOf("Premium.", "Each plugin comes back on its channel; held plugins at their held version."),
        example = "import https://mclo.gs/abc123",
    ),
    CommandHelp(
        "export", "Share your plugin list", "Export tracked plugins to MCLogs.",
        notes = listOf("Premium.", "This is not a server backup.", "External plugins and configuration are not included."),
    ),
    CommandHelp(
        "scan", "Scan a local JAR", "Scan a local JAR with the bundled scanner.", "<file>",
        notes = listOf("Premium.", "A scan result does not guarantee that a plugin is safe."),
        example = "scan LuckPerms.jar",
    ),
    CommandHelp(
        "servers", "Connected servers", "List the servers on your network.",
        options = listOf(page(), full()),
        notes = listOf("Controller access is required.", "Target servers by name or UUID with --servers, or all of them with --servers all.", "Restart needed marks servers with changes waiting for a restart.", "Each server must link in its own console before you can target it."),
        permission = "pluginportal.network",
    ),
    CommandHelp(
        "link", "Link to your network", "Link to your network, or show the link status.",
        options = listOf(
            HelpOption("--name", "<name>", "Name it on the network", note = "Defaults to the server folder name."),
            HelpOption("cancel", text = "Cancel the waiting request"),
        ),
        notes = listOf(
            "Prints a website link and a code. Open the link and approve it.",
            "Run it again to see the same code. Codes expire after 10 minutes.",
            "Once linked, shows account, network, connection, write approval and restart count.",
            "Console only. Writes start disabled.",
        ),
        example = "link --name lobby",
        permission = "pluginportal.network",
    ),
    CommandHelp(
        "unlink", "Leave your network", "Disconnect from your network.",
        notes = listOf("Console only. Removes the local credential.", "Revoke it in your dashboard as well."),
        permission = "pluginportal.network",
    ),
    CommandHelp(
        "refresh", "Refresh inventories", "Refresh plugin inventories on chosen servers.", "--servers <names|all>",
        notes = listOf("Controller only.", "Offline servers are skipped.", "Type all to refresh every server; there is no implicit all."),
        example = "refresh --servers lobby,survival",
        permission = "pluginportal.network",
    ),
    CommandHelp(
        "history", "Network operation results", "Show recent network operations.",
        options = listOf(HelpOption("<operationId>", text = "Results for one operation"), page(), full()),
        permission = "pluginportal.network",
    ),
    CommandHelp(
        "control", "Remote writes, console only", "Approve remote plugin changes on this server.",
        options = listOf(
            HelpOption("enable", text = "Allow remote changes"),
            HelpOption("disable", text = "Block remote changes"),
            HelpOption("status", text = "Show the current approval"),
        ),
        notes = listOf(
            "Console only. Remote plugin changes start disabled.",
            "Approval covers dashboard and controller writes.",
            "Alias: /pp dashboard.",
        ),
        example = "control status",
        permission = "pluginportal.admin",
        aliases = listOf("dashboard"),
    ),
    CommandHelp(
        "reload", "Reload configuration", "Reload Plugin Portal's configuration files.",
        notes = listOf(
            "Reloads config.yml, plugins.json and external-plugins.yml.",
            "Does not reload plugins or apply staged updates.",
        ),
        aliases = listOf("config"),
    ),
    CommandHelp(
        "key", "Manage your API key", "Set, show or clear your catalog key.",
        options = listOf(
            HelpOption("set", "<key>", "Save a key", "A catalog or legacy purchase key."),
            HelpOption("get", text = "Show the saved key", note = "The key is masked."),
            HelpOption("clear", text = "Remove the saved key"),
        ),
        notes = listOf("Keys never link a server or grant remote control.", "Do not share keys, or screenshots and logs with keys."),
        example = "key get",
    ),
    CommandHelp(
        "upgrade", "Update Plugin Portal", "Check for a Plugin Portal update.",
        options = listOf(
            HelpOption("--yes", text = "Download the update", note = "Restart the server to apply it."),
            HelpOption("--channel", "<channel>", "Use beta or alpha", "The default channel is release."),
        ),
        example = "upgrade --yes",
    ),
    CommandHelp(
        "platform", "Change marketplace", "Switch a plugin to another marketplace.", "<plugin> --from <marketplace>",
        options = listOf(byId.copy(note = "Treat <plugin> as the project ID.")),
        notes = listOf("The source must be the same merged plugin.", MARKETPLACES, "Restart after the download."),
        example = "platform LuckPerms --from modrinth",
    ),
    CommandHelp(
        "install-url", "Direct install, console only", "Download a JAR from a direct URL.", "<url>",
        notes = listOf("Console only. Restart to load it.", "Use a trusted source.", "A raw URL sets no marketplace update source."),
        example = "install-url https://example.com/plugin.jar",
    ),
    CommandHelp(
        "dump", "Support diagnostics", "Upload sanitized diagnostics for support.",
        notes = listOf("Review diagnostic files before you share them publicly."),
    ),
    CommandHelp(
        "support", "Send a support bundle", "Upload diagnostics with a support code.", "<code>",
        notes = listOf("Plugin Portal support gives you the 8-digit code.", "The bundle expires after 24 hours."),
        example = "support 12345678",
        permission = "pluginportal.admin",
    ),
    CommandHelp(
        "help", "Command help", "Show help pages, or help for one command.",
        options = listOf(
            HelpOption("<command>", text = "Help for one command"),
            HelpOption("<page>", text = "Open page 1 to 3"),
        ),
        example = "help install",
    ),
)

/** Overview pages. `help` is reachable from every page, so it is not listed. */
val helpPages: List<Pair<String, List<String>>> = listOf(
    "Plugins" to listOf("list", "search", "view", "install", "update", "blacklist", "manual-update", "uninstall", "info"),
    "Premium tools" to listOf("editor", "updateAll", "recognize", "recognizeAll", "external", "import", "export", "scan"),
    "Network and settings" to listOf(
        "servers", "link", "unlink", "refresh", "history", "control",
        "reload", "key", "upgrade", "platform", "install-url", "dump", "support",
    ),
)

/** Finds a topic by name or alias, ignoring case. */
fun helpTopic(topic: String): CommandHelp? = helpTopics.firstOrNull { help ->
    help.name.equals(topic, ignoreCase = true) || help.aliases.any { it.equals(topic, ignoreCase = true) }
}
