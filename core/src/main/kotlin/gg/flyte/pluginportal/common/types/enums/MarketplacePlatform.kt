package gg.flyte.pluginportal.common.types.enums

enum class MarketplacePlatform(
    /** The name people see in chat, as the marketplace writes it. */
    val displayName: String,
) {
    MODRINTH("Modrinth"),
    HANGAR("Hangar"),
    SPIGOTMC("SpigotMC"),
    POLYMART("Polymart"),
    ;

    /** The lowercase value commands take, as in `--from modrinth`. */
    val commandName: String get() = name.lowercase()

    companion object {
        fun of(name: String): MarketplacePlatform? = runCatching { valueOf(name.uppercase()) }.getOrNull()
    }
}