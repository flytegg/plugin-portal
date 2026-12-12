package gg.flyte.pluginportal.common.commands.lamp

import gg.flyte.pluginportal.common.commands.lamp.LampExceptionHandler.PortalCommandException
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform

/**
 * `--from` and `--channel`, merged with the positional marketplace and channel that 3.x commands
 * and tutorials still use (`/pp install X MODRINTH beta`). Completion only offers the flags.
 */
object MarketplaceArguments {
    fun marketplace(positional: MarketplacePlatform?, from: MarketplacePlatform?): MarketplacePlatform? {
        if (positional != null && from != null && positional != from) throw PortalCommandException(
            "You chose two marketplaces: ${positional.commandName} and --from ${from.commandName}. Use only --from <marketplace>."
        )
        return from ?: positional
    }

    fun channel(positional: String?, flag: String?): String? {
        val legacy = positional?.takeIf { it.isNotBlank() }
        val chosen = flag?.takeIf { it.isNotBlank() }
        if (legacy != null && chosen != null && !legacy.equals(chosen, ignoreCase = true)) throw PortalCommandException(
            "You chose two channels: ${legacy.lowercase()} and --channel ${chosen.lowercase()}. Use only --channel <channel>."
        )
        return chosen ?: legacy
    }
}

/** `--from <marketplace>` for chat commands; empty without a marketplace. */
fun MarketplacePlatform?.fromArgument(): String = this?.let { " --from ${it.commandName}" } ?: ""

/** `--channel <channel>` for chat commands; empty without a channel. */
fun String?.channelArgument(): String = this?.takeIf { it.isNotBlank() }?.lowercase()
    ?.let { " --channel " + if (it.any(Char::isWhitespace) || '"' in it) "\"" + it.replace("\"", "\\\"") + "\"" else it } ?: ""
