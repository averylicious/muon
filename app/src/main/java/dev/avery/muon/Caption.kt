package dev.avery.muon

/**
 * A line under a setting. It says one of the things a name, a picture or an animation can't show; a setting that
 * has none of them to say gets no line.
 */
internal class Caption private constructor(val text: String) {
    companion object {
        /** What the choice costs, such as battery. */
        fun cost(text: String) = Caption(text)

        /** What leaves the phone, and where it goes. */
        fun sends(text: String) = Caption(text)

        /** Why it can't be chosen. */
        fun blocked(text: String) = Caption(text)

        /** How things stand at the moment. */
        fun now(text: String) = Caption(text)
    }
}
