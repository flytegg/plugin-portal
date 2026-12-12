package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.Status
import gg.flyte.pluginportal.common.chat.boxed
import gg.flyte.pluginportal.common.chat.isConsole
import gg.flyte.pluginportal.common.commands.lamp.fromArgument
import gg.flyte.pluginportal.common.types.VersionDependency
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import net.kyori.adventure.text.JoinConfiguration
import gg.flyte.pluginportal.common.chat.quotedArgument
import gg.flyte.pluginportal.common.chat.showOnHover
import gg.flyte.pluginportal.common.chat.status
import gg.flyte.pluginportal.common.chat.suggestCommand
import gg.flyte.pluginportal.common.chat.textPrimary
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import gg.flyte.pluginportal.common.types.enums.ServerPlatform
import gg.flyte.pluginportal.common.types.enums.ServerType
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import java.io.File

/**
 * Required dependencies from the descriptor this server reads: velocity-plugin.json on Velocity,
 * paper-plugin.yml on Paper and Folia when the JAR has one, otherwise plugin.yml `depend`.
 * Optional dependencies (softdepend, `required: false`, `optional: true`) are left out.
 */
fun requiredDependencies(descriptors: Map<String, Map<String, Any>>, serverTypes: List<ServerType>): List<String> {
    if (ServerType.SPONGE in serverTypes) {
        return (descriptors[SPONGE_DESCRIPTOR]?.get("dependencies") as? List<*>).orEmpty()
            .mapNotNull { it as? Map<*, *> }
            .filter { it["optional"] != true }
            .mapNotNull { it["id"]?.toString() }
            .filter { it.lowercase() !in SPONGE_PLATFORM_IDS }
    }
    if (ServerType.VELOCITY in serverTypes) {
        return (descriptors["velocity-plugin.json"]?.get("dependencies") as? List<*>).orEmpty()
            .mapNotNull { it as? Map<*, *> }
            .filter { it["optional"] != true }
            .mapNotNull { it["id"]?.toString() }
    }
    val paperServer = serverTypes.firstOrNull()?.platform.let { it == ServerPlatform.PAPER || it == ServerPlatform.FOLIA }
    val paperDescriptor = descriptors["paper-plugin.yml"]
    if (paperDescriptor != null && (paperServer || descriptors["plugin.yml"] == null)) {
        return when (val dependencies = paperDescriptor["dependencies"]) {
            // 1.20.5+: dependencies.{bootstrap,server}.<name>.required, true by default.
            is Map<*, *> -> listOf("bootstrap", "server").flatMap { section ->
                (dependencies[section] as? Map<*, *>).orEmpty().mapNotNull { (name, options) ->
                    name?.toString()?.takeIf { (options as? Map<*, *>)?.get("required") != false }
                }
            }
            // Earlier Paper versions: a list of { name, required }.
            is List<*> -> dependencies.mapNotNull { it as? Map<*, *> }
                .filter { it["required"] != false }
                .mapNotNull { it["name"]?.toString() }
            else -> emptyList()
        }.distinct()
    }
    return names(descriptors["plugin.yml"]?.get("depend"))
}

/** Ids Sponge itself provides; plugins name them as dependencies but nothing installs them. */
private val SPONGE_PLATFORM_IDS = setOf("minecraft", "sponge", "spongeapi", "spongevanilla", "spongeforge", "spongeneo", "forge", "neoforge", "java")

/** Lowercase names a JAR satisfies dependencies with: its name or id and anything it `provides`. */
fun providedNames(descriptors: Map<String, Map<String, Any>>): Set<String> =
    descriptors.values.flatMap { descriptor ->
        listOfNotNull(descriptor["name"], descriptor["id"]).map(Any::toString) + names(descriptor["provides"])
    }.map(String::lowercase).toSet()

private fun names(value: Any?): List<String> = when (value) {
    is List<*> -> value.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
    is String -> listOf(value).filter(String::isNotBlank)
    else -> emptyList()
}

/** Required dependencies of [jar] that no loaded plugin and no JAR in the plugin or update folder provides. */
fun PortalRuntime.missingDependencies(jar: File): List<String> {
    val required = requiredDependencies(jar.getPluginDescriptors(), serverTypes)
    if (required.isEmpty()) return emptyList()
    val installed = server.plugins.map { it.name.lowercase() }.toSet() +
        listOf(installDirectory, updateDirectory).distinct().flatMap { directory ->
            directory.listFiles { file -> file.isFile && file.extension.equals("jar", ignoreCase = true) }.orEmpty()
                .flatMap { providedNames(it.getPluginDescriptors()) }
        }
    return required.filter { it.lowercase() !in installed }
}

/** Names compare without case or punctuation: `luckperms`, `LuckPerms` and `Luck-Perms` are one plugin. */
private fun nameKey(name: String) = name.lowercase().filter(Char::isLetterOrDigit)

/**
 * The marketplace project for a dependency the JAR names, when the version lists it.
 * Only an exact name or slug match counts; a guess could install the wrong plugin.
 */
fun List<VersionDependency>.projectFor(dependency: String): VersionDependency? {
    val key = nameKey(dependency)
    return firstOrNull { nameKey(it.name) == key || it.slug?.let(::nameKey) == key }
}

/** What to show for one missing dependency: the exact install when the marketplace names the project, else a search. */
data class DependencyHint(val name: String, val label: String, val command: String, val install: Boolean)

/** Without [marketplace], a known project's ID is a v4 ref (`prj_…`) that install takes on its own. */
fun dependencyHint(dependency: String, known: List<VersionDependency>, marketplace: MarketplacePlatform?, commandName: String): DependencyHint {
    val project = known.projectFor(dependency)
    fun argument(value: String) = if (value.any(Char::isWhitespace)) value.quotedArgument() else value
    if (project == null) return DependencyHint(dependency, "/$commandName search ${argument(dependency)}", "/$commandName search ${argument(dependency)}", install = false)
    val from = marketplace?.fromArgument().orEmpty()
    return DependencyHint(project.name, "/$commandName install ${argument(project.name)}$from",
        "/$commandName install ${argument(project.platformId)}$from --byId", install = true)
}

/** Dashboard and proxy results are plain text: the project and marketplace when the version lists it, else a search. */
fun networkDependencyHint(pluginName: String, dependency: String, known: List<VersionDependency>, marketplace: MarketplacePlatform?): String {
    val project = known.projectFor(dependency)
        ?: return "$pluginName needs $dependency. Search for $dependency and install it."
    return "$pluginName needs ${project.name}. Install ${project.name}" + (marketplace?.let { " from ${it.displayName}." } ?: ".")
}

/**
 * One line per missing dependency. Players see the plugin name and click to fill in the exact command;
 * the console prints the exact command, since it cannot click.
 */
fun Audience.sendMissingDependencies(
    pluginName: String,
    dependencies: List<String>,
    commandName: String,
    known: List<VersionDependency> = emptyList(),
    marketplace: MarketplacePlatform? = null,
) {
    if (dependencies.isEmpty()) return
    val console = isConsole()
    val lines = dependencies.map { dependency ->
        val hint = dependencyHint(dependency, known, marketplace, commandName)
        val shown = if (console) hint.command else hint.label
        status(Status.WARNING, "$pluginName needs ${hint.name}. ${if (hint.install) "Install it" else "Find it"}: ")
            .append(textPrimary(shown).suggestCommand(hint.command).showOnHover("Click to fill in this command"))
    }
    sendMessage(Component.join(JoinConfiguration.newlines(), lines).boxed())
}
