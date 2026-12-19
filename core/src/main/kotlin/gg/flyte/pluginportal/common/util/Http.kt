package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.AuthCreds
import gg.flyte.pluginportal.common.chat.sendFailure
import gg.flyte.pluginportal.common.logging.logText
import net.kyori.adventure.audience.Audience
import java.io.File
import java.net.URL

fun download(url: URL, destination: File, audience: Audience?, authCreds: AuthCreds? = null, expectedSha256: String? = null, onFailure: (String) -> Unit = {}, expectedSha512: String? = null, unhashedHosts: Set<String>? = null): File? = runCatching {
    downloadJar(url, destination, currentServerTypePreference(), expectedSha256, authCreds?.mclKey, expectedSha512, unhashedHosts)
}.onFailure {
    val reason = downloadFailureReason(it)
    // The reason names a network error by type only; the log adds its message (URLs cut to the host).
    val detail = if (it is IllegalArgumentException || it is IllegalStateException) "" else " (${it.logText()})"
    logger.warning("Download of ${destination.name} from ${url.host} failed: $reason$detail")
    onFailure(reason)
    audience?.sendFailure(reason)
}.getOrNull()

/** Validation failures carry a user-facing message; network errors are named by type and host only. */
internal fun downloadFailureReason(failure: Throwable): String = when (failure) {
    is IllegalArgumentException, is IllegalStateException -> failure.message ?: "Download failed"
    is java.net.UnknownHostException -> "Download failed: cannot resolve ${failure.message}."
    is java.net.SocketTimeoutException -> "Download failed: the marketplace did not respond in time."
    else -> "Download failed: ${failure::class.simpleName}."
}
