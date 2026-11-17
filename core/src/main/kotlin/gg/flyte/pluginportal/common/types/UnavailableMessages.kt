package gg.flyte.pluginportal.common.types

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.types.enums.ServerType

/** The install options a user chose, or the one Plugin Portal offers after a refusal. */
data class InstallChoice(
    val channel: String? = null,
    val versionNumber: String? = null,
    val ignoreServerType: Boolean = false,
    val ignoreMinecraftVersion: Boolean = false,
) {
    /** Keep what the user already asked for and add the offered option. */
    operator fun plus(offer: InstallChoice) = InstallChoice(
        channel = offer.channel ?: channel,
        versionNumber = offer.versionNumber ?: versionNumber,
        ignoreServerType = ignoreServerType || offer.ignoreServerType,
        ignoreMinecraftVersion = ignoreMinecraftVersion || offer.ignoreMinecraftVersion,
    )

    /** The exact command, usable in chat and, without the slash, in the console. */
    fun installCommand(platformId: String, marketplace: MarketplacePlatform): String = buildString {
        append("/pp install ").append(quote(platformId)).append(" --from ").append(marketplace.commandName)
        channel?.let { append(" --channel ").append(quote(it.lowercase())) }
        append(" --byId")
        versionNumber?.let { append(" --version ").append(quote(it)) }
        if (ignoreServerType) append(" --ignoreServerType")
        if (ignoreMinecraftVersion) append(" --ignoreMinecraftVersion")
    }

    val lead: String get() = if (ignoreServerType || ignoreMinecraftVersion) "To install it anyway, run: " else "To install it, run: "

    /**
     * Network and editor installs return text only, and a proxy and the dashboard show the same text.
     * It names the flag for a proxy and the choice for the dashboard, or the console command.
     * Remote updates take --ignoreServerType; remote installs do not.
     */
    fun networkHint(platformId: String, marketplace: MarketplacePlatform, update: Boolean = false): String = when {
        ignoreServerType && update -> "To update it anyway, add --ignoreServerType to the update command. It may not load."
        ignoreServerType -> "To install it anyway, run ${installCommand(platformId, marketplace).removePrefix("/")} in that server's console."
        ignoreMinecraftVersion -> "Retry with --ignoreMinecraftVersion to install it anyway. In the dashboard, pick a version and select Install anyway."
        else -> "Choose the $channel channel to install it."
    }

    private fun quote(value: String) =
        if (value.isNotEmpty() && value.none { it.isWhitespace() || it == '"' || it == '\\' }) value
        else "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/** The explicit alternative for this refusal, or null when nothing would install safely. */
val Unavailable.choice: InstallChoice?
    get() = when (this) {
        is Unavailable.Prerelease -> InstallChoice(channel = version.releaseChannel)
        is Unavailable.OtherServerType -> InstallChoice(ignoreServerType = true)
        is Unavailable.OtherMinecraftVersions -> InstallChoice(ignoreMinecraftVersion = true)
        else -> null
    }

/**
 * Said after an install or update that skipped the Minecraft check, when the build does not list this
 * server's version. Null when it does or when the build lists no Minecraft versions.
 */
fun Version.minecraftMismatchWarning(pluginName: String, minecraftVersion: String?): String? {
    val listed = supportedMinecraftVersions.takeIf { it.isNotEmpty() } ?: return null
    if (minecraftVersion == null || explicitlySupportsMinecraftVersion(minecraftVersion)) return null
    return "$pluginName $versionNumber lists Minecraft ${listed.sortedWith(minecraftVersionOrder).summary()}, not $minecraftVersion. It may not load; check the console after a restart."
}

/** Said after an install or update without a channel picks a prerelease because no stable build fits. */
fun Version.prereleaseNotice(pluginName: String): String? {
    val channel = releaseChannel?.lowercase()?.takeUnless { isStable } ?: return null
    val article = if (channel.first() in "aeiou") "an" else "a"
    return "Installed $pluginName $versionNumber. This plugin has no stable release for your server, so this is $article $channel."
}

/** One or two short sentences. Proxies have no Minecraft version, so [minecraftVersion] is null there. */
fun Unavailable.describe(pluginName: String, runtimeTypes: List<ServerType>, minecraftVersion: String?): String {
    val server = runtimeTypes.first().label
    val target = minecraftVersion?.let { "Minecraft $it on $server" } ?: server
    return when (this) {
        is Unavailable.Prerelease ->
            "No stable build of $pluginName is compatible with $target. The ${version.releaseChannel} build ${version.versionNumber} is."
        is Unavailable.OtherServerType ->
            "$pluginName has no $server build${minecraftVersion?.let { " for Minecraft $it" } ?: ""}. " +
                "Build ${version.versionNumber} is for ${version.serverTypes.labels()}, so it may not load on $server."
        is Unavailable.OtherMinecraftVersions ->
            "No build of $pluginName is compatible with $target. Its $server builds support Minecraft ${minecraftVersions.summary()}."
        is Unavailable.EmptyChannel -> "$pluginName has no builds in the $channel channel."
        is Unavailable.VersionNotFound -> "$pluginName has no version $versionNumber." +
            (suggestions.takeIf { it.isNotEmpty() }?.let { " Newest for this server: ${it.joinToString(", ")}." } ?: "")
        is Unavailable.NoServerBuild ->
            if (serverTypes.isEmpty()) "$pluginName has no downloadable builds."
            else "$pluginName has no build for $server. Its builds are for ${serverTypes.labels()}."
    }
}

private val ServerType.label: String
    get() = when (this) {
        ServerType.BUNGEECORD -> "BungeeCord"
        ServerType.NEOFORGE -> "NeoForge"
        else -> name.lowercase().replaceFirstChar { it.uppercase() }
    }

private fun Iterable<ServerType>.labels() = joinToString(", ") { it.label }
private fun Array<ServerType>.labels() = asIterable().labels()

/** Long version lists keep the newest few, which are the ones people look for. */
private fun List<String>.summary(): String =
    if (size <= 6) joinToString(", ") else takeLast(5).joinToString(", ") + " and ${size - 5} older versions"
