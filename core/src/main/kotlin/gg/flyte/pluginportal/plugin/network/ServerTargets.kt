package gg.flyte.pluginportal.plugin.network

import gg.flyte.pluginportal.common.logging.logText
import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.commands.lamp.PortalCommandActor
import gg.flyte.pluginportal.common.commands.lamp.completionHint
import gg.flyte.pluginportal.common.commands.lamp.isCompletionHint
import gg.flyte.pluginportal.common.managers.MarketplacePluginCache
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.plugin.PortalApplication
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import revxrsal.commands.autocomplete.SuggestionProvider
import revxrsal.commands.command.ExecutableCommand
import revxrsal.commands.stream.StringStream
import revxrsal.commands.node.ExecutionContext
import revxrsal.commands.node.ParameterNode

object ServerTargets {
    private val targetArgument = Regex("""(?:^|\s)(?:--servers?|-s|-S)\s+("[^"]*"?|[^\s"]*)$""")

    fun completingTarget(input: String): String? = targetArgument.find(input)?.groupValues?.get(1)

    private val targetFlag = Regex("""(?:^|\s)(?:--servers?|-S)(?=\s|$)""")

    /** Whether the command being typed targets other servers with `--servers`, `--server` or `-S`. */
    fun targetsOtherServers(input: String) = targetFlag.containsMatchIn(input)

    /** Where targets come from; tests swap in a fake network. */
    @Volatile var targets: TargetSource = LiveTargetSource

    /**
     * Completes any argument. Providers return plain names; here a name is quoted when it has a space,
     * and every name is quoted once the user opens a quote, so `"Place` finds `"PlaceholderAPI"`.
     * Lamp keeps only suggestions that start with the typed text, which drops those quoted forms and
     * hints, so the argument under the cursor is also completed here. Lamp offers flags only after every
     * optional positional, so add them once the required arguments are present (e.g.
     * `install LuckPerms --servers`), or when the user types `-`.
     */
    fun complete(actor: PortalCommandActor, input: String): List<String> {
        val openQuote = input.count { it == '"' } % 2 == 1
        val typed = Typed.of(input)
        typed?.let { flagValueSuggestions(actor, input, it) }?.let { values -> return values.map { quote(it, openQuote) }.distinct() }
        val own = typed?.let { argumentSuggestions(actor, input, it) }.orEmpty()
        val lamp = PluginPortalBase.lamp.autoCompleter().complete(actor, input).filter { !openQuote || it.startsWith('"') }
        val names = (own + lamp).map { quote(it, openQuote) }
        // --server still works but is no longer offered; --servers takes one name or many.
        return (names + typed?.let(::flagSuggestions).orEmpty()).distinct().filter { it != "--server" }
    }

    private fun quote(value: String, openQuote: Boolean) = when {
        isCompletionHint(value) -> value
        openQuote -> "\"${value.trim('"')}\""
        ' ' in value && !value.startsWith('"') -> "\"$value\""
        else -> value
    }

    /** Matches what was typed, ignoring an opening quote; hints always stay. */
    private fun List<String>.typedPrefix(typed: Typed): List<String> {
        val current = typed.current.trimStart('"')
        return filter { isCompletionHint(it) || it.trim('"').startsWith(current, ignoreCase = true) }
    }

    /** The command being typed: the words before the cursor and the partial word under it. */
    private class Typed(val command: ExecutableCommand<PortalCommandActor>, val words: List<String>, val current: String, val start: Int) {
        val parameters: Collection<ParameterNode<PortalCommandActor, Any>> get() = command.parameters().values
        val flags get() = parameters.filter { it.isFlag || it.isSwitch }

        fun flag(word: String) = flags.firstOrNull { "--${it.flagNameOrSwitch()}".equals(word, true) || (it.shorthand() != null && word == "-${it.shorthand()}") }

        /** Positional arguments typed before the cursor. */
        fun positionals(): Int {
            var positional = 0
            var index = start
            while (index < words.size) {
                val flag = flag(words[index++])
                if (flag == null) positional++ else if (flag.isFlag) index++ // a flag's value follows it
            }
            return positional
        }

