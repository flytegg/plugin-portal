package gg.flyte.pluginportal.common.types.enums

enum class MarketplacePlatform {
    MODRINTH,
    HANGAR,
    SPIGOTMC,
    POLYMART,
    ;

    /** The lowercase value commands take, as in `--from modrinth`. */
    val commandName: String get() = name.lowercase()

    companion object {
        fun of(name: String): MarketplacePlatform? = runCatching { valueOf(name.uppercase()) }.getOrNull()
    }
}