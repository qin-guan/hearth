package io.github.qin_guan.hearth.tts

/** The Home Assistant service that [TtsQueue] speaks through. */
public sealed interface TtsEngine {
    /** The `tts.speak` action with a text-to-speech entity, such as `tts.piper`. */
    public data class Speak(val ttsEntityId: String) : TtsEngine

    /** A legacy platform action in the `tts` domain, such as `google_translate_say`. */
    public data class Say(val service: String) : TtsEngine
}
