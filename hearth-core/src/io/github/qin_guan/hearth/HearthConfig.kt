package io.github.qin_guan.hearth

/** Connection settings for a Home Assistant instance. */
public data class HearthConfig(
    /** Base URL, e.g. `http://homeassistant.local:8123`. */
    val url: String,
    /** A long-lived access token from your HA profile page. */
    val token: String,
    /** Path of the WebSocket API below [url]. The Supervisor proxy uses `/websocket`. */
    val websocketPath: String = "/api/websocket",
    /**
     * Accept any TLS certificate chain, e.g. a self-signed one. The host name must still
     * match the certificate. This allows man-in-the-middle attacks; prefer installing
     * your CA in the JVM's trust store.
     */
    val insecureTls: Boolean = false,
) {
    internal val websocketUrl: String
        get() = url.replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://")
            .trimEnd('/') + "/" + websocketPath.trimStart('/')

    /** Never includes the token, so the config is safe to log. */
    override fun toString(): String = "HearthConfig(url=$url, token=***, websocketPath=$websocketPath, insecureTls=$insecureTls)"
}
