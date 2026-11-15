package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component

object SharedComponents {

    val DISCORD_COMPONENT: Component = link("Discord", "Join the Plugin Portal Discord for support.", "https://flyte.gg/discord")

    /** "✔ Installed LuckPerms 5.4.150 from Modrinth." and, when it applies, the restart note. */
    fun Audience.sendInstalled(pluginName: String, version: String, platform: MarketplacePlatform, restart: Boolean = true) =
        send(Status.SUCCESS, line(body("Installed "), value(pluginName), body(" "), value(version), body(" from ${platform.displayName}.")),
            *listOfNotNull(restartNote("load it").takeIf { restart }).toTypedArray())

    /** "✔ Updated ViaVersion 5.0.0 → 5.2.1 from Modrinth." and, when it applies, the restart note. */
    fun Audience.sendUpdated(pluginName: String, previousVersion: String, installedVersion: String, platform: MarketplacePlatform, restart: Boolean = true) =
        send(Status.SUCCESS, line(body("Updated "), value(pluginName), body(" "), versionChange(previousVersion, installedVersion),
            body(" from ${platform.displayName}.")), *listOfNotNull(restartNote("apply it").takeIf { restart }).toTypedArray())
}
