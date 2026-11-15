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

    val lead: String get() = if (ignoreServerType || ignoreMinecraftVersion) "To install it anyway, run:" else "To install it, run:"

    /** The clickable label for this choice: it names what the click does. */
    val label: String get() = when {
        ignoreMinecraftVersion || ignoreServerType -> "Install anyway"
        else -> "Install the $channel build"
    }

    /** What the click does, for the hover. */
    val does: String get() = when {
        ignoreMinecraftVersion -> "Install the newest build for this server type, whatever Minecraft version it lists."
        ignoreServerType -> "Install a build made for another server type. It may not load."
        else -> "Install the newest $channel build."
    }

    /** Network and editor installs return text only; they name the dashboard choice or the console command. */
    fun networkHint(platformId: String, marketplace: MarketplacePlatform): String = when {
        ignoreServerType -> "To install it anyway, run ${installCommand(platformId, marketplace).removePrefix("/")} in that server's console."
        ignoreMinecraftVersion -> "To install it anyway, ${versionNumber?.let { "choose version $it and " } ?: ""}select Install anyway."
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

/** The hover for the offered choice: for other Minecraft versions, which ones the builds list. */
fun Unavailable.choiceHover(minecraftVersion: String?): String? = when (this) {
    is Unavailable.OtherMinecraftVersions ->
        "Builds list Minecraft ${minecraftVersions.summary()}; it may still work${minecraftVersion?.let { " on $it" } ?: ""}."
    else -> choice?.does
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
    return "$pluginName $versionNumber is $article $channel build. It has no stable release for your server."
}

/** "Can't install X: why." Proxies have no Minecraft version, so [minecraftVersion] is null there. */
fun Unavailable.describe(pluginName: String, runtimeTypes: List<ServerType>, minecraftVersion: String?): String =
    "Can't install $pluginName: ${reason(runtimeTypes, minecraftVersion)}."

/** Why no build fits, as a clause that follows "Can't install X:" or "Skipped X:". No final full stop. */
fun Unavailable.reason(runtimeTypes: List<ServerType>, minecraftVersion: String?): String {
    val server = runtimeTypes.first().label
    val target = minecraftVersion?.let { "Minecraft $it on $server" } ?: server
    return when (this) {
        is Unavailable.Prerelease ->
            "no stable build supports $target. The ${version.releaseChannel} build ${version.versionNumber} does"
        is Unavailable.OtherServerType ->
            "no $server build${minecraftVersion?.let { " for Minecraft $it" } ?: ""}. " +
                "Build ${version.versionNumber} is for ${version.serverTypes.labels()}, so it may not load on $server"
        is Unavailable.OtherMinecraftVersions ->
            "its $server builds list Minecraft ${minecraftVersions.summary()}${minecraftVersion?.let { ", not $it" } ?: ""}"
        is Unavailable.EmptyChannel -> "no builds in the $channel channel"
        is Unavailable.VersionNotFound -> "there is no version $versionNumber"
        is Unavailable.NoServerBuild ->
            if (serverTypes.isEmpty()) "no downloadable builds"
            else "no build for $server. Its builds are for ${serverTypes.labels()}"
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
