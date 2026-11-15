package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.chat.sendPagedRows
import gg.flyte.pluginportal.common.chat.sendPluginListMessage
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PlatformVersions
import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.SpigotMCPlatformEntry
import gg.flyte.pluginportal.common.types.SpigotMCRating
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import java.util.Date
import gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience
import net.kyori.adventure.text.Component
import gg.flyte.pluginportal.common.Config
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PluginPortalTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: PluginPortal

    @Test
    fun `existing on-disk key remains compatible across reloads`() {
        val licenseFile = plugin.dataFolder.resolve("mclicense.txt")
        val legacyFile = plugin.dataFolder.resolve("pluginportal.txt")
        Config.clearAuthenticationKey()
        licenseFile.delete()
        legacyFile.delete()
        licenseFile.writeText("existing-fixture-license")
        try {
            val manager = EntitlementManager(PortalApplication.runtime)
            assertEquals("existing-fixture-license", manager.loadConfiguredKey())
            assertEquals("existing-fixture-license", Config.getApiKey())
            assertFalse(manager.hasPremiumAccess())
            Config.clearAuthenticationKey()
            assertEquals("existing-fixture-license", EntitlementManager(PortalApplication.runtime).loadConfiguredKey())
        } finally {
            Config.clearAuthenticationKey()
            licenseFile.delete()
        }
    }

    @Test
    fun `configured key takes precedence over legacy disk key`() {
        val licenseFile = plugin.dataFolder.resolve("mclicense.txt")
        licenseFile.writeText("legacy-fixture")
        Config.setApiKey("existing-fixture")
        try {
            assertEquals("existing-fixture", EntitlementManager(PortalApplication.runtime).loadConfiguredKey())
        } finally {
            Config.clearAuthenticationKey()
            licenseFile.delete()
        }
    }

    @BeforeAll
    fun setUp() {
        System.setProperty("bstats.relocatecheck", "false")
        System.setProperty("pluginportal.dev", "true")
        server = MockBukkit.mock()
        plugin = MockBukkit.load(PluginPortal::class.java)
    }

    @AfterAll
    fun tearDown() {
        MockBukkit.unmock()
        System.clearProperty("bstats.relocatecheck")
        System.clearProperty("pluginportal.dev")
    }

    @Test
    fun `plugin enables`() {
        assertTrue(plugin.isEnabled)
    }

    @Test
    fun `help command runs from console`() {
        assertTrue(server.dispatchCommand(server.consoleSender, "pp"))
        val message = PlainTextComponentSerializer.plainText().serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(message.contains("Plugin Portal"), message)
        assertTrue(message.contains("/pp install"), message)
    }

    @Test
    fun `command aliases are registered`() {
        assertTrue(server.dispatchCommand(server.consoleSender, "pluginportal"))
        val longAliasMessage = PlainTextComponentSerializer.plainText()
            .serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(longAliasMessage.contains("/pluginportal install"), longAliasMessage)

        assertTrue(server.dispatchCommand(server.consoleSender, "ppm"))
        val shortAliasMessage = PlainTextComponentSerializer.plainText()
            .serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(shortAliasMessage.contains("/ppm install"), shortAliasMessage)
    }

    @Test
    fun `command help works through every alias without intercepting commands`() {
        for (alias in listOf("pp", "pluginportal", "ppm")) {
            assertTrue(server.dispatchCommand(server.consoleSender, "$alias help update"))
            val message = PlainTextComponentSerializer.plainText()
                .serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
            assertTrue(message.contains("--refresh"), message)
            assertTrue(message.contains("--ignoreOutdated"), message)
        }
    }

    @Test
    fun `short server commands provide status and require explicit refresh targets`() {
        val plain = PlainTextComponentSerializer.plainText()
        for (alias in listOf("pp", "pluginportal", "ppm")) {
            assertTrue(server.dispatchCommand(server.consoleSender, "$alias link cancel"))
            val cancel = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
            assertTrue(cancel.contains("No link request is waiting."), cancel)
            assertTrue(server.dispatchCommand(server.consoleSender, "$alias link confirm"))
            val usage = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
            assertTrue(usage.contains("/$alias link --name <name>"), usage)
            assertTrue(server.dispatchCommand(server.consoleSender, "$alias refresh"))
            val refresh = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
            assertTrue(refresh.contains("/$alias refresh --servers"), refresh)
            assertTrue(server.dispatchCommand(server.consoleSender, "$alias refresh --server a --servers b"))
            val conflict = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
            assertTrue(conflict.contains("Use --server or --servers, not both"), conflict)
        }
    }

    @Test
    fun `legacy network commands disappear from registration completion and help`() {
        assertNull(server.getPluginCommand("ppnetwork"))
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        val completions = PluginPortalBase.lamp.autoCompleter().complete(actor, "pp ")
        assertFalse(completions.contains("network"), completions.toString())
        assertTrue(completions.containsAll(listOf("link", "refresh", "servers", "history")), completions.toString())
        assertTrue(server.dispatchCommand(server.consoleSender, "pp network status"))
        val message = PlainTextComponentSerializer.plainText().serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(message.contains("Unknown command"), message)
    }

    @Test
    fun `server help preserves command aliases in text clicks and hover hints`() {
        for (alias in listOf("pp", "ppm", "pluginportal", "ppv", "pluginportalvelocity")) {
            val messages = mutableListOf<Component>()
            val audience = object : net.kyori.adventure.audience.Audience {
                override fun sendMessage(message: Component) { messages += message }
            }
            val actor = PortalCommandActor(CommandAliasAudience(audience, alias), "Steve", java.util.UUID(0, 1), false) { true }
            PluginPortalBase.lamp.dispatch(actor, "pp help 3")
            val message = messages.single()
            val plain = PlainTextComponentSerializer.plainText()
            assertTrue(plain.serialize(message).contains("\n/$alias link  Link this server"), plain.serialize(message))
            fun inspect(component: Component) {
                component.clickEvent()?.let {
                    if (it.action() == net.kyori.adventure.text.event.ClickEvent.Action.RUN_COMMAND ||
                        it.action() == net.kyori.adventure.text.event.ClickEvent.Action.SUGGEST_COMMAND) {
                        assertTrue(it.value().startsWith("/$alias "), it.value())
                    }
                }
                (component.hoverEvent()?.value() as? Component)?.let { hover ->
                    val text = plain.serialize(hover)
                    assertFalse(Regex("/pp(?: |$)").containsMatchIn(text) && alias != "pp", text)
                }
                component.children().forEach(::inspect)
            }
            inspect(message)
        }
    }

    @Test
    fun `every registered command has help and every help topic is registered`() {
        val registered = PluginPortalBase.lamp.registry().commands()
            .mapNotNull { it.path().split(' ').getOrNull(1)?.lowercase() }.toSet()
        registered.forEach { assertNotNull(gg.flyte.pluginportal.common.commands.helpTopic(it), "no help for $it") }
        gg.flyte.pluginportal.common.commands.helpTopics.forEach { help ->
            assertTrue(help.name.lowercase() in registered, "help for unregistered ${help.name}")
        }
    }

    @Test
    fun `usage errors show the reason and the required form in one message`() {
        val messages = mutableListOf<Component>()
        val audience = object : net.kyori.adventure.audience.Audience {
            override fun sendMessage(message: Component) { messages += message }
        }
        val actor = PortalCommandActor(CommandAliasAudience(audience, "ppv"), "Steve", java.util.UUID(0, 1), false) { true }
        for (input in listOf("pp search", "pp search ViaVersion --page two", "pp delete")) {
            messages.clear()
            PluginPortalBase.lamp.dispatch(actor, input)
            val text = PlainTextComponentSerializer.plainText().serialize(messages.single()).trim()
            val command = if (input == "pp delete") "uninstall <plugin>" else "search <query>"
            assertTrue(text.startsWith("[FAILURE]: Missing or invalid arguments.\n\n/ppv $command\n"), text)
            assertTrue(text.endsWith("Run /ppv help ${command.substringBefore(' ')} for options."), text)
            assertFalse(text.contains("--"), text)
        }
        val viewer = PortalCommandActor(CommandAliasAudience(audience, "pp"), "Steve", java.util.UUID(0, 1), false) { it == "pluginportal.view" }
        messages.clear()
        PluginPortalBase.lamp.dispatch(viewer, "pp install LuckPerms")
        val denied = PlainTextComponentSerializer.plainText().serialize(messages.single())
        assertTrue(denied.contains("You do not have permission"), denied)
    }

    @Test
    fun `chat pages keep filters and console shows the complete list`() {
        val player = server.addPlayer()
        val rows = (1..9).map { number -> "Installed" to { Component.text("Entry $number") } }
        val playerAudience = CommandSenderAudience(player)
        sendPagedRows(playerAudience, rows, null, false, "/pp list --outdated")
        val firstPage = requireNotNull(player.nextComponentMessage())
        val plain = PlainTextComponentSerializer.plainText()
        assertTrue(plain.serialize(firstPage).contains("Entry 8"))
        assertFalse(plain.serialize(firstPage).contains("Entry 9"))
        fun clicks(component: Component): List<String> =
            listOfNotNull(component.clickEvent()?.value()) + component.children().flatMap(::clicks)
        assertTrue(clicks(firstPage).contains("/pp list --outdated --page 2"))
        sendPagedRows(playerAudience, rows, 2, false, "/pp list --outdated")
        val secondPage = plain.serialize(requireNotNull(player.nextComponentMessage()))
        assertTrue(secondPage.contains("Entry 9"))
        assertFalse(secondPage.contains("Entry 8"))
        sendPagedRows(CommandSenderAudience(server.consoleSender), rows, null, false, "/pp list")
        val console = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(console.contains("Entry 1") && console.contains("Entry 9"))
    }

    @Test
    fun `install completes marketplace names, quoting names with spaces`() {
        fun plugin(id: String, name: String) = Plugin(id, name, 0, Platforms(ModrinthPlatformEntry(
            entryId = "entry-$id", platform = MarketplacePlatform.MODRINTH, platformId = id,
            author = "fixture", description = null, iconURL = null, downloads = 0, lastModified = null,
            versions = emptyList(), followers = 0, lastSynced = Date(0),
        ), null, null, null), Date(0), Date(0))
        gg.flyte.pluginportal.common.SearchPlugins.search("Luc") { arrayOf(plugin("lp", "LuckPerms"), plugin("lc", "LuckyCrates")) }
        gg.flyte.pluginportal.common.SearchPlugins.search("Enc") { arrayOf(plugin("et", "Enchanted Timber")) }
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor, input)

        assertEquals(listOf("LuckPerms"), complete("pp install LuckP"))
        assertTrue(complete("pp install Luck").containsAll(listOf("LuckPerms", "LuckyCrates")))
        assertEquals(listOf("\"Enchanted Timber\""), complete("pp install Ench"))
        assertEquals(listOf("\"Enchanted Timber\""), complete("pp install \"Ench"))
    }

    @Test
    fun `an opened quote completes every name in quotes`() {
        fun plugin(id: String, name: String) = Plugin(id, name, 0, Platforms(ModrinthPlatformEntry(
            entryId = "entry-$id", platform = MarketplacePlatform.MODRINTH, platformId = id,
            author = "fixture", description = null, iconURL = null, downloads = 0, lastModified = null,
            versions = emptyList(), followers = 0, lastSynced = Date(0),
        ), null, null, null), Date(0), Date(0))
        gg.flyte.pluginportal.common.SearchPlugins.search("Pla") { arrayOf(plugin("papi", "PlaceholderAPI")) }
        gg.flyte.pluginportal.common.SearchPlugins.search("Enc") { arrayOf(plugin("et", "Enchanted Timber")) }
        val installed = listOf("PlaceholderAPI", "Enchanted Timber").map {
            gg.flyte.pluginportal.common.types.LocalPlugin("e-$it", it, it, "1", MarketplacePlatform.MODRINTH, "", "", 0)
        }
        gg.flyte.pluginportal.common.managers.LocalPluginCache.addAll(installed)
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor, input)
        try {
            assertEquals(listOf("\"PlaceholderAPI\""), complete("pp view \"Place"))
            assertEquals(listOf("PlaceholderAPI"), complete("pp view Place"))
            assertEquals(listOf("\"Enchanted Timber\""), complete("pp install \"Ench"))
            assertEquals(listOf("\"Enchanted Timber\""), complete("pp install Ench"))
            assertEquals(listOf("\"Enchanted Timber\""), complete("pp install \"Enchanted "))
            for (command in listOf("update", "uninstall", "platform", "blacklist")) {
                assertEquals(listOf("\"PlaceholderAPI\""), complete("pp $command \"place"), command)
                assertEquals(listOf("PlaceholderAPI"), complete("pp $command Place"), command)
                assertEquals(listOf("\"Enchanted Timber\""), complete("pp $command \"Ench"), command)
            }
        } finally {
            gg.flyte.pluginportal.common.managers.LocalPluginCache.removeAll(installed.toSet())
        }
    }

    @Test
    fun `--servers completes linked and velocity names, quoted after an opened quote`() {
        val state = com.google.gson.JsonParser.parseString("""{"nodes":[
            {"id":"00000000-0000-4000-8000-000000000001","name":"proxy","revoked":false},
            {"id":"00000000-0000-4000-8000-000000000002","name":"lobby","revoked":false,"inventory":{"listen":{"port":25566}}},
            {"id":"00000000-0000-4000-8000-000000000003","name":"Survival World","revoked":false,"inventory":{"listen":{"port":25567}}}]}""").asJsonObject
        val targets = gg.flyte.pluginportal.plugin.network.ServerTargets
        val live = targets.targets
        targets.targets = object : gg.flyte.pluginportal.plugin.network.TargetSource {
            override val nodeId = "00000000-0000-4000-8000-000000000001"
            override val role = "controller"
            override val commandName = "ppv"
            override fun state() = state
            override fun cachedState() = state
            override val backends = listOf(
                gg.flyte.pluginportal.common.runtime.ProxyBackend("lobby", "127.0.0.1:25566"),
                gg.flyte.pluginportal.common.runtime.ProxyBackend("survival", "127.0.0.1:25567"),
                gg.flyte.pluginportal.common.runtime.ProxyBackend("minigames", "127.0.0.1:25568"),
            )
        }
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = targets.complete(actor, input)
        try {
            assertEquals(listOf("lobby"), complete("pp install LuckPerms --servers lo"))
            assertEquals(listOf("\"lobby\""), complete("pp install LuckPerms --servers \"lo"))
            assertEquals(listOf("\"Survival World\""), complete("pp list --server Surv"))
            assertEquals(listOf("\"Survival World\""), complete("pp list --server \"Surv"))
            assertEquals(listOf("minigames"), complete("pp update LuckPerms --server mini"))
            assertEquals(listOf("lobby,minigames"), complete("pp install LuckPerms --servers lobby,m"))
            assertEquals(listOf("\"lobby,minigames\""), complete("pp install LuckPerms --servers \"lobby,m"))
            assertEquals(listOf("\"lobby,Survival World\""), complete("pp install LuckPerms --servers lobby,S"))

            assertTrue(server.dispatchCommand(server.consoleSender, "pp list --server lobby,minigames"))
            var message: Component? = null
            repeat(50) { if (message == null) message = server.consoleSender.nextComponentMessage() ?: run { Thread.sleep(100); null } }
            val reply = PlainTextComponentSerializer.plainText().serialize(requireNotNull(message))
            assertTrue(reply.contains("minigames is in your Velocity config but isn't linked. Run /pp link in that server's console."), reply)
        } finally {
            targets.targets = live
        }
    }

    @Test
    fun `completion hints are shown as written`() {
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor, input)
        // This test server is not linked.
        assertEquals(listOf("(link this server first: /pp link)"), complete("pp install LuckPerms --servers "))
        assertEquals(listOf("(link this server first: /pp link)"), complete("pp list --server "))

        // An uncached search answers at once; point it at a closed local port so the background search never leaves the machine.
        val dev = System.setProperty("pluginportal.dev", "true")
        val apiUrl = System.setProperty("pluginportal.apiUrl", "http://127.0.0.1:9")
        try {
            val started = System.nanoTime()
            assertEquals(listOf("(Searching...)"), complete("pp install Xqv"))
            assertTrue(System.nanoTime() - started < java.util.concurrent.TimeUnit.SECONDS.toNanos(1))
        } finally {
            Thread.sleep(500) // let the background search fail before restoring the API URL
            if (dev == null) System.clearProperty("pluginportal.dev") else System.setProperty("pluginportal.dev", dev)
            if (apiUrl == null) System.clearProperty("pluginportal.apiUrl") else System.setProperty("pluginportal.apiUrl", apiUrl)
        }
    }

    @Test
    fun `install offers flags once the plugin name is given`() {
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor, input)

        val afterName = complete("pp install LuckPerms ")
        assertTrue(afterName.containsAll(listOf("--from", "--channel", "--servers", "--version")), afterName.toString())
        assertEquals(listOf("--server", "--servers"), complete("pp install LuckPerms --ser").sorted())
        assertFalse(complete("pp install LuckPerms --servers lobby ").contains("--servers"))
        assertTrue(complete("pp install LuckPerms --version 1.0 ").contains("--servers"))
        assertFalse(complete("pp install ").any { it.startsWith("--") }, "the name is still required")
    }

    @Test
    fun `marketplace choices page with the command that listed them`() {
        val plugins = (1..10).map { number ->
            val entry = ModrinthPlatformEntry(
                entryId = "entry$number", platform = MarketplacePlatform.MODRINTH, platformId = "choice$number",
                author = "fixture", description = null, iconURL = null, downloads = 0, lastModified = null,
                versions = emptyList(), followers = 0, lastSynced = Date(0),
            )
            Plugin("choice$number", "Choice $number", 0, Platforms(entry, null, null, null), Date(0), Date(0))
        }
        val player = server.addPlayer()
        val playerAudience = CommandSenderAudience(player)
        val plain = PlainTextComponentSerializer.plainText()
        fun clicks(component: Component): List<String> =
            listOfNotNull(component.clickEvent()?.value()) + component.children().flatMap(::clicks)

        sendPluginListMessage(playerAudience, "Choose a plugin to view", plugins, "view", pageCommand = "/pp view \"Choice\"")
        val firstPage = requireNotNull(player.nextComponentMessage())
        assertTrue(plain.serialize(firstPage).contains("Choice 8"))
        assertFalse(plain.serialize(firstPage).contains("Choice 9"))
        assertTrue(clicks(firstPage).contains("/pp view \"Choice\" --page 2"))

        sendPluginListMessage(playerAudience, "Choose a plugin to view", plugins, "view", page = 2, pageCommand = "/pp view \"Choice\"")
        val secondPage = plain.serialize(requireNotNull(player.nextComponentMessage()))
        assertTrue(secondPage.contains("Choice 10"))
        assertFalse(secondPage.contains("Choice 8 "))

        sendPluginListMessage(CommandSenderAudience(server.consoleSender), "Choose", plugins, "view")
        val console = plain.serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(console.contains("/pp view \"choice1\" --from modrinth --byId") && console.contains("Choice 10"))
    }

    @Test
    fun `blacklist reads page flags when no plugin name is given`() {
        assertTrue(server.dispatchCommand(server.consoleSender, "pp blacklist --page 2"))
        val plain = PlainTextComponentSerializer.plainText()
        var reply: Component? = null
        repeat(50) { if (reply == null) reply = server.consoleSender.nextComponentMessage() ?: run { Thread.sleep(100); null } }
        assertTrue(plain.serialize(requireNotNull(reply)).contains("No plugins are blacklisted"))
    }

    @Test
    fun `key clear command removes persisted authentication`() {
        Config.setApiKey("pp_test_key")

        assertTrue(server.dispatchCommand(server.consoleSender, "pp key clear"))
        assertNull(Config.getApiKey())

        val message = PlainTextComponentSerializer.plainText().serialize(requireNotNull(server.consoleSender.nextComponentMessage()))
        assertTrue(message.contains("API key cleared"), message)
    }


    private fun reply(): String {
        var message: Component? = null
        repeat(50) { if (message == null) message = server.consoleSender.nextComponentMessage() ?: run { Thread.sleep(100); null } }
        return PlainTextComponentSerializer.plainText().serialize(requireNotNull(message))
    }

    @Test
    fun `positional and flag marketplace or channel must agree, in any case`() {
        assertTrue(server.dispatchCommand(server.consoleSender, "pp install Fixture HANGAR --from Modrinth"))
        assertTrue(reply().contains("You chose two marketplaces: hangar and --from modrinth"))
        assertTrue(server.dispatchCommand(server.consoleSender, "pp install Fixture --from modrinth --channel BETA modrinth Alpha"))
        assertTrue(reply().contains("You chose two channels: alpha and --channel beta"))
        assertTrue(server.dispatchCommand(server.consoleSender, "pp view Fixture spigotmc --from POLYMART"))
        assertTrue(reply().contains("You chose two marketplaces: spigotmc and --from polymart"))
        assertTrue(server.dispatchCommand(server.consoleSender, "pp search Fixture --from hangar Modrinth"))
        assertTrue(reply().contains("You chose two marketplaces: modrinth and --from hangar"))
        assertTrue(server.dispatchCommand(server.consoleSender, "pp platform Fixture MODRINTH --from hangar"))
        assertTrue(reply().contains("You chose two marketplaces: modrinth and --from hangar"))
        assertTrue(server.dispatchCommand(server.consoleSender, "pp platform Fixture"))
        assertTrue(reply().contains("/pp platform \"Fixture\" --from modrinth"))
    }

    @Test
    fun `--from and --channel offer only what the named plugin has for this server`() {
        val serverType = gg.flyte.pluginportal.common.util.currentServerTypePreference().first()
        val minecraft = listOfNotNull(gg.flyte.pluginportal.common.util.currentMinecraftVersion())
        fun version(number: String, channel: String?, type: ServerType = serverType) =
            Version(number, Date(0), channel, null, null, minecraft, arrayOf(type), null)
        fun modrinth(id: String) = ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, "fixture", null, null, 0, null, emptyList(), 0, Date(0))
        fun hangar(id: String) = HangarPlatformEntry("h-$id", MarketplacePlatform.HANGAR, id, "fixture", null, null, 0, null, emptyList(), 0)
        fun spigot(id: String) = SpigotMCPlatformEntry("s-$id", MarketplacePlatform.SPIGOTMC, id, "fixture", null, null, 0, null, emptyList(), SpigotMCRating(0, 0.0))
        val essentials = Plugin("ess", "EssentialsX", 0, Platforms(modrinth("essx"), null, hangar("EssentialsX"), null), Date(0), Date(0))
        val chat = Plugin("chat", "EssentialsX Chat", 0, Platforms(null, spigot("1234"), null, null), Date(0), Date(0))
        gg.flyte.pluginportal.common.SearchPlugins.search("Ess") { arrayOf(essentials, chat) }
        // Modrinth: release and beta fit this server; the alpha is a Velocity build. Hangar: only an alpha fits.
        PlatformVersions.load(PlatformId("essx", MarketplacePlatform.MODRINTH)) {
            listOf(version("2.1", "release"), version("2.2-beta", "BETA"), version("2.3-alpha", "alpha", ServerType.VELOCITY))
        }
        PlatformVersions.load(PlatformId("EssentialsX", MarketplacePlatform.HANGAR)) {
            listOf(version("3.0-alpha", "Alpha"), version("2.9", "release", ServerType.VELOCITY))
        }
        val actor = PortalCommandActor(net.kyori.adventure.audience.Audience.empty(), "CONSOLE", java.util.UUID(0, 0), true) { true }
        fun complete(input: String) = gg.flyte.pluginportal.plugin.network.ServerTargets.complete(actor, input)
        val outputs = linkedMapOf<String, List<String>>()
        fun check(input: String, expected: List<String>) {
            val actual = complete(input)
            outputs[input] = actual
            assertEquals(expected, actual, input)
        }

        check("pp install EssentialsX --from ", listOf("modrinth", "hangar"))
        check("pp install essentialsx --from MOD", listOf("modrinth"))
        check("pp install \"EssentialsX Chat\" --from ", listOf("spigotmc"))
        check("pp install Essentials --from ", listOf("modrinth", "hangar", "spigotmc"))
        check("pp view EssentialsX --from h", listOf("hangar"))
        check("pp install EssentialsX --channel ", listOf("release", "beta"))
        check("pp install EssentialsX --from modrinth --channel ", listOf("release", "beta"))
        check("pp install EssentialsX --from hangar --channel ", listOf("alpha"))
        check("pp install EssentialsX --channel B", listOf("beta"))
        check("pp install EssentialsX HANGAR --channel ", listOf("alpha"))
        check("pp install Zzunknown --channel ", listOf("release", "beta", "alpha"))

        val afterName = complete("pp install EssentialsX ")
        outputs["pp install EssentialsX "] = afterName
        assertTrue(afterName.containsAll(listOf("--from", "--channel")), afterName.toString())
        assertTrue(afterName.all { it.startsWith("--") }, "no positional marketplace: $afterName")
        val afterMarketplace = complete("pp install EssentialsX modrinth ")
        outputs["pp install EssentialsX modrinth "] = afterMarketplace
        assertTrue(afterMarketplace.all { it.startsWith("--") }, "no positional channel: $afterMarketplace")
        assertFalse(complete("pp install EssentialsX --from modrinth ").contains("--from"))
        for (command in listOf("view", "search")) {
            assertTrue(complete("pp $command EssentialsX ").all { it.startsWith("--") }, command)
        }
        outputs.forEach { (input, result) -> println("COMPLETION [$input] -> $result") }
    }
}
