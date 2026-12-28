package io.github.qin_guan.hearth

/**
 * Configures the connection from environment variables. Settings for which no variable
 * is set keep their current value, and assignments made after this call win.
 *
 * 1. `SUPERVISOR_TOKEN`, set inside Home Assistant add-ons: connects through the
 *    Supervisor proxy and ignores everything below. The add-on needs
 *    `homeassistant_api: true`.
 * 2. `HEARTH_URL` or `HA_URL`; `HEARTH_TOKEN` or `HA_TOKEN`; `HEARTH_WEBSOCKET_PATH`;
 *    `HEARTH_INSECURE_TLS`.
 * 3. NetDaemon's `HomeAssistant__Host`, `__Port`, `__Ssl`, `__Token`, `__WebsocketPath`
 *    and `__InsecureBypassCertificateErrors`.
 *
 * @param environment the variables to read; defaults to the process environment.
 */
public fun HearthBuilder.fromEnvironment(environment: Map<String, String> = System.getenv()) {
    fun read(vararg names: String): String? =
        names.firstNotNullOfOrNull { name -> environment[name]?.takeIf { it.isNotBlank() } }

    val supervisorToken = read("SUPERVISOR_TOKEN")
    if (supervisorToken != null) {
        url = "http://supervisor/core"
        websocketPath = "/websocket"
        token = supervisorToken
        return
    }

    (read("HEARTH_URL", "HA_URL") ?: netDaemonUrl { read(it) })?.let { url = it }
    read("HEARTH_TOKEN", "HA_TOKEN", "HomeAssistant__Token")?.let { token = it }
    read("HEARTH_WEBSOCKET_PATH", "HomeAssistant__WebsocketPath")?.let { websocketPath = "/" + it.trimStart('/') }
    read("HEARTH_INSECURE_TLS", "HomeAssistant__InsecureBypassCertificateErrors")
        ?.let { insecureTls = it.toBoolean() }
}

/** A URL from NetDaemon's host, port and SSL settings, if any of them is set. */
private fun netDaemonUrl(read: (String) -> String?): String? {
    val host = read("HomeAssistant__Host")
    val port = read("HomeAssistant__Port")
    val ssl = read("HomeAssistant__Ssl")
    if (host == null && port == null && ssl == null) return null

    val portNumber = port?.let { requireNotNull(it.toIntOrNull()) { "HomeAssistant__Port is not a number: $it" } }
    val scheme = if (ssl.toBoolean()) "https" else "http"
    val name = host ?: "localhost"
    val authority = if (':' in name && !name.startsWith("[")) "[$name]" else name // bare IPv6
    return "$scheme://$authority:${portNumber ?: 8123}"
}
