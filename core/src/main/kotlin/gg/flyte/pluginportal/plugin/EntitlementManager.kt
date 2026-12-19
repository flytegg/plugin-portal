package gg.flyte.pluginportal.plugin

import gg.flyte.pluginportal.common.API
import gg.flyte.pluginportal.common.Config
import gg.flyte.pluginportal.common.chat.ACCOUNT_KEYS_URL
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.HttpInfo
import gg.flyte.pluginportal.common.util.PortalHttp
import gg.flyte.pluginportal.common.util.PortalHttp.postJson
import gg.flyte.pluginportal.common.runtime.PortalRuntime
import java.util.concurrent.CompletableFuture

class EntitlementManager(private val plugin: PortalRuntime) {
    @Volatile private var state: EntitlementState = EntitlementState.MissingKey
    /** The background check running now, or the last one. */
    @Volatile private var check: CompletableFuture<*> = CompletableFuture.completedFuture(null)

    private data class PremiumValidationResponse(val valid: Boolean?, val message: String?)

    fun loadConfiguredKey(): String? {
        // Prefer the current config key location.
        Config.getApiKey()?.takeIf { it.isNotBlank() }?.let {
            plugin.logger.info("Using API key from config for premium entitlement.")
            return it
        }

        // Preserve compatibility with legacy key files.
        val mcLicensePath = plugin.dataFolder.resolve("mclicense.txt")
        val pluginPortalPath = plugin.dataFolder.resolve("pluginportal.txt")

        pluginPortalPath.readNonBlankText()?.let {
            plugin.logger.info("Plugin Portal API key found in pluginportal.txt")
            Config.setApiKey(it)
            return it
        }

        mcLicensePath.readNonBlankText()?.let {
            plugin.logger.info("Legacy MCLicense key found in mclicense.txt")
            Config.setApiKey(it)
            return it
        }

        // Marketplace downloads carry the buyer's key. It unlocks premium commands only;
        // it never links a server to a network.
        loadEmbeddedKey()?.let {
            persistKey(it, if (it.startsWith("pp_")) pluginPortalPath else mcLicensePath)
            return it
        }
        return MarketplaceKey.embedded()?.also { persistKey(it, mcLicensePath) }
    }

    private fun loadEmbeddedKey(): String? {
        val entry = EntitlementManager::class.java.classLoader.getResource("mclicense.txt") ?: return null
        return entry.readText().trim().takeUnless { it.isEmpty() || it.startsWith("%%__") }
    }

    private fun persistKey(key: String, target: java.io.File) {
        target.parentFile.mkdirs()
        target.writeText(key)
        Config.setApiKey(key)
        plugin.logger.info("Marketplace premium key was imported into plugin configuration.")
    }

    fun refresh(): EntitlementState {
        val apiKey = Config.getApiKey()?.trim()?.takeIf { it.isNotEmpty() }
        if (apiKey == null) {
            state = EntitlementState.MissingKey
            return state
        }

        API.enableAuthenticatedClient(apiKey)
        state = validate(apiKey)
        return state
    }

    /**
     * Checks the key on a worker thread, one check at a time, and returns at once. Startup and Premium commands use
     * it: they run on the server thread, and waiting there on the API froze servers while a license vendor was down
     * (2026-12-19). Until the answer arrives, a configured key reads as not verified.
     */
    fun refreshInBackground() {
        if (Config.getApiKey().isNullOrBlank()) {
            state = EntitlementState.MissingKey
            return
        }
        synchronized(this) {
            if (!check.isDone) return
            if (state == EntitlementState.MissingKey) state = EntitlementState.ApiUnavailable("not checked yet")
            check = CompletableFuture.runAsync(::refresh, plugin.executor)
        }
    }

    fun hasPremiumAccess(): Boolean = state is EntitlementState.Valid

    /** For work already off the server thread, such as first-start recognition: waits for a running check's answer. */
    fun awaitPremiumAccess(): Boolean {
        check.join()
        return hasPremiumAccess()
    }

    /** No key, or one the API refused, so the owner needs one from their account. An outage says nothing about the key. */
    fun needsKey(): Boolean = state == EntitlementState.MissingKey || state is EntitlementState.Invalid

    /** Plan shown by /pp info: Premium, or Free with the reason a configured key does not apply. */
    fun planLabel(): String = when (state) {
        EntitlementState.Valid -> "Premium"
        EntitlementState.MissingKey -> "Free"
        is EntitlementState.Invalid -> "Free (key not valid)"
        is EntitlementState.ApiUnavailable -> "Free (key not verified)"
    }

    fun lockedMessage(): String = when (val current = state) {
        EntitlementState.MissingKey -> "Premium features require a Plugin Portal key. Run /pp key set <key> to configure one."
        is EntitlementState.Invalid -> current.message ?: "The configured Plugin Portal key is not valid for premium features."
        is EntitlementState.ApiUnavailable -> "Plugin Portal could not verify premium access right now. Try again once the API is reachable."
        EntitlementState.Valid -> "Premium access is active."
    }

    private fun validate(apiKey: String): EntitlementState {
        val url = "${HttpInfo.getApiBaseUrl()}/premium/validate"
        return try {
            val request = PortalHttp.request(url)
                .postJson("{}")
                .header("x-api-key", apiKey)
                .build()

            val response = PortalHttp.send(request)
            val parsed = runCatching {
                GSON.fromJson(response.body, PremiumValidationResponse::class.java)
            }.getOrNull()

            when {
                response.code in 200..299 && parsed?.valid == true -> {
                    plugin.logger.info("Premium entitlement verified.")
                    EntitlementState.Valid
                }
                // An outage is not an answer about the key. Premium stays locked, and the next premium command checks again.
                response.code == 429 || response.code >= 500 -> {
                    plugin.logger.warning("Premium entitlement check failed (HTTP ${response.code}). Premium actions stay locked until the API answers.")
                    EntitlementState.ApiUnavailable("HTTP ${response.code}")
                }
                // The API's answer about the key: valid:false, or a refusal of the key itself.
                parsed?.valid == false || response.code == 401 || response.code == 403 -> {
                    plugin.logger.warning("The Plugin Portal key in config is not valid; Premium actions stay locked. " +
                        "Check it with /${plugin.commandName} key, or get a new key at $ACCOUNT_KEYS_URL")
                    EntitlementState.Invalid(parsed?.message)
                }
                else -> {
                    val failure = if (response.code in 200..299) "the API's answer could not be read" else "HTTP ${response.code}"
                    plugin.logger.warning("Premium entitlement check failed ($failure). Premium actions stay locked.")
                    EntitlementState.ApiUnavailable(failure)
                }
            }
        } catch (e: Exception) {
            plugin.logger.warning("Premium entitlement check failed: ${e.message ?: e::class.simpleName}")
            EntitlementState.ApiUnavailable(e.message ?: e::class.simpleName ?: "unknown")
        }
    }

    private fun java.io.File.readNonBlankText(): String? {
        if (!exists()) return null
        return readText().trim().takeIf { it.isNotEmpty() }
    }
}

sealed interface EntitlementState {
    data object MissingKey : EntitlementState
    data object Valid : EntitlementState
    data class Invalid(val message: String?) : EntitlementState
    data class ApiUnavailable(val reason: String) : EntitlementState
}
