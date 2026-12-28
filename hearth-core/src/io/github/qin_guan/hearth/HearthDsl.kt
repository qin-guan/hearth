package io.github.qin_guan.hearth

/** Stops nested `hearth { }` / `app { }` blocks from implicitly reaching outer receivers. */
@DslMarker
@Target(AnnotationTarget.CLASS)
public annotation class HearthDsl

/**
 * Marks API meant for Hearth's own companion modules, such as test harnesses.
 * It may change in any release.
 */
@RequiresOptIn(message = "Internal Hearth API, subject to change without notice.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
public annotation class HearthInternalApi
