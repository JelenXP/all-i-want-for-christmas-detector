package eu.deersolutions.songdetector

/**
 * Průběžné rozpoznávání: každý krok (0,256 s) spočítá otisky 2s okna, nové hashe zapíše
 * do histogramu offsetů v absolutním čase a skóre je součet hlasů za posledních
 * [Config.EVIDENCE_STEPS] kroků. Když skladba hraje, hlasy se hromadí na jednom offsetu;
 * náhodné shody z hluku se rozprostřou.
 */
class Detector(
    private val ref: Map<Int, IntArray>,
    bells: BellTemplate? = null,
    /** Rychlosti variant v otisku (viz [Config.VARIANT_FRAMES]); index = varianta. */
    private val speeds: FloatArray = floatArrayOf(1f),
    chroma: ChromaTemplate? = null,
) {

    class Result(
        val score: Int,
        /** Kde v nahrávce právě jsme, ve snímcích (platné jen při vysokém skóre). */
        val position: Int,
        val silent: Boolean,
        val ready: Boolean,
        /** Nejlepší skóre mezi offsety, které ukazují do úvodu skladby. */
        val introScore: Int,
        /** Korelace s šablonou úvodních zvonků (0..1). */
        val bellCorr: Float = 0f,
        /** Rychlost nalezené verze (1 = originál, 1,25 = zrychlená…). */
        val speed: Float = 1f,
        /** Korelace harmonického průběhu (chroma) a rychlost, při které vyšla. */
        val chromaCorr: Float = 0f,
        val chromaSpeed: Float = 1f,
    ) {
        val fingerprintLevel: Float get() = maxOf(
            score.toFloat() / Config.MIN_MATCHES, introScore.toFloat() / Config.MIN_MATCHES_INTRO)
        val bellLevel: Float get() = if (Config.BELLS_ENABLED) bellCorr / Config.BELL_THRESHOLD else 0f
        val chromaLevel: Float get() = if (Config.CHROMA_ENABLED) chromaCorr / Config.CHROMA_THRESHOLD else 0f

        /** Otisk a zvonky; jen tyhle se řídí prahem, který si uživatel posune. */
        val exactLevel: Float get() = maxOf(fingerprintLevel, bellLevel)

        /** Skóre přepočtené na společnou stupnici, kde 1,0 = výchozí práh poplachu. */
        val level: Float get() = maxOf(exactLevel, chromaLevel)

        /**
         * Poplach při prahu posunutém uživatelem; [factor] 1,0 = výchozí práh.
         * Harmonický detektor má rezervu nad jinou hudbou malou, proto jeho práh jde jen nahoru.
         */
        fun hitAt(factor: Float): Boolean =
            exactLevel >= factor - 1e-4f || chromaLevel >= maxOf(1f, factor) - 1e-4f
        val isHit: Boolean get() = hitAt(1f)
        val positionSeconds: Int get() = maxOf(0, (position * Config.FRAME_S).toInt())
        val isIntro: Boolean get() = positionSeconds < Config.INTRO_END_S
    }

    private val framesPerStep = Config.STEP / Config.HOP
    private val windowFrames = Config.WINDOW / Config.HOP
    private val ring = FloatArray(Config.WINDOW)
    private var filled = 0
    private var steps = 0L
    private val seen = HashMap<Long, Int>()
    private val history = ArrayDeque<HashMap<Int, Int>>()
    private val bellDetector = bells?.let { BellDetector(it) }
    private val chromaDetector = chroma?.let { ChromaDetector(it) }
    /** Jak dlouho trvalo poslední porovnání chroma (ms), pro log. */
    val chromaMs: Long get() = chromaDetector?.lastEvalMs ?: 0
    private val silentRows: List<FloatArray?> = List(framesPerStep) { null }
    private val zeroCells = List(framesPerStep / BellTemplate.CELL_FRAMES) { FloatArray(bells?.bins?.size ?: 0) }

    fun reset() {
        ring.fill(0f); filled = 0; steps = 0; seen.clear(); history.clear(); bellDetector?.reset(); chromaDetector?.reset()
    }

    /** [chunk] musí mít přesně [Config.STEP] vzorků v rozsahu −1..1. */
    fun feed(chunk: FloatArray): Result {
        require(chunk.size == Config.STEP)
        System.arraycopy(ring, Config.STEP, ring, 0, Config.WINDOW - Config.STEP)
        System.arraycopy(chunk, 0, ring, Config.WINDOW - Config.STEP, Config.STEP)
        var sq = 0.0
        for (v in chunk) sq += v * v
        steps++
        filled = minOf(Config.WINDOW, filled + Config.STEP)

        val endAbs = (steps * framesPerStep).toInt()
        val startAbs = endAbs - windowFrames
        val votes = HashMap<Int, Int>()

        val silent = kotlin.math.sqrt(sq / Config.STEP) < Config.SILENCE_RMS
        val ready = filled >= Config.WINDOW
        var bell: BellDetector.Score? = null
        var chroma: ChromaDetector.Score? = null
        if (!silent) {
            val raw = Fingerprinter.spectrogramRaw(ring)
            // zvonky: jen nové snímky z tohoto kroku; běží i před naplněním 2s okna
            bellDetector?.let { bd ->
                bd.push(BellTemplate.cellsOf(raw, raw.size - framesPerStep, raw.size, bd.bins))
                bell = bd.score()
            }
            chromaDetector?.let { cd -> chroma = cd.push(raw.copyOfRange(raw.size - framesPerStep, raw.size).toList()) }
            if (ready) for (lm in Fingerprinter.landmarksFromRaw(raw)) {
                val abs = startAbs + lm.time
                val key = (lm.hash.toLong() shl 32) or (abs.toLong() and 0xffffffffL)
                if (seen.put(key, abs) != null) continue // už započítáno v předchozím kroku
                val times = ref[lm.hash] ?: continue
                for (tr in times) {
                    val off = tr - abs
                    votes[off] = (votes[off] ?: 0) + 1
                }
            }
            seen.values.removeAll { it < startAbs }
        } else {
            bellDetector?.push(zeroCells)
            chroma = chromaDetector?.push(silentRows)
        }
        history.addLast(votes)
        while (history.size > Config.EVIDENCE_STEPS) history.removeFirst()

        val total = HashMap<Int, Int>()
        for (h in history) for ((k, v) in h) total[k] = (total[k] ?: 0) + v
        var best = 0
        var bestOff = 0
        var bestIntro = 0
        var bestIntroOff = 0
        val introFrames = (Config.INTRO_FOCUS_S / Config.FRAME_S).toInt()
        val tol = Config.OFFSET_TOLERANCE
        for ((off, c) in total) {
            var sum = c
            for (d in 1..tol) sum += (total[off - d] ?: 0) + (total[off + d] ?: 0)
            if (sum > best) { best = sum; bestOff = off }
            if (sum > bestIntro) {
                val pos = original(off + endAbs)
                if (pos != null && pos.first in 0..introFrames) { bestIntro = sum; bestIntroOff = off }
            }
        }
        // když je poplach jen díky úvodu, hlásit pozici z úvodu
        val useIntro = best < Config.MIN_MATCHES && bestIntro * Config.MIN_MATCHES >= best * Config.MIN_MATCHES_INTRO
        val orig = original((if (useIntro) bestIntroOff else bestOff) + endAbs)
        var position = orig?.first ?: 0
        var speed = orig?.second ?: 1f
        val corr = bell?.corr ?: 0f
        val fpLevel = maxOf(best.toFloat() / Config.MIN_MATCHES, bestIntro.toFloat() / Config.MIN_MATCHES_INTRO)
        if (bell != null && corr / Config.BELL_THRESHOLD > fpLevel) { position = bell!!.position; speed = 1f }
        val ch = chroma
        if (ch != null && Config.CHROMA_ENABLED &&
            ch.corr / Config.CHROMA_THRESHOLD > maxOf(fpLevel, corr / Config.BELL_THRESHOLD)) {
            position = ch.position; speed = ch.speed
        }
        return Result(if (useIntro) bestIntro else best, position, silent, ready || bell != null, bestIntro, corr, speed,
            ch?.corr ?: 0f, ch?.speed ?: 1f)
    }

    /** Pozice v otisku → (pozice v originální nahrávce ve snímcích, rychlost varianty); null mimo varianty. */
    private fun original(p: Int): Pair<Int, Float>? {
        val k = Math.floorDiv(p, Config.VARIANT_FRAMES)
        if (k < 0 || k >= speeds.size) return null
        val local = p - k * Config.VARIANT_FRAMES
        return (local * speeds[k]).toInt() to speeds[k]
    }
}
