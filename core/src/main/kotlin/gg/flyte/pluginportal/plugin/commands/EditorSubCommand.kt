package gg.flyte.pluginportal.plugin.commands

import gg.flyte.pluginportal.plugin.commands.lamp.RequiresAuth

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.MCServerMetadata
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.util.delay
import gg.flyte.pluginportal.plugin.PortalApplication
import gg.flyte.pluginportal.plugin.websocket.TypedSocketManager
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.Switch
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission

@Command("pp", "pluginportal", "ppm")
class EditorSubCommand {

//    @Subcommand("connect")
//    @CommandPermission("pluginportal.manage.editor")
//    fun connectCommand(audience: Audience, @Switch("isConsole") isConsole: Boolean = false) {
//        val sendRawLink = isConsole || audience.isConsole()
//        val metadata = serverMetadata()
//
//        delay(1, true) {
//            val code = API.createDeviceCode() ?: return@delay audience.sendFailure("Failed to create device login code.")
//            val link = code.verification_uri_complete
//
//            val linkComponent = text(if (sendRawLink) link else "[Approve Server]")
//                .colorPrimary()
//                .bold()
//                .clickEvent(ClickEvent.openUrl(link))
//
//            audience.sendMessage(
//                status(Status.INFO, "Approve this server with Discord: ")
//                    .append(linkComponent)
//                    .append(Component.newline())
//                    .appendSecondary("Code: ${code.user_code}")
//                    .boxed()
//            )
//
//            val deadline = System.currentTimeMillis() + (code.expires_in * 1000L)
//            while (System.currentTimeMillis() < deadline) {
//                Thread.sleep((code.interval.coerceAtLeast(2)) * 1000L)
//                val token = API.pollDeviceToken(code.device_code) ?: continue
//                val registered = API.registerServer(metadata, token.access_token)
//                    ?: return@delay audience.sendFailure("Server approval succeeded, but registration failed.")
//
//                Config.setApiKey(registered.apiKey)
//                API.enableAuthenticatedClient(registered.apiKey)
//                PortalApplication.runtime.markAuthenticated()
//                TypedSocketManager.stop()
//                TypedSocketManager.start(registered.apiKey, "server", "https://pluginportal.link/rooms/${registered.serverId}")
//                audience.sendSuccess("Server connected permanently.")
//                return@delay
//            }
//
//            audience.sendFailure("Device login code expired. Run /pp connect again.")
//        }
//    }

////    @Subcommand("connect temp")
//    @CommandPermission("pluginportal.manage.editor")
//    fun temporaryConnectCommand(audience: Audience, @Switch("isConsole") isConsole: Boolean = false) {
//        startTemporaryEditor(audience, isConsole)
//    }

    @RequiresAuth
    @Subcommand("editor")
    @CommandPermission("pluginportal.manage.editor")
    fun editorCommand(
        audience: Audience, @Switch("isConsole") isConsole: Boolean = false
    ) {
        startTemporaryEditor(audience, isConsole)
    }

    private fun startTemporaryEditor(audience: Audience, isConsole: Boolean) {
        val sendRawLink = isConsole || audience.isConsole()

        val link = API.createTemporaryServerLink(serverMetadata()) ?: return audience.sendFailure("Can't open the editor: the dashboard did not create a link.")

        val editorURL = link.url

        TypedSocketManager.stop()

        if (!TypedSocketManager.isConnected()) {
            try {
                TypedSocketManager.start(link.pluginToken, link.code, editorURL)
            } catch (e: Exception) {
                audience.sendFailure("Can't open the editor: ${e.message ?: e::class.simpleName}.")
                return
            }
        }

        audience.sendEditorLink("The editor is ready.", editorURL, sendRawLink)
    }

    private fun serverMetadata(): MCServerMetadata {
        return MCServerMetadata(
            name = gg.flyte.pluginportal.common.PluginPortalBase.plugin.server.name,
            serverVersion = gg.flyte.pluginportal.common.PluginPortalBase.plugin.server.version,
            minecraftVersion = gg.flyte.pluginportal.common.PluginPortalBase.plugin.server.minecraftVersion,
            pluginVersion = gg.flyte.pluginportal.common.PluginPortalBase.plugin.description.version
        )
    }

    @RequiresAuth
    @Subcommand("editor status")
    @CommandPermission("pluginportal.manage.editor")
    fun editorStatusCommand(audience: Audience) {
        if (!TypedSocketManager.hasConnectedBefore()) {
            return audience.sendInfo("No editor session yet. Run /pp editor to start one.")
        }

        val isConnected = TypedSocketManager.isConnected()
        val connectionStatus = if (isConnected) "Connected" else "Disconnected"
        val result = mutableListOf<Component>(line(title("Editor"), body(" "), value(connectionStatus),
            *listOfNotNull(TypedSocketManager.getRoomCode()?.takeIf { isConnected }?.let { meta("  room $it") }).toTypedArray()))

        if (isConnected) {
            val duration = TypedSocketManager.getConnectionDuration()
            result += line(body("Connected for "), value("${duration / 60000} min ${(duration % 60000) / 1000} s"))
            val minutesSinceActivity = TypedSocketManager.getTimeSinceLastActivity() / 60000
            result += line(body("Last activity "), value("$minutesSinceActivity min ago"))
            val timeUntilTimeout = 30 - minutesSinceActivity
            if (timeUntilTimeout in 1..10) result += audience.status(Status.WARNING, "The session times out in $timeUntilTimeout min without activity.")
            val connectedUsers = TypedSocketManager.getConnectedUsers()
            if (connectedUsers.isNotEmpty()) result += line(body("Users "), value(connectedUsers.joinToString(", ")))
        }

        audience.sendMessage(lines(result))
    }

    @RequiresAuth
    @Subcommand("editor stop")
    @CommandPermission("pluginportal.manage.editor")
    fun editorStopCommand(audience: Audience) {
        if (!TypedSocketManager.hasConnectedBefore()) {
            return audience.sendInfo("No editor session is running.")
        }

        TypedSocketManager.stop()
        audience.sendSuccess("Stopped the editor session.")
    }

    @RequiresAuth
    @Subcommand("editor reconnect")
    @CommandPermission("pluginportal.manage.editor")
    fun editorReconnectCommand(audience: Audience) {
        if (!TypedSocketManager.hasConnectedBefore()) {
            return audience.sendFailure("Can't reconnect: there is no earlier editor session. Run /pp editor to start one.")
        }

        if (TypedSocketManager.isConnected()) {
            return audience.sendInfo("The editor is already connected.")
        }

        try {
            TypedSocketManager.reconnect()
            audience.sendInfo("Reconnecting to the editor session…")
        } catch (e: Exception) {
            audience.sendFailure("Can't reconnect to the editor: ${e.message}.")
        }
    }

    @RequiresAuth
    @Subcommand("editor url")
    @CommandPermission("pluginportal.manage.editor")
    fun editorURLCommand(audience: Audience, @Switch("isConsole") isConsole: Boolean = false) {
        val currentURL = TypedSocketManager.getCurrentURL() ?: return audience.sendFailure("No editor session is running. Run /pp editor to start one.")
        val sendRawLink = isConsole || audience.isConsole() // TODO: Dupe from setup command

        audience.sendEditorLink("The editor session is running.", currentURL, sendRawLink)
    }

    /** Players get an "Open editor" link; the console gets the URL to copy. */
    private fun Audience.sendEditorLink(message: String, url: String, raw: Boolean) =
        send(Status.SUCCESS, line(body("$message "), if (raw) text(url, NamedTextColor.AQUA) else link("Open editor", "Open the editor in your browser.", url)))
}