        companion object {
            fun of(input: String): Typed? {
                val words = tokens(input)
                // A space inside an open quote is part of the word being typed.
                val between = input.endsWith(' ') && input.count { it == '"' } % 2 == 0
                val current = if (between) "" else words.lastOrNull().orEmpty()
                val typed = if (between) words else words.dropLast(1)
                val (command, path) = PluginPortalBase.lamp.registry().commands()
                    .map { it to it.literalPath() }
                    .filter { (_, path) -> path.size <= typed.size && path.indices.all { typed[it].equals(path[it], true) } }
                    .maxByOrNull { (_, path) -> path.size } ?: return null
                return Typed(command, typed, current, path.size)
            }
        }
    }

    /** Values for the flag just typed, such as `--from `; null when the cursor is not on a flag value. */
    private fun flagValueSuggestions(actor: PortalCommandActor, input: String, typed: Typed): List<String>? {
        if (typed.words.size <= typed.start) return null
        val flag = typed.flag(typed.words.last())?.takeIf { it.isFlag } ?: return null
        val context = ExecutionContext.createMutable(typed.command, actor, StringStream.create(input))
        return flag.complete(context).toList().typedPrefix(typed)
    }

    /** Values for the positional argument under the cursor, such as a plugin name. */
    private fun argumentSuggestions(actor: PortalCommandActor, input: String, typed: Typed): List<String> {
        if (typed.current.startsWith('-')) return emptyList()
        val parameter = typed.parameters.filter { !it.isFlag && !it.isSwitch }.getOrNull(typed.positionals()) ?: return emptyList()
        val context = ExecutionContext.createMutable(typed.command, actor, StringStream.create(input))
        return parameter.complete(context).toList().typedPrefix(typed)
    }

    private fun flagSuggestions(typed: Typed): List<String> {
        val flags = typed.flags
        val current = typed.current
        if (flags.isEmpty() || !(current.isEmpty() || current.startsWith('-'))) return emptyList()

        val required = typed.parameters.count { !it.isFlag && !it.isSwitch && !it.isOptional }
        if (typed.positionals() < required) return emptyList()

        val used = typed.words.map { it.lowercase() }.toSet()
        return flags.map { "--${it.flagNameOrSwitch()}" }
            .filter { it.lowercase() !in used && it.startsWith(current, ignoreCase = true) }
    }

    /** The command words without argument placeholders: "pp install <name>" -> [pp, install]. */
    private fun ExecutableCommand<*>.literalPath(): List<String> =
        path().split(' ').takeWhile { !it.startsWith('<') && !it.startsWith('[') }

    private fun ParameterNode<*, *>.flagNameOrSwitch(): String = (if (isFlag) flagName() else switchName()) ?: name()

    /** Splits command input into words, keeping "quoted words" together. */
    private fun tokens(input: String): List<String> = Regex(""""[^"]*"?|\S+""").findAll(input).map { it.value }.toList()

    fun requested(actor: PortalCommandActor, server: String?, servers: String?, task: (String) -> Unit): Boolean {
        if (server == null && servers == null) return false
        if (!actor.hasPermission("pluginportal.network")) actor.audience.sendFailure("You do not have permission to target other servers.")
        else if (server != null && servers != null) actor.audience.sendFailure("Use --server or --servers, not both.")
        else work(actor) { task(server ?: servers!!) }
        return true
    }

    /** The typed keyword for every linked, non-revoked node. There is no implicit all. */
    const val ALL = "all"

    fun isAll(selection: String) = selection.trim().equals(ALL, ignoreCase = true)

    /**
     * Linked nodes named by [selection]: `all`, or names, UUIDs, or this proxy's velocity.toml names for linked nodes.
     * A velocity.toml entry that never linked itself is refused; the proxy cannot link it.
     */
    fun resolve(selection: String, source: TargetSource = targets): List<JsonObject> {
        notController(source)?.let { throw IllegalStateException(it) }
        val names = selection.split(',').map(String::trim)
        val network = NetworkTargets(source.state(), source.nodeId, source.backends)
        if (names.any { it.equals(ALL, true) }) {
            require(names.size == 1) { "Use all on its own: --servers all." }
            return network.nodes.take(100).ifEmpty { throw IllegalArgumentException("No servers are linked. Use /pp servers.") }
        }
        require(names.isNotEmpty() && names.size <= 100 && names.all { it.isNotEmpty() }) { "Select 1 to 100 server names or UUIDs, separated by commas." }
        return network.select(names)
    }

