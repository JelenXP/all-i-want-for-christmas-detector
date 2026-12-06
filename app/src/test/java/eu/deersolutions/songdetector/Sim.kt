package eu.deersolutions.songdetector

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Simulace telefonního mikrofonu v místnosti (pro testy a pro doplnění otisku). */
object Sim {
    /** Místnost: [seed] rozmístění odrazů, [rt60] doba dozvuku, [drrDb] poměr přímého zvuku a dozvuku. */
    data class Room(val seed: Long, val rt60: Double, val drrDb: Double)

    /** Místnosti, na kterých se měří (Evaluate). */
    val TEST_ROOMS = listOf(Room(42, 0.5, 0.0), Room(43, 0.8, -3.0), Room(44, 0.35, 3.0))
    /** Jiné místnosti, ze kterých se doplňuje otisk; s testovacími se nepřekrývají. */
    val AUGMENT_ROOMS = listOf(
        Room(1001, 0.3, 3.0), Room(1002, 0.5, 0.0), Room(1003, 0.7, -2.0),
        Room(1004, 0.9, -4.0), Room(1005, 0.6, 1.0),
    )

    /** Telefonní pásmo 300–3400 Hz + rozptýlený dozvuk. */
    fun room(x: FloatArray, room: Room): FloatArray {
        val y = biquad(biquad(x, rbj(300.0, true)), rbj(3400.0, false))
        val r = Random(room.seed)
        val n = 80
        val maxDelay = minOf(room.rt60, 0.9) * Config.SR
        val taps = IntArray(n) { (0.004 * Config.SR + r.nextDouble() * maxDelay).toInt() }
        val gains = DoubleArray(n) { r.nextGaussian() * 10.0.pow(-3.0 * taps[it] / Config.SR / room.rt60) }
        // energie dozvuku vůči přímému zvuku podle DRR
        val e = gains.sumOf { it * it }
        val k = sqrt(10.0.pow(-room.drrDb / 10) / e)
        val out = y.copyOf()
        for (i in 0 until n) {
            val t = taps[i]; val g = (gains[i] * k).toFloat()
            for (j in t until y.size) out[j] += g * y[j - t]
        }
        return out
    }

    /** Testovací mikrofon: místnost podle [roomIdx] a náhodně nízká hlasitost. */
    fun mic(x: FloatArray, r: Random, roomIdx: Int): FloatArray {
        val out = room(x, TEST_ROOMS[roomIdx % TEST_ROOMS.size])
        val g = 0.05f + r.nextFloat() * 0.2f
        for (i in out.indices) out[i] = (out[i] * g).coerceIn(-1f, 1f)
        return out
    }

    /** Syntetické zvonky: náhodná melodie z daných frekvencí, údery po 0,25–0,5 s. */
    fun bells(freqsHz: List<Double>, seconds: Int, seed: Long): FloatArray {
        val r = Random(seed)
        val out = FloatArray(seconds * Config.SR)
        var t = 0
        while (t < out.size) {
            val f = freqsHz[r.nextInt(freqsHz.size)] * (1 + (r.nextDouble() - 0.5) * 0.004)
            for (i in t until minOf(out.size, t + 2 * Config.SR)) {
                val tt = (i - t).toDouble() / Config.SR
                val env = exp(-tt * 3)
                out[i] += (0.3 * env * (sin(2 * PI * f * tt) + 0.35 * sin(2 * PI * 2.76 * f * tt) +
                    0.2 * sin(2 * PI * 5.4 * f * tt))).toFloat()
            }
            t += (0.25 * Config.SR + r.nextInt(Config.SR / 4)).toInt()
        }
        return out
    }

    fun pinkNoise(n: Int, r: Random, level: Float): FloatArray {
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0
        val out = FloatArray(n)
        for (i in 0 until n) {
            val w = r.nextGaussian()
            b0 = 0.99765 * b0 + w * 0.0990460
            b1 = 0.96300 * b1 + w * 0.2965164
            b2 = 0.57000 * b2 + w * 1.0526913
            out[i] = ((b0 + b1 + b2 + w * 0.1848) * 0.05 * level).toFloat()
        }
        return out
    }

