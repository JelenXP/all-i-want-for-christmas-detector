package eu.deersolutions.songdetector

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.pow

/**
 * Měření přesnosti na simulovaném špatném mikrofonu (telefonní pásmo, dozvuk, šum).
 * Spuštění (v cestě bez diakritiky):
 *   gradlew :app:testDebugUnitTest --tests "*Evaluate*" -PevalSong=song16k.wav -PevalVariants=base,aug+bell
 * Varianty: base, aug (otisk doplněný o dozvuk), bell (detektor zvonků), nofp (jen zvonky), ov12/ov24.
 */
class Evaluate {

    private val song: FloatArray by lazy {
        val (x, sr) = Wav.read(File(System.getProperty("evalSong")!!)); Resampler.resample(x, sr, Config.SR)
    }

    private class Max(var score: Int = 0, var intro: Int = 0, var bell: Float = 0f, var chroma: Float = 0f) {
        val steps = ArrayList<Detector.Result>()
        var sum = 0f
        override fun toString() = "$score/$intro/%.2f/%.2f".format(bell, chroma) + (if (sum > 0) " Σ%.2f".format(sum) else "")
    }

    @Test
    fun evaluate() {
        assumeTrue(!System.getProperty("evalSong").isNullOrBlank())
        println("Skladba: ${song.size / Config.SR} s")
        for (v in (System.getProperty("evalVariants") ?: "base").split(",")) run(v)
    }

