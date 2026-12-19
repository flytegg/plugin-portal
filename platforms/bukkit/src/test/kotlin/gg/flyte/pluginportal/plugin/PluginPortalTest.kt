package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.PlatformId
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.sendPagedRows
import gg.flyte.pluginportal.common.chat.sendPluginListMessage
import gg.flyte.pluginportal.common.commands.lamp.CommandAliasAudience
import gg.flyte.pluginportal.common.commands.lamp.CommandSenderAudience
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.managers.LocalPluginCache
import gg.flyte.pluginportal.common.managers.ServerTelemetryManager
import gg.flyte.pluginportal.common.types.HangarPlatformEntry
import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.ModrinthPlatformEntry
import gg.flyte.pluginportal.common.types.Platforms
import gg.flyte.pluginportal.common.types.Plugin
import gg.flyte.pluginportal.common.types.SpigotMCPlatformEntry
import gg.flyte.pluginportal.common.types.SpigotMCRating
import gg.flyte.pluginportal.common.types.Version
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import gg.flyte.pluginportal.plugin.TestServer.clicks
import gg.flyte.pluginportal.plugin.TestServer.console
import gg.flyte.pluginportal.plugin.TestServer.server
import gg.flyte.pluginportal.plugin.TestServer.text
import gg.flyte.pluginportal.plugin.network.ServerTargets
import gg.flyte.pluginportal.plugin.network.TargetSource
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Date
import java.util.UUID

class PluginPortalTest {
    private val plugin get() = TestServer.plugin
    private val plain = PlainTextComponentSerializer.plainText()
    private val consoleActor = PortalCommandActor(Audience.empty(), "CONSOLE", UUID(0, 0), true) { true }
    private fun complete(input: String) = ServerTargets.complete(consoleActor, input)

    @BeforeEach fun reset() = TestServer.reset()

    /** Sends through Lamp as a player using [alias] as the root command, collecting what it sends. */
    private fun dispatchAs(alias: String, input: String, permission: (String) -> Boolean = { true }): List<Component> {
        val messages = mutableListOf<Component>()
        val audience = object : Audience { override fun sendMessage(message: Component) { messages += message } }
        PluginPortalBase.lamp.dispatch(PortalCommandActor(CommandAliasAudience(audience, alias), "Steve", UUID(0, 1), false, permission), input)
        TestServer.awaitWorkers()
        return messages
    }

    private fun modrinth(id: String, name: String) = Plugin(id, name, 0, Platforms(ModrinthPlatformEntry(
        entryId = "entry-$id", platform = MarketplacePlatform.MODRINTH, platformId = id,
        author = "fixture", description = null, iconURL = null, downloads = 0, lastModified = null,
        versions = emptyList(), followers = 0, lastSynced = Date(0),
    ), null, null, null), Date(0), Date(0))

    @Test
    fun `telemetry omits key data and credentials even with an authenticated client`() {
        val api = TestServer.api
        api.validKey = UUID.randomUUID().toString()
        Config.setApiKey(api.validKey)
        assertTrue(PortalApplication.refreshEntitlement())
        api.telemetry.clear()
        api.authenticatedTelemetry.clear()
        try {
            ServerTelemetryManager.recordStartup()
            ServerTelemetryManager.recordUpdateQueued("4.0.1")
            assertEquals(setOf("startup", "update-queued"), api.telemetry.keys)
            assertEquals("4.0.1", api.telemetry.getValue("update-queued")["targetVersion"].asString)
            org.junit.jupiter.api.Assertions.assertAll(
                { assertTrue(api.authenticatedTelemetry.isEmpty(), "Telemetry sent authentication headers") },
                {
                    for (body in api.telemetry.values) {
                        assertTrue(body.has("serverId") && body.has("outcomes"))
                        assertFalse(body.has("licenseKeyHash") || body.has("licenseKeyMasked"), "Telemetry sent key fields")
                        assertFalse(api.validKey in body.toString())
                    }
                },
            )
        } finally {
            gg.flyte.pluginportal.common.API.enableAuthenticatedClient(null)
        }
    }

