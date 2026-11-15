package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.Constants
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.adapters.external.ExternalPluginConfig
import gg.flyte.pluginportal.common.adapters.external.ExternalPluginState
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.commands.lamp.EnabledCommand
import gg.flyte.pluginportal.common.commands.lamp.Features
import gg.flyte.pluginportal.common.managers.ExternalPluginManager
import gg.flyte.pluginportal.common.managers.ExternalPluginResult
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.runtime.PluginInventory
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.util.HashType
import gg.flyte.pluginportal.common.util.async
import gg.flyte.pluginportal.common.util.isJarFile
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor.YELLOW
import java.io.File
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.Switch
import revxrsal.commands.annotation.Flag
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.ServerTargetSuggestionProvider

@Command("pp", "pluginportal", "ppm")
class ListSubCommand {

    @EnabledCommand(Features.LIST)
    @Subcommand("list")
    @CommandPermission("pluginportal.view")
    fun listCommand(
        audience: Audience,
        actor: PortalCommandActor,
        @Switch("detailed") detailed: Boolean = false,
        @Switch("all") all: Boolean = false,
        @Switch("untracked") untracked: Boolean = false,
        @Switch("outdated") outdated: Boolean = false,
        @Switch("external") externalOnly: Boolean = false,
        @Optional @Flag("page") page: Int? = null,
        @Switch("full") full: Boolean = false,
        @Optional @Flag("server") @SuggestWith(ServerTargetSuggestionProvider::class) server: String? = null,
        @Optional @Flag(value = "servers", shorthand = 'S') @SuggestWith(ServerTargetSuggestionProvider::class) servers: String? = null,
    ) {
        if (ServerTargets.requested(actor, server, servers) { selection ->
            require(!outdated && !externalOnly) { "Remote inventory does not support --outdated or --external." }
            require(!untracked || !all) { "Use --untracked without --all." }
            ServerTargets.list(actor, selection, page, full, untracked)
        }) return

        async {
            if (page != null && page < 1) return@async audience.sendFailure("Page must be at least 1")
            if (full && page != null) return@async audience.sendFailure("Use either --full or --page, not both")
            if (all && outdated) return@async audience.sendFailure("Use either --all or --outdated, not both")
            if (all && externalOnly) return@async audience.sendFailure("Use either --all or --external, not both")

            if (untracked && (all || outdated || externalOnly)) {
                return@async audience.sendFailure("Use --untracked without --all, --outdated, or --external")
            }
            if (untracked) {
                val jars = findUnrecognizedJars(LocalPluginCache.toList())
                if (jars.isEmpty()) return@async audience.sendInfo("No untracked JARs found.")
                val rows = jars.map { jar ->
                    "Unrecognized JARs" to {
                        if (detailed || audience.isConsole()) getDetailedUnrecognizedJarLine(jar, audience.isConsole())
                        else getCompactUnrecognizedJarLine(jar, false)
                    }
                }
                return@async sendPagedRows(audience, rows, page, full,
                    "/pp list --untracked" + if (detailed) " --detailed" else "")
            }

            val inventory = PluginPortalBase.plugin.inventory.snapshot()
            val restartEntries = inventory.plugins.filter { it.state != "running" }
            val removals = if (externalOnly || outdated) emptyList() else restartEntries.filter { it.state == "staged-removal" }
            fun restartTag(plugin: LocalPlugin): Component = restartTag(restartEntries.firstOrNull {
                it.managed?.platform == plugin.platform && it.managed.platformId == plugin.platformId
            })
            val plugins = if (externalOnly) emptyList() else LocalPluginCache
                    .sortedBy { plugin -> plugin.name }
                    .filter { plugin -> plugin.name != PluginPortalBase.plugin.description.name }
            val failedMarketplaceChecks = mutableListOf<Pair<LocalPlugin, String>>()
            val marketplaceUpdates = if (outdated && plugins.isNotEmpty()) {
                val remotes = API.getAllPluginsByPlatformIds(plugins.map(LocalPlugin::platformWithId))
                    ?: return@async audience.sendFailure("Can't check for updates: the marketplace did not answer.")
                plugins.mapNotNull { local ->
                    val remote = remotes[local.platform]?.get(local.platformId)
                    if (remote == null) {
                        failedMarketplaceChecks += local to "Not found in the marketplace"
                        return@mapNotNull null
                    }
                    try {
                        if (local.targetUpdateVersion(remote, includeCurrent = true) == null) {
                            failedMarketplaceChecks += local to "No compatible version found"
                            null
                        } else local.targetUpdateVersion(remote)?.let { version -> MarketplaceUpdate(local, version) }
                    } catch (error: Exception) {
                        failedMarketplaceChecks += local to "Could not check for updates"
                        null
                    }
                }
            } else emptyList()
            val checkedExternalPlugins = ExternalPluginManager.configuredPlugins().map { (config, state) ->
                ExternalListEntry(config, state, ExternalPluginManager.check(config.id))
            }
            val externalPlugins = if (outdated) {
                checkedExternalPlugins.filter { entry -> entry.state?.installed != null && entry.check.updateAvailable }
            } else checkedExternalPlugins
            val failedExternalChecks = if (outdated) {
                checkedExternalPlugins.filter { entry -> entry.state?.installed != null && !entry.check.success }
            } else emptyList()
            val unrecognizedJars = if (all) findUnrecognizedJars(plugins) else emptyList()

            if (outdated && marketplaceUpdates.isEmpty() && externalPlugins.isEmpty() && failedExternalChecks.isEmpty() && failedMarketplaceChecks.isEmpty()) {
                return@async audience.sendSuccess(
                    if (externalOnly) "All external plugins are up to date." else "All plugins are up to date."
                )
            }
            if (!outdated && plugins.isEmpty() && externalPlugins.isEmpty() && unrecognizedJars.isEmpty() && removals.isEmpty()) {
                if (externalOnly) return@async audience.sendInfo("No external plugins are configured.")
                return@async audience.sendInfo("No tracked plugins yet.",
                    line(body("Find one with "), audience.action("/pp search <name>", "Search the marketplace.", "/pp search "), body(".")))
            }

            val console = audience.isConsole()
            val showDetails = detailed || console
            val rows = mutableListOf<Pair<String, () -> Component>>()
            if (outdated) marketplaceUpdates.forEach { update ->
                rows += "Updates available" to { line(getOutdatedMarketplaceLine(update, showDetails, console), restartTag(update.plugin)) }
            } else plugins.forEach { plugin ->
                rows += "Installed plugins" to {
                    line(if (showDetails) getDetailedPluginLine(plugin, console) else getCompactPluginLine(plugin), restartTag(plugin))
                }
            }
            removals.forEach { entry ->
                rows += "Removed" to { line(value(entry.name), body("  ${entry.runningVersion ?: entry.version}"), restartTag(entry)) }
            }
            externalPlugins.forEach { plugin ->
                rows += "External plugins" to {
                    if (outdated) getOutdatedExternalPluginLine(plugin, showDetails, console)
                    else if (showDetails) getDetailedExternalPluginLine(plugin, console)
                    else getCompactExternalPluginLine(plugin, console)
                }
            }
            failedMarketplaceChecks.forEach { (plugin, reason) ->
                rows += "Marketplace check failures" to {
                    line(value(plugin.name), body(": $reason"))
                }
            }
            failedExternalChecks.forEach { entry ->
                rows += "External check failures" to {
                    line(value(entry.config.id), body(": ${entry.check.message}"))
                }
            }
            unrecognizedJars.forEach { jar ->
                rows += "Unrecognized JARs" to {
                    if (showDetails) getDetailedUnrecognizedJarLine(jar, console) else getCompactUnrecognizedJarLine(jar, false)
                }
            }
            val filters = buildString {
                if (detailed) append(" --detailed")
                if (all) append(" --all")
                if (outdated) append(" --outdated")
                if (externalOnly) append(" --external")
            }
            sendPagedRows(audience, rows, page, full, "/pp list$filters")
        }
    }