    /** Why this node cannot target other servers, or null when it can. */
    private fun notController(source: TargetSource): String? {
        val self = if (source.commandName == "ppv") "proxy" else "server"
        return when {
            source.nodeId == null -> "This $self isn't linked. Run /${source.commandName} link in this console."
            source.role != "controller" -> "This $self is linked as a server, not a controller. Run targeted commands on a linked proxy."
            else -> null
        }
    }

    /**
     * `--server` and `--servers` values: linked servers, then velocity.toml entries that are not linked.
     * After `a,` the remaining names follow the comma. Reads only cached state, so it never waits.
     */
    fun suggestions(input: String, source: TargetSource = targets): List<String> {
        if (source.nodeId == null) return listOf(completionHint("link this ${if (source.commandName == "ppv") "proxy" else "server"} first: /${source.commandName} link"))
        if (source.role != "controller") return listOf(completionHint("only a linked proxy can target servers"))
        val state = source.cachedState() ?: return emptyList()
        val argument = completingTarget(input)?.trim('"') ?: ""
        val prefix = if (',' in argument) argument.substringBeforeLast(',') + "," else ""
        val chosen = prefix.split(',').map { it.lowercase() }
        val names = NetworkTargets(state, source.nodeId, source.backends).completionNames()
            .filter { ',' !in it && '"' !in it && it.lowercase() !in chosen && !it.equals(ALL, true) }
            .map { prefix + it }
        // `all` stands alone, so it is offered only as the first value.
        return if (prefix.isEmpty()) listOf(ALL) + names else names
    }

    fun refresh(actor: PortalCommandActor, selection: String) {
        submit(actor, resolve(selection), NetworkClient.jsonObject("kind" to "inventory"))
    }

    fun install(actor: PortalCommandActor, selection: String, name: String, platform: MarketplacePlatform?, byId: Boolean, exact: Boolean, version: String?, channel: String?, ignoreMinecraftVersion: Boolean = false) {
        val (targets, changesOff) = writable(selection, resolve(selection))
        MarketplacePluginCache.handlePluginSearchFeedback(actor.audience, name, platform, byId,
            ifSingle = { plugin -> work(actor) {
                val source = platform?.let { plugin.platform(it) } ?: plugin.platforms.bestDownloadable
                    ?: error("No enabled marketplace offers ${plugin.name}. Check DownloadPlatforms.Disabled in config.yml.")
                submit(actor, targets, action("install", source.platform.name, source.platformId, version, channel).apply {
                    if (ignoreMinecraftVersion) addProperty("ignoreMinecraftVersion", true)
                }, changesOff)
            } },
            ifMore = { actor.audience.sendFailure("More than one plugin matches '$name'. Use its marketplace project ID with --from and --byId.") },
            ifFuzzy = { found -> actor.audience.sendFailure("No plugin is named '$name'. Did you mean: ${found.take(3).joinToString(", ") { it.name }}?") },
            exact = exact,
            // The targets, not this proxy, decide which builds fit; each one's resolve refuses what it cannot load.
            server = null)
    }

    fun change(actor: PortalCommandActor, selection: String, kind: String, name: String, byId: Boolean, version: String? = null, channel: String? = null,
               ignoreMinecraftVersion: Boolean = false, ignoreServerType: Boolean = false) {
        val all = isAll(selection)
        val matched = resolve(selection).mapNotNull { node ->
            val plugins = node.getAsJsonObject("inventory")?.getAsJsonArray("plugins")?.map { it.asJsonObject }
                ?: if (all) return@mapNotNull null else error("No inventory is available for ${node.get("name").asString}. Wait for it to connect.")
            val matches = plugins.filter { plugin -> plugin.get("id") != null &&
                (if (byId) plugin.get("id").asString == name else plugin.get("name").asString.equals(name, true)) }
            // With all, servers without the plugin are left out; named servers must have it.
            if (all && matches.isEmpty()) return@mapNotNull null
            require(matches.size == 1) { "Select one tracked plugin on ${node.get("name").asString}. Use /pp list --servers <name> to check its name or ID." }
            node to matches.single().let { it.get("platform").asString to it.get("id").asString }
        }
        require(matched.isNotEmpty()) { "No linked server has a tracked plugin named $name. Use /pp list --servers all to check." }
        val identities = matched.map { it.second }.distinct()
        require(identities.size == 1) { "The plugin uses different marketplace listings on these servers. Select servers with the same listing together." }
        val (targets, changesOff) = writable(selection, matched.map { it.first })
        submit(actor, targets, action(kind, identities.single().first, identities.single().second, version, channel).apply {
            if (ignoreMinecraftVersion) addProperty("ignoreMinecraftVersion", true)
            if (ignoreServerType) addProperty("ignoreServerType", true)
        }, changesOff)
    }