    @Test
    fun `info and Premium refusals link to the account page until Premium is active`() {
        val dashboard = "https://pluginportal.link/dashboard?tab=account"
        fun links(input: String) = dashboard in dispatchAs("pp", input).flatMap(::clicks)
        val info = text(console("pp info"))
        assertTrue("API keys" in info && dashboard.removePrefix("https://") in info, info)
        assertTrue(links("pp info") && links("pp updateAll"), "no key")
        Config.setApiKey(UUID.randomUUID().toString())
        assertFalse(PortalApplication.refreshEntitlement())
        assertTrue(links("pp info") && links("pp updateAll"), "a key the API rejects")
        TestServer.api.validKey = UUID.randomUUID().toString()
        Config.setApiKey(TestServer.api.validKey)
        assertTrue(PortalApplication.refreshEntitlement())
        assertFalse(links("pp info"), "Premium")
    }

    @Test
    fun `remove completes and uninstalls with the same help as delete`() {
        TestServer.catalog("Fixture", TestServer.version("Fixture", "1.0"))
        console("pp install Fixture")
        assertTrue("remove" in complete("pp rem"))
        assertTrue("Fixture" in complete("pp remove "))
        val help = text(console("pp help remove"))
        assertEquals(text(console("pp help uninstall")), help)
        assertTrue("/pp delete" in help && "/pp remove" in help, help)
        val jar = with(LocalPluginCache) { single { it.name == "Fixture" }.findFile()!! }
        console("pp remove Fixture")
        assertFalse(jar.exists())
        assertFalse(LocalPluginCache.any { it.name == "Fixture" })
    }

    @Test
    fun `existing on-disk key remains compatible across reloads`() {
        val licenseFile = plugin.dataFolder.resolve("mclicense.txt")
        licenseFile.writeText("existing-fixture-license")
        try {
            val manager = EntitlementManager(PortalApplication.runtime)
            assertEquals("existing-fixture-license", manager.loadConfiguredKey())
            assertEquals("existing-fixture-license", Config.getApiKey())
            Config.clearAuthenticationKey()
            assertEquals("existing-fixture-license", EntitlementManager(PortalApplication.runtime).loadConfiguredKey())
        } finally {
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
            licenseFile.delete()
        }
    }

    @Test
    fun `command help works through every alias without intercepting commands`() {
        for (alias in listOf("pp", "pluginportal", "ppm")) {
            val message = text(console("$alias help update"))
            assertTrue(message.contains("--refresh"), message)
            assertTrue(message.contains("--ignoreOutdated"), message)
        }
    }

    @Test
    fun `short server commands name the command to run and reject conflicting targets`() {
        for (alias in listOf("pp", "pluginportal", "ppm")) {
            assertEquals(1, console("$alias link cancel").size, "link cancel answers once")
            val usage = text(console("$alias link confirm"))
            assertTrue(usage.contains("/$alias link --name <name>"), usage)
            val refresh = text(console("$alias refresh"))
            assertTrue(refresh.contains("/$alias refresh --servers"), refresh)
            val conflict = text(console("$alias refresh --server a --servers b"))
            assertTrue(conflict.contains("--server") && conflict.contains("--servers") && !conflict.contains("Refreshing"), conflict)
        }
    }

    @Test
    fun `legacy network commands disappear from registration completion and help`() {
        assertNull(server.getPluginCommand("ppnetwork"))
        val completions = PluginPortalBase.lamp.autoCompleter().complete(consoleActor, "pp ")
        assertFalse(completions.contains("network"), completions.toString())
        assertTrue(completions.containsAll(listOf("link", "refresh", "servers", "history")), completions.toString())
        val message = text(console("pp network status"))
        assertTrue(message.contains("Unknown command"), message)
    }

    @Test
    fun `reload keeps its config names but completion and help show only reload`() {
        val completions = complete("pp ")
        assertTrue("reload" in completions && "config" !in completions, completions.toString())
        assertEquals(emptyList<String>(), complete("pp config "))
        for (command in listOf("pp reload", "pp config reload", "pp config refresh")) {
            assertTrue("config.yml" in text(console(command)), command)
        }
        val help = text(console("pp help reload")) + text(console("pp help 3"))
        assertFalse("config reload" in help || "config refresh" in help, help)
    }

