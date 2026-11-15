package gg.flyte.pluginportal.common.util

import gg.flyte.pluginportal.common.chat.asReason
import gg.flyte.pluginportal.common.chat.sendFailure
import net.kyori.adventure.audience.Audience

interface ActionResponse<T> {
    val success: Boolean
    val meta: T?

    /** Sends "Can't [what]: reason." when this failed. */
    fun alertFailure(audience: Audience, what: String)
}

class ActionResponseString<T>(override val success: Boolean, val error: String?, override val meta: T? = null): ActionResponse<T> {
    override fun alertFailure(audience: Audience, what: String) {
        if (!success) audience.sendFailure("Can't $what: ${error?.asReason() ?: "it failed"}.")
    }
}
