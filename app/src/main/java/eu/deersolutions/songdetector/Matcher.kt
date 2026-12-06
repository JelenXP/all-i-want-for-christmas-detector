package eu.deersolutions.songdetector

/**
 * Porovná otisky z mikrofonu s referencí.
 * Skóre = počet hashů, které se shodují se stejným časovým posunem (± [Config.OFFSET_TOLERANCE]).
 */
class Matcher(private val ref: Map<Int, IntArray>) {

    /** [position] = kde v nahrávce začíná analyzované okno, ve snímcích spektrogramu. */
    class Match(val score: Int, val position: Int) {
        val positionSeconds: Int get() = maxOf(0, (position * Config.FRAME_S).toInt())
        val isIntro: Boolean get() = positionSeconds < Config.INTRO_END_S
    }

    fun match(query: List<Fingerprinter.Landmark>): Match {
        val hist = HashMap<Int, Int>()
        for (q in query) {
            val times = ref[q.hash] ?: continue
            for (tr in times) {
                val off = tr - q.time
                hist[off] = (hist[off] ?: 0) + 1
            }
        }
        var best = 0
        var bestOff = 0
        val tol = Config.OFFSET_TOLERANCE
        for ((off, c) in hist) {
            // drobný posun (jitter) mezi oknem z mikrofonu a referencí rozloží hlasy do sousedních offsetů
            var sum = c
            for (d in 1..tol) sum += (hist[off - d] ?: 0) + (hist[off + d] ?: 0)
            if (sum > best || (sum == best && off < bestOff)) { best = sum; bestOff = off }
        }
        return Match(best, bestOff)
    }
}
