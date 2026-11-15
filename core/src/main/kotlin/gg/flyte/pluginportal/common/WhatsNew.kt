package gg.flyte.pluginportal.common

/** Console summary shown once after Plugin Portal changes version. */
object WhatsNew {
    const val DOCS_URL = "https://pluginportal.link/docs/get-started/upgrade"

    fun lines(previous: String, current: String, command: String): List<String> = listOf(
        "Plugin Portal updated from $previous to $current. What's new in 4.0:",
        " - One JAR runs on Bukkit-family servers and Velocity proxies. On Velocity, use /ppv.",
        " - A Premium key unlocks the Premium commands in the same JAR. Search, install, and update stay free.",
        " - Link servers to your dashboard with $command link. Remote plugin changes start disabled; allow them with $command control enable in the console.",
        " - $command network is replaced by link, unlink, servers, history, refresh, and --servers.",
        " - Chat lists show eight entries per page. Use --page or --full.",
        "Read the upgrade notes: $DOCS_URL",
    )
}