    private fun restartTag(entry: PluginInventory.Entry?): Component = if (entry == null) Component.empty()
        else meta("  restart pending").hoverEvent(HoverEvent.showText(body(
            entry.stagedVersion?.let { "${entry.name} $it loads when the server restarts." } ?: "This change applies when the server restarts.")))

    /** The marketplace build a tracked plugin would update to, from the cached catalog only. */
    private fun updateTarget(plugin: LocalPlugin): Version? = if (plugin.isUpToDate) null
        else MarketplacePluginCache.getCachedPluginById(plugin.platform, plugin.platformId)?.let(plugin::targetUpdateVersion)

    private fun viewCommand(plugin: LocalPlugin) = "/pp view \"${plugin.platformId}\"${plugin.platform.fromArgument()} --byId"
    private fun updateCommand(plugin: LocalPlugin) = "/pp update \"${plugin.platformId}\" --byId"

    /** White name; click views it. The hover also names the uninstall command, which has no button. */
    private fun pluginName(plugin: LocalPlugin, shown: String = plugin.name): Component = value(shown)
        .clickEvent(ClickEvent.suggestCommand(viewCommand(plugin)))
        .hoverEvent(HoverEvent.showText(lines(
            value(plugin.name),
            body("${plugin.version} from ${plugin.platform.displayName}. Click to view it."),
            meta("Uninstall: /pp uninstall ${if (plugin.name.any(Char::isWhitespace)) plugin.name.quotedArgument() else plugin.name}"),
        )))

