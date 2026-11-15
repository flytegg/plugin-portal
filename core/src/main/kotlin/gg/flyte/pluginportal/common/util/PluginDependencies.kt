package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.Status
import gg.flyte.pluginportal.common.chat.boxed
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

/** One line per missing dependency with the install command. Click fills it in; the console shows it as text. */
fun Audience.sendMissingDependencies(pluginName: String, dependencies: List<String>, commandName: String) {
    if (dependencies.isEmpty()) return
    val lines = dependencies.map { dependency ->
        val command = "/$commandName install ${if (dependency.any(Char::isWhitespace)) dependency.quotedArgument() else dependency}"
        status(Status.WARNING, "$pluginName needs $dependency. Install it: ")
            .append(textPrimary(command).suggestCommand(command).showOnHover("Click to fill in this command"))
    }
    sendMessage(lines.reduce<Component, Component> { message, line -> message.append(Component.newline()).append(line) }.boxed())
}
