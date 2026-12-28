package io.github.qin_guan.hearth.app

/** Where an app is in its lifecycle; see `Hearth.appStates`. */
public enum class AppState {
    /** Switched off with its toggle, or left out by focus. */
    Disabled,

    /** Its block is running. */
    Starting,

    /** Its block has returned; subscriptions and schedules are live. */
    Running,

    /** Its block threw. Everything it had launched has been cancelled. */
    Failed,

    /** Not running because Hearth is not: not yet started, stopped or disconnected. */
    Stopped,
}