    private fun run(name: String) {
        val flags = name.split("+").toSet()
        val t0 = System.currentTimeMillis()
        Config.BELL_MIN_CELLS = when { "ov12" in flags -> 12; "ov24" in flags -> 24; else -> 16 }
        // spd: otisk i pro zrychlené/zpomalené verze (rychlosti z -PevalSpeeds)
        speeds = if ("spd" in flags) floatArrayOf(1f) + parseSpeeds(System.getProperty("evalSpeeds") ?: "")
                 else floatArrayOf(1f)
        val ref = RefBuilder.index(RefBuilder.landmarks(song, augment = "aug" in flags, speeds = speeds))
        val tpl = if ("bell" in flags || "nofp" in flags) RefBuilder.bells(song) else null
        Config.BELLS_ENABLED = tpl != null
        // chroma: harmonický detektor; fuse: sčítání důkazů všech detektorů
        chromaTpl = if ("chroma" in flags) RefBuilder.chroma(song) else null
        Config.CHROMA_ENABLED = chromaTpl != null
        System.getProperty("evalChromaWindow")?.toIntOrNull()?.let { Config.CHROMA_WINDOW = it }
        val fpOff = "nofp" in flags
        clean = "clean" in flags

        // --- negativa ---
        val rnd = Random(7)
        val toneHz = tpl?.bins?.map { it * 15.625 } ?: listOf(1046.0, 1578.0, 2000.0, 2375.0, 3000.0)
        val negatives = linkedMapOf(
            "šum" to Sim.pinkNoise(60 * Config.SR, rnd, 0.1f),
            "pozpátku" to Sim.mic(song.reversedArray(), rnd, 0),
        )
        // s variantami rychlosti je posunutá skladba pozitivum, ne negativum
        if (speeds.size == 1 && chromaTpl == null) {
            negatives["o 6 % výš"] = Sim.mic(Resampler.resample(song, 106, 100), rnd, 1)
            negatives["o 3 % níž"] = Sim.mic(Resampler.resample(song, 97, 100), rnd, 2)
        }
        negatives += linkedMapOf(
            "jiné zvonky" to Sim.mic(Sim.bells(listOf(523.0, 659.0, 784.0, 880.0, 1175.0, 1319.0, 1760.0), 60, 3), rnd, 0),
            "stejné tóny" to Sim.mic(Sim.bells(toneHz, 60, 5), rnd, 1),
        )
        System.getProperty("evalNeg")?.takeIf { it.isNotBlank() }?.let { p ->
            val (b, sr) = Wav.read(File(p)); negatives["jiná hudba"] = Sim.mic(Resampler.resample(b, sr, Config.SR), rnd, 1)
        }
        System.getProperty("evalBells")?.takeIf { it.isNotBlank() }?.let { p ->
            val (b, sr) = Wav.read(File(p)); negatives["zvonky.wav"] = Sim.mic(Resampler.resample(b, sr, Config.SR), rnd, 2)
        }
        val negMax = negatives.mapValues { maxOf(ref, tpl, it.value) }
        Config.MIN_MATCHES = maxOf(8, negMax.values.maxOf { it.score } + 3)
        Config.MIN_MATCHES_INTRO = maxOf(5, negMax.values.maxOf { it.intro } + 3)
        Config.BELL_THRESHOLD = maxOf(0.3f, negMax.values.maxOf { it.bell } + 0.08f)
        // chroma: skladba pozpátku má stejné akordy i barvu, jen obráceně – v reálu nenastane, do prahu se nepočítá;
        // větší rezerva, protože vzorek jiné hudby je malý
        Config.CHROMA_THRESHOLD = maxOf(0.2f, negMax.filterKeys { it != "pozpátku" }.values.maxOf { it.chroma } + 0.08f)
        // součet úrovní (sčítání důkazů bylo zkoušeno, nic nezrychlilo): jen pro výpis
        for (m in negMax.values) m.sum = m.steps.maxOfOrNull { it.fingerprintLevel + it.bellLevel + it.chromaLevel } ?: 0f
        if (fpOff) { Config.MIN_MATCHES = 100000; Config.MIN_MATCHES_INTRO = 100000 }

        // --- pozitiva ---
        val introStarts = listOf(0, 1, 3)
        val midStarts = listOf(30, 100, 200)
        val snrs = if (clean) listOf(99.0) else listOf(30.0, 15.0, 5.0, 0.0)
        val sb = StringBuilder()
        var detected = 0; var total = 0; var falseAlarms = 0; var byBell = 0
        for (snr in snrs) {
            sb.append("  SNR %+3.0f dB │ úvod: ".format(snr))
            for (group in listOf(introStarts, midStarts)) {
                val lat = ArrayList<Double>(); var miss = 0
                for (st in group) for (room in 0 until 3) {
                    val r = Random((snr * 100 + st * 7 + room).toLong())
                    val clip = song.copyOfRange(st * Config.SR, minOf(song.size, (st + 12) * Config.SR))
                    val (l, bell) = latency(ref, tpl, clip, snr, r, room)
                    total++
                    when {
                        l == null -> miss++
                        l < 0 -> { falseAlarms++; miss++ }
                        else -> { detected++; lat += l; if (bell) byBell++ }
                    }
                }
                lat.sort()
                sb.append(if (lat.isEmpty()) "     —      " else "med %4.1f max %4.1f".format(lat[lat.size / 2], lat.last()))
                sb.append(if (miss > 0) " (✗$miss) " else "      ")
                if (group === introStarts) sb.append("│ uprostřed: ")
            }
            sb.append('\n')
        }
        println("\n== $name  (otisk ${ref.values.sumOf { it.size }} hashů, ${(System.currentTimeMillis() - t0) / 1000} s)")
        println("  max negativ (skóre/úvod/zvonky/chroma): " + negMax.entries.joinToString { "${it.key} ${it.value}" })
        println("  prahy: skóre ${Config.MIN_MATCHES}, úvod ${Config.MIN_MATCHES_INTRO}, zvonky %.2f, chroma %.2f".format(
            Config.BELL_THRESHOLD, Config.CHROMA_THRESHOLD))
        print(sb)
        println("  zachyceno $detected/$total, z toho první zvonky $byBell, falešné poplachy před skladbou $falseAlarms")

        // --- zrychlené/zpomalené verze: uprostřed skladby, SNR +15 dB ---
        val testSpeeds = parseSpeeds(System.getProperty("evalTestSpeeds") ?: "")
        if (testSpeeds.isNotEmpty()) {
            val line = StringBuilder("  rychlost (SNR +15, uprostřed):")
            for (sp in testSpeeds) {
                val fast = RefBuilder.speed(song, sp)
                val lat = ArrayList<Double>(); var n = 0; val ch = ArrayList<Float>()
                for (st in listOf(30, 70, 110)) for (room in 0 until 3) {
                    val from = (st / sp * Config.SR).toInt()
                    val clip = fast.copyOfRange(from, minOf(fast.size, from + 12 * Config.SR))
                    val (l, _) = latency(ref, tpl, clip, 15.0, Random((sp * 1000 + st * 7 + room).toLong()), room)
                    n++; ch += lastChroma
                    if (l != null && l >= 0) lat += l
                }
                lat.sort()
                line.append("  %.2f× %d/%d".format(sp, lat.size, n))
                if (lat.isNotEmpty()) line.append(" med %.1f".format(lat[lat.size / 2]))
                if (chromaTpl != null) line.append(" (chroma %.2f–%.2f)".format(ch.min(), ch.max()))
            }
            println(line)
        }
    }

