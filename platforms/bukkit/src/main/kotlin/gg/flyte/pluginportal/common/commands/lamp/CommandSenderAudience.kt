@file:Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")

package gg.flyte.pluginportal.common.commands.lamp

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/**
 * Sends through the server's own Adventure when it has one (Paper, Folia), which may be
 * Adventure 4 or 5. On Spigot, players get chat JSON (see SpigotChat) and the console plain text.
 */
class CommandSenderAudience(private val sender: CommandSender) : Audience {
    private val nativeSendMessage = sender.javaClass.methods.firstOrNull { method ->
        method.name == "sendMessage" &&
            method.parameterTypes.size == 1 &&
            method.parameterTypes[0].name == Component::class.java.name
    }
    private val pointers = Pointers.builder()
        .withStatic(Identity.NAME, if (sender is Player) sender.name else "CONSOLE")
        .apply {
            if (sender is Player) withStatic(Identity.UUID, sender.uniqueId)
        }
        .build()

    override fun pointers(): Pointers = pointers

    override fun sendMessage(message: Component) {
        // A failed native send still runs on an Adventure server. Only Spigot needs tellraw.
        val delivered = runCatching {
            when {
                nativeSendMessage != null -> nativeSendMessage.invoke(sender, message)
                sender is Player -> SpigotChat.send(sender, message)
                else -> return sendPlain(message)
            }
        }
        if (delivered.isFailure) sendPlain(message)
    }

    private fun sendPlain(message: Component) {
        runCatching { sender.sendMessage(PlainTextComponentSerializer.plainText().serialize(message)) }
    }
}