    fun rms(x: FloatArray): Double { var s = 0.0; for (v in x) s += v * v; return sqrt(s / x.size) }
    fun scaleTo(x: FloatArray, target: Double) {
        val k = (target / rms(x)).toFloat(); for (i in x.indices) x[i] *= k
    }

    private fun rbj(fc: Double, hp: Boolean): DoubleArray {
        val w = 2 * PI * fc / Config.SR; val alpha = sin(w) / (2 * 0.7071); val c = cos(w)
        val b0 = if (hp) (1 + c) / 2 else (1 - c) / 2
        val b1 = if (hp) -(1 + c) else 1 - c
        val a0 = 1 + alpha
        return doubleArrayOf(b0 / a0, b1 / a0, b0 / a0, -2 * c / a0, (1 - alpha) / a0)
    }

    private fun biquad(x: FloatArray, k: DoubleArray): FloatArray {
        val y = FloatArray(x.size); var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val v = k[0] * x[i] + k[1] * x1 + k[2] * x2 - k[3] * y1 - k[4] * y2
            x2 = x1; x1 = x[i].toDouble(); y2 = y1; y1 = v; y[i] = v.toFloat()
        }
        return y
    }
}

/** Sestavení otisku a šablony zvonků; stejný kód používá MakeReference i Evaluate. */
object RefBuilder {
    const val AUGMENT_S = 20 // dozvukové varianty jen pro úvod

    /** Otisk originálu a zrychlených/zpomalených variant; varianta k má časy posunuté o k × VARIANT_FRAMES. */
    fun landmarks(song: FloatArray, augment: Boolean, speeds: FloatArray = floatArrayOf(1f)): List<Fingerprinter.Landmark> {
        val all = LinkedHashSet<Fingerprinter.Landmark>()
        require(speeds[0] == 1f)
        all += Fingerprinter.landmarks(song)
        for (k in 1 until speeds.size) {
            val base = k * Config.VARIANT_FRAMES
            for (l in Fingerprinter.landmarks(speed(song, speeds[k]))) all += Fingerprinter.Landmark(l.hash, l.time + base)
        }
        if (augment) {
            val clip = song.copyOfRange(0, minOf(song.size, (AUGMENT_S + 2) * Config.SR))
            val limit = (AUGMENT_S / Config.FRAME_S).toInt()
            for (room in Sim.AUGMENT_ROOMS)
                for (l in Fingerprinter.landmarks(Sim.room(clip, room))) if (l.time < limit) all += l
        }
        return all.toList()
    }

    /** Přehrání rychlostí [s] (mění tempo i výšku, jako „sped up“ verze). */
    fun speed(x: FloatArray, s: Float): FloatArray = Resampler.resample(x, Math.round(s * 1000), 1000)

    fun index(lms: List<Fingerprinter.Landmark>): Map<Int, IntArray> {
        val tmp = HashMap<Int, MutableList<Int>>()
        for (l in lms) tmp.getOrPut(l.hash) { ArrayList(2) }.add(l.time)
        return tmp.mapValues { it.value.toIntArray() }
    }

    fun chroma(song: FloatArray): ChromaTemplate = ChromaTemplate(Chroma.cells(Fingerprinter.spectrogramRaw(song)))

    fun bells(song: FloatArray): BellTemplate {
        val frames = (Config.BELL_INTRO_S / Config.FRAME_S).toInt()
        val clip = song.copyOfRange(0, minOf(song.size, (Config.BELL_INTRO_S + 1).toInt() * Config.SR))
        return BellTemplate.build(Fingerprinter.spectrogramRaw(clip), frames, Config.BELL_BANDS)
    }
}
