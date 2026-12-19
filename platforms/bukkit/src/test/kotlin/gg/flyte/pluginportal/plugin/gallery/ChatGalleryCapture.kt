package gg.flyte.pluginportal.plugin.gallery

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gg.flyte.pluginportal.common.commands.helpPages
import gg.flyte.pluginportal.common.commands.helpTopics
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.VersionDependency
import gg.flyte.pluginportal.common.types.InstallChoice
import gg.flyte.pluginportal.common.v4.V4ProjectRef
import gg.flyte.pluginportal.common.v4.V4Resolve
import gg.flyte.pluginportal.common.v4.V4Skip
import gg.flyte.pluginportal.common.v4.refusal
import gg.flyte.pluginportal.common.util.networkDependencyHint
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.util.currentMinecraftVersion
import gg.flyte.pluginportal.common.util.currentServerTypePreference
import gg.flyte.pluginportal.plugin.PluginPortal
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.network.LiveTargetSource
import gg.flyte.pluginportal.plugin.network.NetworkClient
import gg.flyte.pluginportal.plugin.network.NetworkOverview
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.common.chat.boxed
import gg.flyte.pluginportal.common.chat.textDark
import gg.flyte.pluginportal.common.chat.textPrimary
import gg.flyte.pluginportal.common.chat.textSecondary
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.io.File
import java.util.Date

/**
 * Runs real commands as an op player and as the console, and writes every chat component the plugin
 * sends to build/chat-gallery/<scenario>.json for scripts/render-chat.py. Run with
 * `./gradlew :platforms:bukkit:chatGallery`; the normal test task skips this tag.
 */
private const val REMOTE_RESULTS = "8c2d4e6f-1a3b-4c5d-9e7f-0a1b2c3d4e5f"

