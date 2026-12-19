package gg.flyte.pluginportal.common.types

import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform

/** The install options a user chose, or the API override Plugin Portal offers after a refusal. */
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
