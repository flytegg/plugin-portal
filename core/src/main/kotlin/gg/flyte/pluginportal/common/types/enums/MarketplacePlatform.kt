package gg.flyte.pluginportal.common.types.enums

enum class MarketplacePlatform(
    /** The name as people write it, for hover text. */
    val displayName: String,
) {
    MODRINTH("Modrinth"),
    HANGAR("Hangar"),
    SPIGOTMC("SpigotMC"),
    POLYMART("Voxel Shop"),
    ORE("Ore"),
    ;

    /** The lowercase value commands take, as in `--from modrinth`. */
    val commandName: String get() = name.lowercase()

    companion object {
        fun of(name: String): MarketplacePlatform? = runCatching { valueOf(name.uppercase()) }.getOrNull()
    }
}