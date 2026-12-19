package org.spongepowered.api

import java.nio.file.Path

interface Server
fun interface Game { fun gameDirectory(): Path }
fun interface Platform { fun minecraftVersion(): MinecraftVersion }
fun interface MinecraftVersion { fun name(): String }

// Only the API signatures used by the Java bootstrap. The real Sponge API requires Java 25.
object Sponge {
    lateinit var directory: Path
    @JvmStatic fun game() = Game { directory }
    @JvmStatic fun platform() = Platform { MinecraftVersion { "1.21.4" } }
}