    /** The yellow "→ 5.2.1" that fills in the update command. */
    private fun updateArrow(plugin: LocalPlugin, version: String): Component = text("  → $version", YELLOW)
        .clickEvent(ClickEvent.suggestCommand(updateCommand(plugin)))
        .hoverEvent(HoverEvent.showText(lines(body("Update ${plugin.name} from ${plugin.version} to $version."), meta(updateCommand(plugin)))))

    private fun getOutdatedMarketplaceLine(update: MarketplaceUpdate, detailed: Boolean, console: Boolean): Component {
        val plugin = update.plugin
        val parts = mutableListOf<ComponentLike>(pluginName(plugin), body("  "), versionChange(plugin.version, update.version.versionNumber),
            meta("  ${plugin.platform.displayName}"))
        if (detailed) parts += meta(" ${plugin.platformId}")
        Config.updateAllExclusion(plugin)?.let { parts += meta("  skipped").hoverEvent(HoverEvent.showText(body("updateAll skips ${plugin.name}: $it."))) }
        parts += if (console) body("  ${updateCommand(plugin)}")
            else line(Component.text("  "), action("Update", "Update ${plugin.name} to ${update.version.versionNumber}.", updateCommand(plugin)))
        return line(*parts.toTypedArray())
    }

    private fun externalName(entry: ExternalListEntry): Component = value(entry.config.id)
        .clickEvent(ClickEvent.suggestCommand("/pp external check ${entry.config.id}"))
        .hoverEvent(HoverEvent.showText(lines(listOfNotNull(
            value(entry.config.id),
            body("External plugin from ${entry.config.sourceId}. Click to check it."),
            meta("/pp external check ${entry.config.id}"),
            entry.state?.installed?.let { meta("Uninstall: /pp external uninstall ${entry.config.id}") },
        ))))

    private fun getCompactExternalPluginLine(entry: ExternalListEntry, console: Boolean): Component {
        val parts = mutableListOf<ComponentLike>(externalName(entry))
        entry.state?.installed?.let { parts += body("  ${it.version}") }
        parts += meta("  ${entry.providerName()}")
        parts += externalStatus(entry, console)
        return line(*parts.toTypedArray())
    }

    private fun getOutdatedExternalPluginLine(entry: ExternalListEntry, detailed: Boolean, console: Boolean): Component {
        val installed = entry.state?.installed ?: return getCompactExternalPluginLine(entry, console)
        val available = entry.check.artifact ?: return getCompactExternalPluginLine(entry, console)
        val parts = mutableListOf<ComponentLike>(externalName(entry), body("  "), versionChange(installed.version, available.version),
            meta("  ${entry.providerName()}"))
        if (detailed) parts += meta(" ${entry.config.sourceId}")
        val command = "/pp external update ${entry.config.id}"
        parts += if (console) body("  $command") else line(Component.text("  "), action("Update", "Update ${entry.config.id} to ${available.version}.", command))
        return line(*parts.toTypedArray())
    }

    private fun getDetailedExternalPluginLine(entry: ExternalListEntry, console: Boolean): Component {
        val parts = mutableListOf<ComponentLike>(externalName(entry), body("  ${entry.state?.installed?.version ?: "not installed"}"),
            meta("  ${entry.providerName()} ${entry.config.sourceId}"))
        parts += externalStatus(entry, console)
        return line(*parts.toTypedArray())
    }

    private fun ExternalListEntry.providerName(): String = when (config.provider.lowercase()) {
        "github" -> "GitHub"
        "geysermc" -> "GeyserMC"
        else -> config.provider
    }

