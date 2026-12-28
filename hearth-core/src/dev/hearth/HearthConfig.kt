package dev.hearth

/** Connection settings for a Home Assistant instance. */
public data class HearthConfig(
    /** Base URL, e.g. `http://homeassistant.local:8123`. */
    val url: String,
    /** A long-lived access token from your HA profile page. */
    val token: String,
) {
    internal val websocketUrl: String
        get() = url.replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://")
            .trimEnd('/') + "/api/websocket"

    /** Never includes the token, so the config is safe to log. */
    override fun toString(): String = "HearthConfig(url=$url, token=***)"
}
