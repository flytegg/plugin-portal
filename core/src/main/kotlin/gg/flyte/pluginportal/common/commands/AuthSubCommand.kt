package gg.flyte.pluginportal.common.commands

import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.PluginPortalBase
import gg.flyte.pluginportal.common.chat.*
import gg.flyte.pluginportal.common.util.delay
import gg.flyte.pluginportal.common.util.HttpInfo
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import revxrsal.commands.annotation.Command
import revxrsal.commands.annotation.Named
import revxrsal.commands.annotation.Optional
import revxrsal.commands.annotation.Subcommand
import revxrsal.commands.annotation.SuggestWith
import gg.flyte.pluginportal.common.commands.lamp.CommandPermission
import gg.flyte.pluginportal.common.commands.lamp.KeyActionSuggestionProvider
import gg.flyte.pluginportal.common.util.PortalHttp
import java.net.http.HttpRequest
import com.google.gson.Gson

@Command("pp", "pluginportal", "ppm")
class AuthSubCommand {

    private val gson = Gson()

    @Subcommand("key")
    @CommandPermission("pluginportal.manage")
    fun key(audience: Audience, @Optional @Named("action") @SuggestWith(KeyActionSuggestionProvider::class) action: String? = null, @Optional @Named("key") key: String? = null) {
        when (action?.lowercase()) {
            "set" -> {
                if (key == null || key.trim().isEmpty()) {
                    audience.sendFailure("Can't save an empty key.", line(body("Usage: "),
                        audience.action("/pp key set <key>", "Fill in the command, then paste your key.", "/pp key set ")))
                    return
                }

                val trimmedKey = key.trim()

                // Validate key using the API endpoint
                delay(2, true) {
                    val validationResult = validateKey(trimmedKey)

                    if (!validationResult.isValid) return@delay audience.sendFailure("That key is not valid. Check it on the dashboard and try again.")
                    if (!Config.setApiKey(trimmedKey)) return@delay audience.sendFailure("Can't save the key: config.yml could not be written.")
                    // Use the saved key for authenticated API requests in this session.
                    runCatching {
                        API.enableAuthenticatedClient(trimmedKey)
                        PluginPortalBase.info.refreshPremiumEntitlement()
                    }
                    audience.sendSuccess("Saved and checked your key.")
                }
            }

            "get" -> {
                val apiKey = Config.getApiKey() ?: return audience.sendInfo("No key is saved.",
                    line(body("Add one with "), audience.action("/pp key set <key>", "Fill in the command, then paste your key.", "/pp key set "), body(".")))
                var message = line(body("Saved key "), value(maskKey(apiKey)))
                if (!audience.isConsole()) message = line(message, Component.text("  "), Component.text("Copy", NamedTextColor.AQUA)
                    .clickEvent(ClickEvent.copyToClipboard(apiKey))
                    .hoverEvent(HoverEvent.showText(body("Copy the full key to your clipboard."))))
                audience.sendMessage(message)
            }

            "clear" -> {
                Config.clearAuthenticationKey()
                API.enableAuthenticatedClient(null)
                PluginPortalBase.info.refreshPremiumEntitlement()
                audience.sendSuccess("Removed the saved key.")
            }

            else -> {
                fun row(command: String, text: String, does: String, fill: String = command) =
                    line(audience.action(command, does, fill), body("  $text"))
                audience.sendMessage(lines(
                    title("Plugin Portal key"),
                    row("/pp key set <key>", "Save and check a key", "Fill in the command, then paste your key.", "/pp key set "),
                    row("/pp key get", "Show the saved key", "Show the saved key."),
                    row("/pp key clear", "Remove the saved key", "Remove the saved key."),
                    line(body("Get a key from the "), link("dashboard", "Open the Plugin Portal dashboard.", "https://pluginportal.link/dashboard"), body(".")),
                ))
            }
        }
    }

    private fun validateKey(key: String): ValidationResult {
        return try {
            val url = "${HttpInfo.getApiBaseUrl()}/premium/validate"
            val request = PortalHttp.request(url)
                .POST(HttpRequest.BodyPublishers.noBody())
                .header("x-api-key", key)
                .build()
            
            val response = PortalHttp.send(request)
            if (response.isSuccessful) {
                val validationResponse = gson.fromJson(response.body, ValidationResponse::class.java)
                ValidationResult(validationResponse.valid, validationResponse.message)
            } else {
                ValidationResult(false, "Validation endpoint returned error: ${response.code}")
            }
        } catch (e: Exception) {
            ValidationResult(false, "Could not connect to validation endpoint: ${e.message}")
        }
    }
    
    private data class ValidationResult(
        val isValid: Boolean,
        val message: String?
    )
    
    private data class ValidationResponse(
        val valid: Boolean,
        val message: String?
    )

    private fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.length <= 8) return "****"
        return "${trimmed.take(4)}…${trimmed.takeLast(4)}"
    }
}