    /** What the external plugin needs next: a click for install or update, quiet words otherwise. */
    private fun externalStatus(entry: ExternalListEntry, console: Boolean): Component {
        val id = entry.config.id
        return when {
            !entry.check.success -> meta("  check failed").hoverEvent(HoverEvent.showText(hoverText(entry.check.message)))
            entry.state?.staged != null -> meta("  ${entry.state.staged.version} restart pending")
            entry.state?.installed == null -> line(Component.text("  "),
                if (console) body("/pp external install $id") else action("Install", "Install $id.", "/pp external install $id"))
            entry.check.updateAvailable -> if (console) body("  /pp external update $id")
                else text("  → ${entry.check.artifact?.version ?: "update"}", YELLOW)
                    .clickEvent(ClickEvent.suggestCommand("/pp external update $id"))
                    .hoverEvent(HoverEvent.showText(lines(body("Update $id."), meta("/pp external update $id"))))
            else -> Component.empty()
        }
    }

    private data class ExternalListEntry(
        val config: ExternalPluginConfig,
        val state: ExternalPluginState?,
        val check: ExternalPluginResult
    )

    private data class MarketplaceUpdate(
        val plugin: LocalPlugin,
        val version: Version,
    )

    /** One quiet row: name, version, marketplace, and a yellow arrow when an update exists. Fits the chat width. */
    private fun getCompactPluginLine(plugin: LocalPlugin): Component {
        val update = updateTarget(plugin)?.versionNumber
        val tail = "  ${plugin.version}  ${plugin.platform.displayName}" + (update?.let { "  → $it" } ?: "") + "  restart pending"
        val name = plugin.name.shortenToLine(tail.pixelLength())
        val parts = mutableListOf<ComponentLike>(pluginName(plugin, name), body("  ${plugin.version}"), meta("  ${plugin.platform.displayName}"))
        if (update != null) parts += updateArrow(plugin, update)
        return line(*parts.toTypedArray())
    }

    /** Adds the marketplace ID, and for the console the update command to copy. No arrow means up to date. */
    private fun getDetailedPluginLine(plugin: LocalPlugin, console: Boolean): Component {
        val update = updateTarget(plugin)?.versionNumber
        val parts = mutableListOf<ComponentLike>(pluginName(plugin), body("  "))
        parts += if (update != null) versionChange(plugin.version, update) else body(plugin.version)
        parts += meta("  ${plugin.platform.displayName} ${plugin.platformId}")
        if (update != null) parts += if (console) body("  ${updateCommand(plugin)}")
            else line(Component.text("  "), action("Update", "Update ${plugin.name} to $update.", updateCommand(plugin)))
        return line(*parts.toTypedArray())
    }

    private fun findUnrecognizedJars(
        plugins: List<LocalPlugin>
    ): List<UnrecognizedJar> {
        val managedHashes = buildSet {
            addAll(plugins.map { it.sha256.lowercase() })
            addAll(ExternalPluginManager.managedHashes())
            addAll(adapterManagedHashes())
            add(HashType.SHA256.hash(PluginPortalBase.info.pluginJarFile).lowercase())
        }
        val externalFileNames = ExternalPluginManager.managedFileNames()

        return Constants.INSTALL_DIRECTORY
            .listFiles()
            .orEmpty()
            .filter(File::isJarFile)
            .filterNot(LocalPluginCache::hasManagedDownloadedFile)
            .filterNot { it.name.lowercase() in externalFileNames }
            .mapNotNull { file ->
                val hash = runCatching { HashType.SHA256.hash(file) }.getOrNull() ?: return@mapNotNull null
                file.takeUnless { hash.lowercase() in managedHashes }?.let { UnrecognizedJar(it, hash) }
            }
            .sortedBy { it.file.name.lowercase() }
    }

    private fun adapterManagedHashes(): Set<String> {
        val file = File(PluginPortalBase.plugin.dataFolder, "adapter-plugins.json")
        if (!file.isFile) return emptySet()

        return runCatching {
            JsonParser.parseString(file.readText()).asJsonArray
                .mapNotNull { element ->
                    element.asJsonObject.get("sha256")?.takeUnless { it.isJsonNull }?.asString
                }
                .map(String::lowercase)
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun getCompactUnrecognizedJarLine(jar: UnrecognizedJar, console: Boolean): Component =
        line(value(jar.file.name), Component.text("  "), recognizeAction(jar.file, console))

    private fun getDetailedUnrecognizedJarLine(jar: UnrecognizedJar, console: Boolean): Component =
        line(value(jar.file.name), meta("  sha256 ${jar.sha256.take(12)}  "), recognizeAction(jar.file, console))

    private fun recognizeAction(file: File, console: Boolean): Component {
        val command = "/pp recognize \"${file.name}\""
        return if (console) body(command) else action("Recognize", "Match ${file.name} to a marketplace plugin.", command, run = true)
    }

    private data class UnrecognizedJar(
        val file: File,
        val sha256: String
    )

}