@Tag("chat-gallery")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatGalleryCapture {
    private lateinit var server: ServerMock
    private lateinit var player: PlayerMock
    private lateinit var api: FakePortalApi
    private val out = File(System.getProperty("chatGallery.out") ?: "build/chat-gallery")
    private val index = JsonArray()
    private val gson = GsonComponentSerializer.gson()

    @BeforeAll
    fun setUp() {
        out.mkdirs()
        out.listFiles { file -> file.extension == "json" }?.forEach(File::delete)
        api = FakePortalApi(::fixtures)
        System.setProperty("bstats.relocatecheck", "false")
        System.setProperty("pluginportal.dev", "true")
        System.setProperty("pluginportal.apiUrl", api.url)
        server = MockBukkit.mock()
        MockBukkit.load(PluginPortal::class.java)
        Thread.sleep(1500) // startup checks (self-update, entitlement) answer from the fake API
        player = server.addPlayer("Steve").apply { isOp = true }
        drain(player)
        drain(server.consoleSender)
    }

    @AfterAll
    fun tearDown() {
        MockBukkit.unmock()
        api.close()
        listOf("bstats.relocatecheck", "pluginportal.dev", "pluginportal.apiUrl").forEach(System::clearProperty)
    }

    // ---- fixtures ----

    private val released = Date(1_760_000_000_000)

    private fun version(number: String, plugin: String, types: List<ServerType>? = null, minecraft: List<String>? = null, channel: String = "release") =
        Version(number, released, channel, "${api.url}/files/$plugin/$number.jar", null,
            minecraft ?: listOfNotNull(currentMinecraftVersion()), (types ?: currentServerTypePreference()).toTypedArray(), null)

    private fun modrinth(id: String, name: String, author: String, description: String, downloads: Int, versions: List<Version>) =
        ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, author, description, "${api.url}/icons/$id.png",
            downloads, released, versions, downloads / 200, released)

    private fun hangar(id: String, author: String, description: String, downloads: Int, versions: List<Version>) =
        HangarPlatformEntry("h-$id", MarketplacePlatform.HANGAR, id, author, description, "${api.url}/icons/$id.png",
            downloads, released, versions, downloads / 500)

    private fun plugin(id: String, name: String, modrinth: ModrinthPlatformEntry?, hangar: HangarPlatformEntry? = null) =
        Plugin(id, name, (modrinth?.downloads ?: 0) + (hangar?.downloads ?: 0), Platforms(modrinth, null, hangar, null), released, released)

    private fun simple(id: String, name: String, author: String, description: String, downloads: Int, vararg numbers: String,
                       types: List<ServerType>? = null, minecraft: List<String>? = null) =
        plugin(id, name, modrinth(id, name, author, description, downloads, numbers.map { version(it, name, types, minecraft) }))

    private fun fixtures(): List<Plugin> = listOf(
        plugin("luckperms", "LuckPerms",
            modrinth("Vebnzrzj", "LuckPerms", "Luck", "A permissions plugin for Minecraft servers.", 3_412_908,
                listOf(version("5.4.150", "LuckPerms", types = currentServerTypePreference() + ServerType.FOLIA,
                    minecraft = listOfNotNull("26.3", currentMinecraftVersion(), "1.18.2")))),
            hangar("LuckPerms", "Luck", "A permissions plugin for Minecraft servers.", 912_441, listOf(version("5.4.150", "LuckPerms")))),
        simple("luckycrates", "LuckyCrates", "Rekt", "Crates with animated openings and key rewards.", 81_220, "2.3.1"),
        simple("luckyblock", "LuckyBlock Revamped", "Slayer", "Lucky blocks with configurable drops.", 41_904, "1.9.0"),
        simple("viaversion", "ViaVersion", "ViaVersion", "Allow newer clients to join older servers.", 2_901_337, "5.2.1", "5.0.0"),
        simple("papi", "PlaceholderAPI", "HelpChat", "Placeholders for every plugin.", 1_870_004, "2.11.6", "2.11.5"),
        simple("worldedit", "WorldEdit", "EngineHub", "In-game map editor.", 4_120_998, "7.3.9", "7.3.0"),
        simple("essentialsx", "EssentialsX", "EssentialsX", "Essential commands for every server.", 2_330_120, "2.21.0", "2.20.1"),
        simple("chunky-pop", "Chunky", "pop4959", "Pre-generates chunks quickly and safely.", 812_004, "1.4.28"),
        simple("chunky-fork", "Chunky", "ForkLabs", "A fork of Chunky with border presets.", 3_120, "1.4.10"),
        simple("velocitab", "Velocitab", "William278", "A tab list plugin for Velocity proxies.", 95_310, "1.7.3", types = listOf(ServerType.VELOCITY)),
        // Plugin Portal tracks itself; list it at the running version so updateAll treats it as current.
        plugin("pluginportal", "PluginPortal", ModrinthPlatformEntry("68813756d1528bfc8a6782f6", MarketplacePlatform.MODRINTH,
            "5qkQnnWO", "Flyte", "Manage plugins from in game.", "${api.url}/icons/pluginportal.png", 250_000, released,
            listOf(version(PortalApplication.runtime.description.version, "PluginPortal")), 1_250, released)),
        // Lists 1.8.8 and 26.9, so this server's line falls between them and the build is refused, as the API does.
        simple("legacykits", "LegacyKits", "OldSchool", "Kits for 1.8 PvP servers.", 12_040, "3.2.0", minecraft = listOf("26.9", "1.8.8")),
        simple("simplehomes", "SimpleHomes", "Homely", "Set and teleport to homes.", 64_300, "1.6.0", minecraft = listOf("1.20.6", "1.20.4")),
        // Its stable Modrinth builds are Folia-only and its newer one a beta; Hangar has a stable build for this server.
        plugin("portalgate", "PortalGate",
            modrinth("pgate", "PortalGate", "Gatekeeper", "Linked portals between worlds.", 54_200,
                listOf(version("2.1-beta", "PortalGate", channel = "beta"), version("2.0", "PortalGate", types = listOf(ServerType.FOLIA)),
                    version("1.9.1", "PortalGate", types = listOf(ServerType.FOLIA)))),
            hangar("PortalGate", "Gatekeeper", "Linked portals between worlds.", 21_300, listOf(version("1.9", "PortalGate")))),
        // Only a Folia build: another server type of the same family, which update offers with --ignoreServerType.
        simple("regionsync", "RegionSync", "Threaded", "Region-aware world sync.", 8_410, "1.1.0", types = listOf(ServerType.FOLIA)),
        // Modrinth lists Multiverse-Core for the Multiverse addons and nothing for WorldGuard (as of Nov 2026).
        multiverseAddon("8VMk6P0I", "Multiverse-Portals", "Portals between worlds."),
        multiverseAddon("ZvZ8Rd8H", "Multiverse-Inventories", "Separate inventories per world group."),
        simple("multiverse-core", "Multiverse-Core", "Multiverse", "World management.", 3_904_120, "5.3.0"),
        simple("worldguard", "WorldGuard", "EngineHub", "Protect regions of your world.", 3_620_550, "7.0.14"),
        plugin("coreprotect", "CoreProtect", modrinth("coreprotect", "CoreProtect", "Intelli", "Block logging and rollbacks.", 1_904_220,
            listOfNotNull(version("23.1", "CoreProtect").copy(releasedAt = Date(released.time + 1)).takeIf { coreProtectUpdate },
                version("23.0", "CoreProtect")))),
        // Three newer builds under one version number, none for this Minecraft version.
        plugin("bordergen", "BorderGen", modrinth("bordergen", "BorderGen", "Mapmakers", "Pre-generates the world inside a border.", 64_310,
            (1..3).map { version("1.5.120", "BorderGen", minecraft = listOf("1.8.8")).copy(releasedAt = Date(released.time + it)) } +
                version("1.4.40", "BorderGen"))),
    )

    /** Whether the marketplace has published CoreProtect 23.1 yet. */
    @Volatile private var coreProtectUpdate = false

    /** CoreProtect 23.0 is the only plugin installed, the update check offered 23.1, and `/pp update` staged it. */
    private fun stageUpdate() {
        api.searchDown = false
        File(PortalApplication.runtime.dataFolder, "external-plugins.yml").writeText("plugins: {}\n")
        gg.flyte.pluginportal.common.managers.ExternalPluginManager.reload()
        LocalPluginCache.clear()
        LocalPluginCache.save()
        listOf(PortalApplication.runtime.installDirectory, PortalApplication.runtime.updateDirectory)
            .forEach { directory -> directory.listFiles { file -> file.extension == "jar" }.orEmpty().forEach(File::delete) }
        server.dispatchCommand(server.consoleSender, "pp install CoreProtect")
        collect(server.consoleSender)
        coreProtectUpdate = true
        refreshUpdateCheck()
        server.dispatchCommand(server.consoleSender, "pp update CoreProtect")
        collect(server.consoleSender)
    }

    private fun multiverseAddon(id: String, name: String, description: String) = plugin(name.lowercase(), name,
        modrinth(id, name, "Multiverse", description, 1_204_311, listOf(version("5.3.0", name)
            .copy(dependencies = listOf(VersionDependency("3wmN97b8", "Multiverse-Core", "multiverse-core"))))))

    private fun local(id: String, name: String, version: String, excluded: Boolean = false) =
        LocalPlugin("m-$id", id, name, version, MarketplacePlatform.MODRINTH, "0".repeat(64), "0".repeat(128), released.time, "release", excluded)

    // ---- capture ----

    private class Scenario(val id: String, val title: String, val command: String, val console: Boolean = false, val before: () -> Unit = {})

    private fun drain(sender: org.bukkit.command.CommandSender): List<Component> {
        val messages = mutableListOf<Component>()
        while (true) messages += next(sender) ?: break
        return messages
    }

    private fun next(sender: org.bukkit.command.CommandSender): Component? = when (sender) {
        is PlayerMock -> sender.nextComponentMessage()
        else -> server.consoleSender.nextComponentMessage()
    }

    /** Collects until the sender has been quiet for [idleMillis]; async commands answer from worker threads. */
    private val FIRST_MESSAGE_MILLIS = 8_000L

    private fun collect(sender: org.bukkit.command.CommandSender, idleMillis: Long = 900, maxMillis: Long = 20_000): List<Component> {
        val messages = mutableListOf<Component>()
        val started = System.currentTimeMillis()
        var last = started
        while (System.currentTimeMillis() - started < maxMillis) {
            val message = next(sender)
            if (message != null) { messages += message; last = System.currentTimeMillis(); continue }
            // Slow commands say nothing until they finish, so wait longer for the first message.
            if (System.currentTimeMillis() - last >= if (messages.isEmpty()) FIRST_MESSAGE_MILLIS else idleMillis) break
            Thread.sleep(25)
        }
        return messages
    }

    private fun record(id: String, title: String, command: String, console: Boolean, messages: List<Component>, note: String? = null) {
        val entry = JsonObject().apply {
            addProperty("id", id)
            addProperty("title", title)
            addProperty("command", command)
            addProperty("sender", if (console) "console" else "player")
            note?.let { addProperty("note", it) }
            add("messages", JsonArray().also { array -> messages.forEach { array.add(JsonParser.parseString(gson.serialize(it))) } })
        }
        File(out, "$id.json").writeText(entry.toString())
        index.add(JsonObject().apply {
            addProperty("id", id); addProperty("title", title); addProperty("command", command)
            addProperty("sender", if (console) "console" else "player"); addProperty("messages", messages.size)
        })
    }

    private fun run(scenario: Scenario) {
        val sender = if (scenario.console) server.consoleSender else player
        drain(sender)
        scenario.before()
        server.dispatchCommand(sender, scenario.command.removePrefix("/"))
        val messages = collect(sender)
        record(scenario.id, scenario.title, scenario.command, scenario.console, messages,
            if (messages.isEmpty()) "The command sent no chat message." else null)
        println("CHAT-GALLERY ${scenario.id}: ${messages.size} message(s)")
    }

    private fun seedInstalledPlugins() {
        LocalPluginCache.addAll(listOf(
            local("viaversion", "ViaVersion", "5.0.0"),
            local("papi", "PlaceholderAPI", "2.11.5"),
            local("worldedit", "WorldEdit", "7.3.0"),
            local("essentialsx", "EssentialsX", "2.20.1", excluded = true),
        ))
        LocalPluginCache.save()
        PortalApplication.runtime.config.set("UpdateAll.Exclude", listOf("WorldEdit"))
        PortalApplication.runtime.saveConfig()
        refreshUpdateCheck()
    }

    /** LuckyCrates' JAR was in the plugins folder before this start, yet the server did not load it. */
    private fun seedUnloadedJar() {
        val file = File(PortalApplication.runtime.installDirectory, "LuckyCrates.jar")
        java.util.jar.JarOutputStream(file.outputStream()).use { jar ->
            jar.putNextEntry(java.util.jar.JarEntry("plugin.yml"))
            jar.write("name: LuckyCrates\nversion: 2.3.1\nmain: gallery.LuckyCrates\n".toByteArray())
            jar.closeEntry()
        }
        file.setLastModified(System.currentTimeMillis() - 86_400_000)
        LocalPluginCache.add(local("luckycrates", "LuckyCrates", "2.3.1"))
        LocalPluginCache.save()
    }

    /** Reruns the background update check that sets the join notice and the list's update buttons. */
    private fun refreshUpdateCheck() {
        MarketplacePluginCache.stopCacheLoader()
        MarketplacePluginCache.startCacheLoader()
        Thread.sleep(1500)
    }

    private fun link() {
        val identity = JsonObject().apply {
            addProperty("credential", "ppn_" + "g".repeat(43))
            addProperty("nodeId", "6f1c2a9e-4b7d-4c1e-9a3f-2d8e5b7c1a04")
            addProperty("networkId", "0b9e7d52-3c1a-4f6e-8d2b-7a5c9e1f3b68")
            addProperty("role", "node")
            addProperty("networkName", "Skyline Network")
            addProperty("ownerName", "Steve")
        }
        api.identity = identity
        api.networkState = JsonParser.parseString("""{"nodes":[
            {"id":"9a3f2d8e-5b7c-4c1e-8a04-6f1c2a9e4b7d","name":"proxy","platform":"velocity","role":"controller","online":true,"revoked":false},
            {"id":"6f1c2a9e-4b7d-4c1e-9a3f-2d8e5b7c1a04","name":"lobby","platform":"bukkit","role":"node","online":true,"revoked":false},
            {"id":"2d8e5b7c-1a04-4f1c-8a9e-4b7d9a3f6c1e","name":"survival","platform":"bukkit","role":"node","online":false,"revoked":false},
            {"id":"7c1a046f-1c2a-4e4b-9d9a-3f2d8e5b0b9e","name":"old-minigames","platform":"bukkit","role":"node","online":false,"revoked":true}],
            "operations":[{"id":"5e1f3b68-0b9e-4d52-8c1a-4f6e8d2b7a5c","action":{"kind":"install","id":"LuckPerms"},
              "results":{"6f1c2a9e-4b7d-4c1e-9a3f-2d8e5b7c1a04":{"status":"succeeded"},"2d8e5b7c-1a04-4f1c-8a9e-4b7d9a3f6c1e":{"status":"staged","message":"Restart to apply"}}}],
            "enrollments":[]}""").asJsonObject.also { state -> state.getAsJsonArray("operations").add(remoteResults()) }
        File(PortalApplication.runtime.dataFolder, "network-node.json").writeText(identity.toString())
        PortalApplication.network.close()
        val client = NetworkClient(PortalApplication.runtime).also { it.start() }
        PortalApplication::class.java.getDeclaredField("network").apply { isAccessible = true }.set(null, client)
        val deadline = System.currentTimeMillis() + 10_000
        while (client.status != "Connected" && System.currentTimeMillis() < deadline) Thread.sleep(100)
    }

    /** An operation whose result messages are the real remote texts: a Minecraft refusal and a dependency note. */
    private fun remoteResults() = JsonObject().apply {
        addProperty("id", REMOTE_RESULTS)
        add("action", JsonObject().apply { addProperty("kind", "install"); addProperty("id", "legacykits") })
        val refused = V4Resolve(V4ProjectRef("prj_legacykits", "LegacyKits"), null, "no version fits this server",
            listOf(V4Skip("ver_320", "3.2.0", "not listed for Minecraft ${currentMinecraftVersion()}", "--force")), null)
        val refusal = refused.refusal() + " " + InstallChoice(ignoreMinecraftVersion = true).networkHint("legacykits", MarketplacePlatform.MODRINTH)
        val staged = "Files changed; restart this node to apply the change. " + networkDependencyHint("Multiverse-Portals", "Multiverse-Core",
            listOf(VersionDependency("3wmN97b8", "Multiverse-Core", "multiverse-core")), MarketplacePlatform.MODRINTH)
        add("results", JsonObject().apply {
            add("6f1c2a9e-4b7d-4c1e-9a3f-2d8e5b7c1a04", JsonObject().apply { addProperty("status", "failed"); addProperty("message", refusal) })
            add("2d8e5b7c-1a04-4f1c-8a9e-4b7d9a3f6c1e", JsonObject().apply { addProperty("status", "staged"); addProperty("message", staged) })
        })
    }

    @Test
    fun `capture chat gallery`() {
        val scenarios = mutableListOf<Scenario>()
        fun add(id: String, title: String, command: String, console: Boolean = false, before: () -> Unit = {}) {
            scenarios += Scenario(id, title, command, console, before)
        }

        add("help", "Help overview", "/pp help")
        for (page in 2..helpPages.size) add("help-page-$page", "Help page $page", "/pp help $page")
        for (topic in helpTopics) add("help-${topic.name.lowercase()}", "Help for ${topic.name}", "/pp help ${topic.name}")
        add("help-unknown-topic", "Help for an unknown topic", "/pp help frobnicate")
        add("unknown-subcommand", "Unknown subcommand", "/pp frobnicate")
        add("usage-install", "Install without a plugin name", "/pp install")
        add("usage-search-page", "Search with a bad page number", "/pp search Luck --page two")

        add("list-empty", "List with nothing installed", "/pp list")
        add("search-results", "Search with results", "/pp search Luck")
        add("search-none", "Search with no results", "/pp search Zyxwvut")
        add("search-exact", "Search for the full name only", "/pp search LuckPerms --exact")
        add("view", "View a plugin", "/pp view LuckPerms")
        add("view-choices", "View with several matches", "/pp view Lucky")

        add("install-success", "Install a plugin", "/pp install LuckPerms")
        add("install-already", "Install a plugin that is already installed", "/pp install LuckPerms")
        add("install-wrong-platform", "Install refused: no build for this server type", "/pp install Velocitab")
        add("install-wrong-version", "Install refused: no build for this Minecraft version", "/pp install LegacyKits")
        add("install-unlisted-line", "Install a build that never lists this Minecraft version", "/pp install SimpleHomes")
        add("install-anyway", "Install anyway: skip the Minecraft check", "/pp install legacykits --from modrinth --byId --ignoreMinecraftVersion")
        add("install-other-marketplace", "Install refused on Modrinth; Hangar has a build", "/pp install PortalGate --from modrinth")
        add("console-install-other-marketplace", "Console: install refused on Modrinth; Hangar has a build", "/pp install PortalGate --from modrinth", console = true)
        add("install-not-found", "Install a plugin that does not exist", "/pp install Zyxwvut")
        add("install-ambiguous", "Install an ambiguous name", "/pp install Chunky")

        add("install-dependency-known", "Install with a missing dependency the marketplace names", "/pp install Multiverse-Portals")
        add("install-dependency-search", "Install with a missing dependency the marketplace does not list", "/pp install WorldGuard")
        add("console-install-dependency", "Console: install with a missing dependency", "/pp install Multiverse-Inventories", console = true)

        add("list-plugins", "List installed plugins with updates", "/pp list", before = ::seedInstalledPlugins)
        add("list-outdated", "List outdated plugins", "/pp list --outdated")
        add("list-detailed", "List installed plugins in detail", "/pp list --detailed")
        add("list-not-loaded", "List: a JAR that was there at the last start but did not load", "/pp list", before = ::seedUnloadedJar)
        add("join-notice", "Join notice for an op", "(join)")
        add("update", "Update one plugin", "/pp update PlaceholderAPI")
        add("update-other-type", "Update refused: only a build for another server type", "/pp update RegionSync", before = {
            LocalPluginCache.add(local("regionsync", "RegionSync", "1.0.0")); LocalPluginCache.save()
        })
        add("console-update-other-type", "Console: update refused for another server type", "/pp update RegionSync", console = true)
        add("updateall-locked", "updateAll without a premium key", "/pp updateAll")
        add("console-updateall-locked", "Console: updateAll without a premium key", "/pp updateAll", console = true)

        add("key-menu", "Key menu", "/pp key")
        add("key-get-none", "Key status with no key", "/pp key get")
        add("info-key-rejected", "Info with a key the API rejects", "/pp info", before = {
            api.validKey = "pp_gallery_premium_key_7f3a"
            gg.flyte.pluginportal.common.Config.setApiKey("pp_revoked_key_000")
            PortalApplication.refreshEntitlement()
        })
        add("updateall-key-rejected", "updateAll with a key the API rejects", "/pp updateAll")
        add("key-set-invalid", "Set an invalid key", "/pp key set pp_not_a_real_key_000", before = { api.validKey = "pp_gallery_premium_key_7f3a" })
        add("key-set-valid", "Set a valid key", "/pp key set pp_gallery_premium_key_7f3a")
        add("key-get", "Key status with a key", "/pp key get")
        add("updateall", "updateAll with exclusions", "/pp updateAll")

        add("uninstall", "Uninstall a plugin", "/pp uninstall LuckPerms")
        add("uninstall-missing", "Uninstall a plugin that is not installed", "/pp uninstall Zyxwvut")
        add("version", "Version and self-update notice", "/pp version")
        add("support", "Upload a support bundle", "/pp support 48213907")
        add("support-bad-code", "Support with a malformed code", "/pp support 12ab")

        add("link-not-linked", "Link status when not linked", "/pp link")
        add("servers-not-linked", "Servers when not linked", "/pp servers")
        add("link-status", "Link status when linked", "/pp link", before = ::link)
        add("servers", "Linked servers", "/pp servers")
        add("history", "Recent network operations", "/pp history")
        add("history-results", "Remote results with notes", "/pp history $REMOTE_RESULTS")
        add("console-history-results", "Console: remote results with notes", "/pp history $REMOTE_RESULTS", console = true)

        // A proxy's view of a network: a controller and three linked servers (see Proxy below).
        add("network-list", "Network overview: only the plugins that need attention", "/pp list --servers all", before = { proxy.use() })
        add("network-list-full", "Network overview: every plugin, from [Show all]", "/pp list --servers all --page 1")
        add("network-list-one", "One server's plugins", "/pp list --servers survival")
        add("console-network-list", "Console: network overview table", "/pp list --servers all", console = true)
        add("network-servers", "Servers with a restart pending", "/pp servers")
        add("console-network-servers", "Console: servers with a restart pending", "/pp servers", console = true)
        add("network-update-all", "Update on every server: submitted, then the results arrive", "/pp update LuckPerms --servers all")
        add("network-update-server-type", "Remote update with --ignoreServerType, and the result", "/pp update RegionSync --ignoreServerType --servers lobby")
        add("network-results-waiting", "Results still waiting after the last check", "/pp refresh --servers lobby", before = { proxy.answer = false })

        add("console-help", "Console: help overview", "/pp help", console = true)
        add("console-list", "Console: installed plugins", "/pp list", console = true)
        add("console-view", "Console: view a plugin", "/pp view ViaVersion", console = true)
        add("console-search", "Console: search", "/pp search Luck", console = true)
        add("console-link-status", "Console: link status", "/pp link", console = true)

        fun duplicateJars() {
            LocalPluginCache.clear()
            LocalPluginCache.add(local("maptools", "MapTools", "1.0"))
            LocalPluginCache.save()
            File(PortalApplication.runtime.installDirectory, "MapTools-2.0.jar").writeBytes(api.pluginJar("MapTools", "2.0"))
            File(PortalApplication.runtime.installDirectory, "MapTools-2.1.jar").writeBytes(api.pluginJar("MapTools", "2.1"))
            LocalPluginCache.load()
        }
        add("duplicate-list", "A plugin with two JARs", "/pp list", before = ::duplicateJars)
        add("console-duplicate-list", "Console: a plugin with two JARs", "/pp list", console = true)
        add("duplicate-update-blocked", "Update a plugin with two JARs", "/pp update MapTools")
        add("duplicate-recognize-blocked", "Recognize one of two JARs", "/pp recognize MapTools-2.1.jar")
        add("duplicate-uninstall-blocked", "Uninstall a plugin with two JARs", "/pp uninstall MapTools")
        add("install-external-name", "Install refused: an external plugin uses the file name", "/pp install LuckPerms", before = {
            LocalPluginCache.removeIf { it.name == "LuckPerms" }
            LocalPluginCache.save()
            PortalApplication.runtime.installDirectory.listFiles().orEmpty().filter { "LuckPerms" in it.name }.forEach(File::delete)
            PortalApplication.runtime.config.set("JarNames.Format", "{plugin-name}.jar")
            PortalApplication.runtime.saveConfig()
            gg.flyte.pluginportal.common.Config.reload()
            File(PortalApplication.runtime.dataFolder, "external-plugins.yml").writeText(
                "plugins:\n  luckperms:\n    source: github:LuckPerms/LuckPerms\n    asset: LuckPerms-Bukkit\n    file: LuckPerms.jar\n")
            gg.flyte.pluginportal.common.managers.ExternalPluginManager.reload()
        })

        add("update-same-number", "Update: three newer builds share one version number", "/pp update BorderGen", before = {
            LocalPluginCache.add(local("bordergen", "BorderGen", "1.4.40")); LocalPluginCache.save()
        })
        add("search-unreachable", "Search while the catalog gives no answer", "/pp search LuckPerms", before = { api.searchDown = true })
        add("install-unreachable", "Install while the catalog gives no answer", "/pp install ViaVersion")
        add("console-install-unreachable", "Console: install while the catalog gives no answer", "/pp install ViaVersion", console = true)

        add("list-staged-update", "List right after an update was staged", "/pp list", before = ::stageUpdate)
        add("console-list-staged-update", "Console: list right after an update was staged", "/pp list", console = true)

        for (scenario in scenarios) {
            try {
                when (scenario.id) {
                    "join-notice" -> captureJoin(scenario)
                    else -> run(scenario)
                }
            } catch (failure: Throwable) {
                record(scenario.id, scenario.title, scenario.command, scenario.console, emptyList(), "Capture failed: $failure")
                println("CHAT-GALLERY ${scenario.id}: FAILED $failure")
            }
        }
        File(out, "index.json").writeText(JsonObject().apply { add("scenarios", index) }.toString())
        ServerTargets.targets = LiveTargetSource
    }

    private val proxy by lazy { GalleryNetwork() }

    private fun captureJoin(scenario: Scenario) {
        // MockBukkit cannot op a player before it joins, so op first and then send the join event again.
        val joining = server.addPlayer("Alex").apply { isOp = true }
        drain(joining)
        server.pluginManager.callEvent(org.bukkit.event.player.PlayerJoinEvent(joining, Component.empty()))
        record(scenario.id, scenario.title, "Alex joins (op)", false, collect(joining))
    }
}