    /**
     * With all, a plugin change goes only to servers whose console allowed plugin changes; the API refuses the
     * whole operation if any target has not. Returns those targets and the names left out.
     */
    private fun writable(selection: String, nodes: List<JsonObject>): Pair<List<JsonObject>, List<String>> {
        if (!isAll(selection)) return nodes to emptyList()
        val (allowed, off) = nodes.partition { it.getAsJsonObject("inventory")?.get("remoteControl")?.asBoolean == true }
        require(allowed.isNotEmpty()) { "Plugin changes are off on every selected server. Run /pp control enable in each server's console." }
        return allowed to off.map { it.get("name").asString }
    }

    fun list(actor: PortalCommandActor, selection: String, page: Int?, full: Boolean, untracked: Boolean) {
        require(page == null || page >= 1) { "Page must be at least 1." }
        require(page == null || !full) { "Use --page or --full, not both." }
        val all = isAll(selection)
        // With all, a server that has not reported its plugins yet is left out.
        val nodes = resolve(selection).filter { !all || it.getAsJsonObject("inventory")?.has("plugins") == true }
        nodes.forEach { node -> requireNotNull(node.getAsJsonObject("inventory")?.getAsJsonArray("plugins")) { "No inventory is available for ${node.get("name").asString}." } }
        NetworkOverview(nodes, untracked).send(actor, page, full,
            "/pp list --servers ${if (all) ALL else nodes.joinToString(",") { it.get("id").asString }}" + if (untracked) " --untracked" else "")
    }

    private fun action(kind: String, platform: String, id: String, version: String?, channel: String?) = NetworkClient.jsonObject("kind" to kind, "platform" to platform, "id" to id).apply {
        version?.let { addProperty("version", it) }; channel?.let { addProperty("channel", it) }
    }
    private fun submit(actor: PortalCommandActor, nodes: List<JsonObject>, action: JsonObject, changesOff: List<String> = emptyList()) {
        val operation = targets.submit(nodes.map { it.get("id").asString }, action)
        val id = operation.get("id").asString
        var message: Component = Component.empty().append(textPrimary("Operation submitted").bold())
            .append(Component.newline()).append(textSecondary(nodes.joinToString(", ") { it.get("name").asString }))
        if (changesOff.isNotEmpty()) message = message.append(Component.newline())
            .append(textSecondary("Skipped (plugin changes off): ${changesOff.joinToString(", ")}"))
        actor.audience.sendMessage(message
            .append(Component.newline()).append(textPrimary("[Results]").clickEvent(ClickEvent.runCommand("/pp history $id")))
            .append(Component.newline()).append(textSecondary("Results follow here. Offline servers are skipped."))
            .boxed())
        ResultWatch(actor, id, targets).start()
    }
    private fun work(actor: PortalCommandActor, task: () -> Unit) {
        PortalApplication.runtime.executor.execute {
            try { task() }
            catch (failure: Exception) {
                // check/require failures and refused requests are the user's answer; anything else is a fault worth a log line.
                if (failure !is IllegalStateException && failure !is IllegalArgumentException) PortalApplication.runtime.logger.log(java.util.logging.Level.WARNING, "Network command failed: ${failure.logText()}", failure)
                actor.audience.sendFailure(failure.message ?: "Server request failed")
            }
        }
    }
}

class ServerTargetSuggestionProvider : SuggestionProvider<PortalCommandActor> {
    override fun getSuggestions(context: ExecutionContext<PortalCommandActor>): Collection<String> =
        if (!context.actor().hasPermission("pluginportal.network")) emptyList() else ServerTargets.suggestions(context.input().source())
}