    @Test
    fun `editor takes no console switch`() {
        assertFalse(complete("pp editor ").any { "isConsole" in it }, complete("pp editor ").toString())
        assertFalse("isConsole" in text(console("pp help editor")))
    }

    @Test
    fun `server help preserves command aliases in text clicks and hover hints`() {
        for (alias in listOf("pp", "ppm", "pluginportal", "ppv", "pluginportalvelocity")) {
            val overview = dispatchAs(alias, "pp help 3").single()
            assertTrue(plain.serialize(overview).contains("\n/$alias link "), plain.serialize(overview))
            val install = dispatchAs(alias, "pp help install").single()
            assertTrue(clicks(install).contains("/$alias install --channel "), clicks(install).toString())
            for (message in listOf(overview, install)) {
                fun inspect(component: Component) {
                    component.clickEvent()?.let {
                        if (it.action() == ClickEvent.Action.RUN_COMMAND || it.action() == ClickEvent.Action.SUGGEST_COMMAND) {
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
    fun `help lists exactly the flags and short forms each command takes`() {
        val commands = PluginPortalBase.lamp.registry().commands().filter { !it.isSecret && it.path().contains(' ') }
        for ((topic, group) in commands.groupBy { gg.flyte.pluginportal.common.commands.helpTopic(it.path().split(' ')[1])!! }) {
            val flags = group.flatMap { it.parameters().values }.filter { it.isFlag || it.isSwitch }
                .associateBy { "--" + (if (it.isFlag) it.flagName() else it.switchName()) }
            val help = (listOf(topic.args) + topic.notes + topic.options.flatMap { listOfNotNull(it.flag, it.note) }).joinToString("\n")
            flags.keys.forEach { assertTrue(it in help, "help for ${topic.name} misses $it") }
            topic.options.filter { it.flag.startsWith("--") }.forEach { assertTrue(it.flag in flags, "help for ${topic.name} lists ${it.flag}, which it does not take") }
            for (option in topic.options) {
                val short = option.note?.let { Regex("Short form -(\\w)").find(it) }?.groupValues?.get(1) ?: continue
                assertEquals(short.single(), flags.getValue(option.flag).shorthand(), "${topic.name} ${option.flag}")
            }
        }
    }

    @Test
    fun `usage errors show the required form and where to find options in one message`() {
        for (input in listOf("pp search", "pp search ViaVersion --page two", "pp delete")) {
            val text = plain.serialize(dispatchAs("ppv", input).single())
            val command = if (input == "pp delete") "uninstall <plugin>" else "search <query>"
            assertTrue(text.contains("/ppv $command"), text)
            assertTrue(text.contains("/ppv help ${command.substringBefore(' ')}"), text)
            assertFalse(text.contains("--"), text)
        }
        val denied = dispatchAs("pp", "pp install LuckPerms") { it == "pluginportal.view" }
        assertEquals(1, denied.size)
        assertTrue(TestServer.api.requests.isEmpty(), "a denied install must not reach the marketplace: ${TestServer.api.requests}")
    }

    @Test
    fun `chat pages keep filters and console shows the complete list`() {
        val player = server.addPlayer()
        val rows = (1..9).map { number -> "Installed" to { Component.text("Entry $number") } }
        val playerAudience = CommandSenderAudience(player)
        sendPagedRows(playerAudience, rows, null, false, "/pp list --outdated")
        val firstPage = requireNotNull(player.nextComponentMessage())
        assertTrue(plain.serialize(firstPage).contains("Entry 8"))
        assertFalse(plain.serialize(firstPage).contains("Entry 9"))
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
    fun `plugin names complete from the marketplace and installed plugins, quoted when they need it`() {
        TestServer.fixtures += listOf(modrinth("lp", "LuckPerms"), modrinth("lc", "LuckyCrates"), modrinth("papi", "PlaceholderAPI"), modrinth("et", "Enchanted Timber"))
        LocalPluginCache.addAll(listOf("PlaceholderAPI", "Enchanted Timber").map {
            LocalPlugin("e-$it", it, it, "1", MarketplacePlatform.MODRINTH, "", "", 0)
        })
        // The first completion starts a background search through the API; the next ones read its result.
        for (prefix in listOf("Luc", "Ench", "Place")) { complete("pp install $prefix"); TestServer.awaitWorkers() }

        assertEquals(listOf("LuckPerms"), complete("pp install LuckP"))
        assertTrue(complete("pp install Luck").containsAll(listOf("LuckPerms", "LuckyCrates")))
        assertEquals(listOf("\"Enchanted Timber\""), complete("pp install Ench"))
        assertEquals(listOf("\"Enchanted Timber\""), complete("pp install \"Ench"))
        assertEquals(listOf("\"Enchanted Timber\""), complete("pp install \"Enchanted "))
        assertEquals(listOf("\"PlaceholderAPI\""), complete("pp view \"Place"))
        assertEquals(listOf("PlaceholderAPI"), complete("pp view Place"))
        for (command in listOf("update", "uninstall", "platform", "blacklist")) {
            assertEquals(listOf("\"PlaceholderAPI\""), complete("pp $command \"place"), command)
            assertEquals(listOf("PlaceholderAPI"), complete("pp $command Place"), command)
            assertEquals(listOf("\"Enchanted Timber\""), complete("pp $command \"Ench"), command)
        }
    }

    @Test
    fun `--servers completes linked and velocity names, quoted after an opened quote`() {
        val state = com.google.gson.JsonParser.parseString("""{"nodes":[
            {"id":"00000000-0000-4000-8000-000000000001","name":"proxy","revoked":false},
            {"id":"00000000-0000-4000-8000-000000000002","name":"lobby","revoked":false,"inventory":{"listen":{"port":25566}}},
            {"id":"00000000-0000-4000-8000-000000000003","name":"Survival World","revoked":false,"inventory":{"listen":{"port":25567}}}]}""").asJsonObject
        ServerTargets.targets = object : TargetSource {
            override val nodeId = "00000000-0000-4000-8000-000000000001"
            override val role = "controller"
            override val commandName = "ppv"
            override fun state() = state
            override fun cachedState() = state
            override fun submit(targets: List<String>, action: com.google.gson.JsonObject) = error("not sent in this test")
            override val backends = listOf(
                gg.flyte.pluginportal.common.runtime.ProxyBackend("lobby", "127.0.0.1:25566"),
                gg.flyte.pluginportal.common.runtime.ProxyBackend("survival", "127.0.0.1:25567"),
                gg.flyte.pluginportal.common.runtime.ProxyBackend("minigames", "127.0.0.1:25568"),
            )
        }
        assertEquals(listOf("lobby"), complete("pp install LuckPerms --servers lo"))
        assertEquals(listOf("all"), complete("pp list --servers a"))
        assertEquals("all", complete("pp update LuckPerms --servers ").first())
        assertEquals(listOf("\"lobby\""), complete("pp install LuckPerms --servers \"lo"))
        assertEquals(listOf("\"Survival World\""), complete("pp list --server Surv"))
        assertEquals(listOf("\"Survival World\""), complete("pp list --server \"Surv"))
        assertEquals(listOf("minigames"), complete("pp update LuckPerms --server mini"))
        assertEquals(listOf("lobby,minigames"), complete("pp install LuckPerms --servers lobby,m"))
        assertEquals(listOf("\"lobby,minigames\""), complete("pp install LuckPerms --servers \"lobby,m"))
        assertEquals(listOf("\"lobby,Survival World\""), complete("pp install LuckPerms --servers lobby,S"))

        val reply = text(console("pp list --server lobby,minigames"))
        assertTrue(reply.contains("minigames") && reply.contains("/pp link"), reply)
        assertFalse(TestServer.api.requests.any { it.startsWith("/network/operations") }, "an unlinked target must not send an operation")
    }

    @Test
    fun `completion hints are shown as written`() {
        // This test server is not linked.
        assertEquals(listOf("(link this server first: /pp link)"), complete("pp install LuckPerms --servers "))
        assertEquals(listOf("(link this server first: /pp link)"), complete("pp list --server "))
        // An uncached search answers at once and searches in the background.
        assertEquals(listOf("(Searching...)"), complete("pp install Xqv"))
        TestServer.awaitWorkers()
        assertTrue(TestServer.api.requests.contains("/v4/search"), TestServer.api.requests.toString())
    }

    @Test
    fun `install offers flags once the plugin name is given`() {
        val afterName = complete("pp install LuckPerms ")
        assertTrue(afterName.containsAll(listOf("--from", "--channel", "--servers", "--version")), afterName.toString())
        // --server still parses but is no longer offered.
        assertEquals(listOf("--servers"), complete("pp install LuckPerms --ser"))
        assertFalse(complete("pp install LuckPerms --servers lobby ").contains("--servers"))
        assertTrue(complete("pp install LuckPerms --version 1.0 ").contains("--servers"))
        assertFalse(complete("pp install ").any { it.startsWith("--") }, "the name is still required")
    }

    @Test
    fun `--version offers the API's version list, those that fit first, loaded once in the background`() {
        gg.flyte.pluginportal.common.v4.V4Versions.clear()
        TestServer.catalog("Versioned",
            TestServer.version("Versioned", "3.0", minecraft = TestServer.otherMinecraft, released = 5),
            TestServer.version("Versioned", "2.2-beta", channel = "beta", released = 4),
            TestServer.version("Versioned", "2.1", released = 3),
            TestServer.version("Versioned", "2.0", released = 2),
        )
        // Completion never waits: the first calls start the search and the version list in the background.
        complete("pp install Versioned --version "); TestServer.awaitWorkers()
        assertEquals(listOf("(Loading versions...)"), complete("pp install Versioned --version "))
        TestServer.awaitWorkers()
        val loads = TestServer.api.requests.count { it.endsWith("/versions") }
        assertEquals(1, loads, TestServer.api.requests.toString())

        assertEquals(listOf("2.1", "2.0", "3.0", "2.2-beta"), complete("pp install Versioned --version "))
        assertEquals(listOf("2.1", "2.0", "2.2-beta"), complete("pp install Versioned --version 2."))

        // update completes the installed plugin by its ref, from the same cached list.
        LocalPluginCache.add(LocalPlugin("e-versioned", "versioned", "Versioned", "2.0", MarketplacePlatform.MODRINTH, "", "", 0, projectId = "prj_versioned"))
        assertEquals(listOf("2.1", "2.0", "3.0", "2.2-beta"), complete("pp update Versioned --version "))
        assertEquals(loads, TestServer.api.requests.count { it.endsWith("/versions") }, "completion reads the cached list")
    }

    @Test
    fun `marketplace choices page with the command that listed them`() {
        val plugins = (1..10).map { number -> modrinth("choice$number", "Choice $number") }
        val player = server.addPlayer()
        val playerAudience = CommandSenderAudience(player)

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
    fun `search --exact keeps only plugins with the full name, as view and install do`() {
        TestServer.fixtures += listOf(modrinth("lp", "LuckPerms"), modrinth("lpx", "LuckPerms Extras"), modrinth("lc", "LuckyCrates"))
        val all = text(console("pp search luckperms"))
        assertTrue("LuckPerms Extras" in all, all)
        for (flag in listOf("--exact", "-e")) {
            val exact = text(console("pp search luckperms $flag"))
            assertTrue("LuckPerms" in exact && "LuckPerms Extras" !in exact && "LuckyCrates" !in exact, "$flag: $exact")
        }
        val none = text(console("pp search Luck --exact"))
        assertFalse("LuckPerms" in none || "LuckyCrates" in none, none)
    }

    @Test
    fun `blacklist reads page flags when no plugin name is given`() {
        LocalPluginCache.add(LocalPlugin("e-page", "page", "--page", "1", MarketplacePlatform.MODRINTH, "", "", 0))
        val reply = console("pp blacklist --page 2")
        assertEquals(1, reply.size, text(reply))
        assertFalse(LocalPluginCache.single { it.platformId == "page" }.excludedFromUpdates, "--page was read as a plugin name")
    }

    @Test
    fun `key clear command removes persisted authentication`() {
        Config.setApiKey("pp_test_key")
        val reply = text(console("pp key clear"))
        assertNull(Config.getApiKey())
        assertFalse(reply.contains("pp_test_key"), reply)
    }

    @Test
    fun `positional and flag marketplace or channel must agree, in any case`() {
        fun conflict(command: String, vararg named: String) {
            val reply = text(console(command))
            named.forEach { assertTrue(reply.contains(it), "$command: $reply") }
        }
        conflict("pp install Fixture HANGAR --from Modrinth", "hangar", "--from modrinth")
        conflict("pp install Fixture --from modrinth --channel BETA modrinth Alpha", "alpha", "--channel beta")
        conflict("pp view Fixture spigotmc --from POLYMART", "spigotmc", "--from polymart")
        conflict("pp search Fixture --from hangar Modrinth", "modrinth", "--from hangar")
        conflict("pp platform Fixture MODRINTH --from hangar", "modrinth", "--from hangar")
        // -F is --from on every command that takes a marketplace.
        for (command in listOf("install", "view", "search", "platform")) conflict("pp $command Fixture HANGAR -F modrinth", "hangar", "--from modrinth")
        assertTrue(TestServer.api.requests.isEmpty(), "a conflicting command must not reach the marketplace: ${TestServer.api.requests}")
        conflict("pp platform Fixture", "/pp platform \"Fixture\" --from modrinth")
    }

    @Test
    fun `--from offers only the named plugin's marketplaces, --channel the channels the API takes`() {
        fun modrinth(id: String) = ModrinthPlatformEntry("m-$id", MarketplacePlatform.MODRINTH, id, "fixture", null, null, 0, null, emptyList(), 0, Date(0))
        fun hangar(id: String) = HangarPlatformEntry("h-$id", MarketplacePlatform.HANGAR, id, "fixture", null, null, 0, null, emptyList(), 0)
        fun spigot(id: String) = SpigotMCPlatformEntry("s-$id", MarketplacePlatform.SPIGOTMC, id, "fixture", null, null, 0, null, emptyList(), SpigotMCRating(0, 0.0))
        val essentials = Plugin("ess", "EssentialsX", 0, Platforms(modrinth("essx"), null, hangar("EssentialsX"), null), Date(0), Date(0))
        val chat = Plugin("chat", "EssentialsX Chat", 0, Platforms(null, spigot("1234"), null, null), Date(0), Date(0))
        gg.flyte.pluginportal.common.SearchPlugins.search("Ess") { arrayOf(essentials, chat) }
        fun check(input: String, expected: List<String>) = assertEquals(expected, complete(input), input)

        check("pp install EssentialsX --from ", listOf("modrinth", "hangar"))
        check("pp install essentialsx --from MOD", listOf("modrinth"))
        check("pp install \"EssentialsX Chat\" --from ", listOf("spigotmc"))
        check("pp install Essentials --from ", listOf("modrinth", "hangar", "spigotmc"))
        check("pp view EssentialsX --from h", listOf("hangar"))
        // Which builds a channel has for this server is the API's answer when the command runs.
        check("pp install EssentialsX --channel ", listOf("release", "beta", "alpha"))
        check("pp install EssentialsX --channel B", listOf("beta"))
        check("pp install Zzunknown --channel ", listOf("release", "beta", "alpha"))

        val afterName = complete("pp install EssentialsX ")
        assertTrue(afterName.containsAll(listOf("--from", "--channel")), afterName.toString())
        assertTrue(afterName.all { it.startsWith("--") }, "no positional marketplace: $afterName")
        val afterMarketplace = complete("pp install EssentialsX modrinth ")
        assertTrue(afterMarketplace.all { it.startsWith("--") }, "no positional channel: $afterMarketplace")
        assertFalse(complete("pp install EssentialsX --from modrinth ").contains("--from"))
        for (command in listOf("view", "search")) {
            assertTrue(complete("pp $command EssentialsX ").all { it.startsWith("--") }, command)
        }
    }
}
