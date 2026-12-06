package eu.deersolutions.songdetector

import java.text.Normalizer

/** Pozná skladbu podle názvu (metadata přehrávače, text na obrazovce). */
object SongMatch {
    private val marks = Regex("\\p{M}+")
    private val nonAlnum = Regex("[^a-z0-9]+")

    fun normalize(s: CharSequence): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
            .lowercase().replace(nonAlnum, " ").trim()

    /**
     * Celý název, nebo zkrácený název spolu se jménem zpěvačky (Instagram názvy hudby zkracuje).
     * Píseň „All I Want for Christmas Is My Two Front Teeth“ tím nevyhoví.
     */
    fun matches(s: CharSequence?): Boolean {
        if (s.isNullOrBlank()) return false
        val n = normalize(s)
        return "all i want for christmas is you" in n ||
            ("all i want for christmas" in n && "mariah" in n && "front teeth" !in n)
    }
}