    /** Digitální zvuk z telefonu (zachytávání přehrávání): bez mikrofonu, před skladbou jiná hudba. */
    private var clean = false
    private var speeds = floatArrayOf(1f)
    private var chromaTpl: ChromaTemplate? = null
    private var lastChroma = 0f

    private fun parseSpeeds(s: String) =
        s.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { it.toFloat() }.toFloatArray()

    private fun maxOf(ref: Map<Int, IntArray>, tpl: BellTemplate?, x: FloatArray): Max {
        val d = Detector(ref, tpl, speeds, chromaTpl); val m = Max()
        var p = 0
        while (p + Config.STEP <= x.size) {
            val r = d.feed(x.copyOfRange(p, p + Config.STEP)); p += Config.STEP
            m.score = maxOf(m.score, r.score); m.intro = maxOf(m.intro, r.introScore); m.bell = maxOf(m.bell, r.bellCorr)
            m.chroma = maxOf(m.chroma, r.chromaCorr); m.steps += r
        }
        return m
    }

    /** 4 s šumu, pak skladba. Vrací (sekundy do poplachu nebo null, zda rozhodly zvonky); −1 = falešný poplach. */
    private fun latency(ref: Map<Int, IntArray>, tpl: BellTemplate?, clip: FloatArray, snrDb: Double,
                        r: Random, room: Int): Pair<Double?, Boolean> {
        val sig = if (clean) clip.copyOf() else Sim.mic(clip, r, room)
        // šum vůči hlasitější části skladby, takže tichý úvod má reálně horší odstup
        val noiseRms = Sim.rms(sig) / 10.0.pow(snrDb / 20)
        val lead = 4 * Config.SR + r.nextInt(Config.HOP)
        val totalN = lead + sig.size
        val x: FloatArray
        if (clean) {
            // před skladbou jiná hudba (pozpátku přehraná skladba), pak střih
            val rev = song.reversedArray()
            val from = (room + 1) * 37 * Config.SR
            x = FloatArray(totalN) { if (it < lead) rev[from + it] else 0f }
        } else {
            val noise = Sim.pinkNoise(totalN, r, 1f).also { Sim.scaleTo(it, noiseRms) }
            x = FloatArray(totalN) { noise[it] }
        }
        for (i in sig.indices) x[lead + i] += sig[i]
        val d = Detector(ref, tpl, speeds, chromaTpl)
        var p = 0
        lastChroma = 0f
        while (p + Config.STEP <= totalN) {
            val res = d.feed(x.copyOfRange(p, p + Config.STEP))
            p += Config.STEP
            if (p > lead) lastChroma = maxOf(lastChroma, res.chromaCorr)
            if (res.isHit) {
                if (p <= lead) return -1.0 to false
                return (p - lead).toDouble() / Config.SR to (res.bellLevel >= 1f && res.fingerprintLevel < 1f)
            }
        }
        return null to false
    }
}
