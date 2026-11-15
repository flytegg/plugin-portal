package gg.flyte.pluginportal.common.support

import com.google.gson.JsonObject
import gg.flyte.pluginportal.common.util.GSON
import gg.flyte.pluginportal.common.util.HttpInfo
import gg.flyte.pluginportal.common.util.PortalHttp
import gg.flyte.pluginportal.common.util.PortalHttp.postJson
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

data class SupportUploadResult(
    val success: Boolean,
    val bundleId: String? = null,
    val expiresAt: String? = null,
    val message: String? = null
)

object SupportDiagnosticsUploader {
    fun upload(code: String, payload: SupportDiagnosticsPayload): SupportUploadResult {
        val payloadJson = GSON.toJson(payload)
        val compressedPayload = gzipBase64(payloadJson)
        val body = GSON.toJson(
            mapOf(
                "code" to code,
                "payloadVersion" to payload.payloadVersion,
                "compressedPayloadBase64" to compressedPayload
            )
        )

        val request = PortalHttp.request("${HttpInfo.getApiBaseUrl()}/support/diagnostics/upload")
            .postJson(body)
            .build()

        val response = PortalHttp.send(request)
        val json = runCatching { GSON.fromJson(response.body, JsonObject::class.java) }.getOrNull()

        return if (response.isSuccessful && json?.get("success")?.asBoolean == true) {
            SupportUploadResult(
                success = true,
                bundleId = json.get("bundleId")?.asString,
                expiresAt = json.get("expiresAt")?.asString
            )
        } else {
            SupportUploadResult(
                success = false,
                message = json?.get("message")?.asString ?: "Support upload failed with HTTP ${response.code}"
            )
        }
    }

    private fun gzipBase64(text: String): String {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }
}
