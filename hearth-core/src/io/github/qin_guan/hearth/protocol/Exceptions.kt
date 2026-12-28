package io.github.qin_guan.hearth.protocol

/** Base class of errors raised while talking to Home Assistant. */
public sealed class HaException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Home Assistant answered a command with `"success": false`. */
public class HaCommandException(
    public val code: String?,
    message: String,
) : HaException(message)

/** A command could not complete because there is no working connection. */
public class HaConnectionException(message: String, cause: Throwable? = null) : HaException(message, cause)

/** Home Assistant rejected the access token. */
public class HaAuthenticationException(message: String) : HaException(message)
