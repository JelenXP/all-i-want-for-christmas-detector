package eu.deersolutions.songdetector

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Harmonický otisk (chroma): kolik energie je v každé ze 36 výšek tónu v oktávě (třetiny půltónu),
 * po buňkách 128 ms. Nezáleží na barvě zvuku ani oktávě, a když se celá skladba zrychlí,
 * jen se posune o pevný počet výšek – proto zvládne i zrychlené a zpomalené verze.
 */
object Chroma {
    const val BINS = 36
    const val CELL_FRAMES = 8
    private const val F_MIN = 250.0
    private const val F_MAX = 4000.0
    private const val F_REF = 440.0

    /** Pro každý bin FFT: dvě nejbližší výšky a jejich váhy (lineární rozdělení). */
    private val kLo = (F_MIN / (Config.SR.toDouble() / Config.FFT_SIZE)).toInt()
    private val kHi = (F_MAX / (Config.SR.toDouble() / Config.FFT_SIZE)).toInt()
    private val c0 = IntArray(kHi + 1)
    private val c1 = IntArray(kHi + 1)
    private val w1 = FloatArray(kHi + 1)

    init {
        for (k in kLo..kHi) {
            val f = k * Config.SR.toDouble() / Config.FFT_SIZE
            var p = BINS * log2(f / F_REF)
            p = ((p % BINS) + BINS) % BINS
            val lo = p.toInt()
            c0[k] = lo % BINS; c1[k] = (lo + 1) % BINS; w1[k] = (p - lo).toFloat()
        }
    }

    /** Přičte snímek (řádek ln výkonu ze spektrogramu) do akumulátoru buňky. */
    fun addFrame(row: FloatArray, acc: FloatArray) {
        for (k in kLo..kHi) {
            val m = exp(row[k] * 0.5f) // amplituda
            acc[c0[k]] += m * (1 - w1[k]); acc[c1[k]] += m * w1[k]
        }
    }

    /** Uzavře buňku: log komprese, odečtení průměru, jednotková délka. Vrací false pro ticho. */
    fun finish(acc: FloatArray, out: FloatArray): Boolean {
        var total = 0f
        for (v in acc) total += v
        if (total < 1e-3f) { out.fill(0f); return false }
        var mean = 0f
        for (i in 0 until BINS) { out[i] = ln(1f + 100f * acc[i] / total); mean += out[i] }
        mean /= BINS
        var norm = 0f
        for (i in 0 until BINS) { out[i] -= mean; norm += out[i] * out[i] }
        norm = sqrt(norm)
        if (norm < 1e-6f) { out.fill(0f); return false }
        for (i in 0 until BINS) out[i] /= norm
        return true
    }

    fun cells(raw: Array<FloatArray>): Array<FloatArray> {
        val n = raw.size / CELL_FRAMES
        val acc = FloatArray(BINS)
        return Array(n) { c ->
            acc.fill(0f)
            for (t in c * CELL_FRAMES until (c + 1) * CELL_FRAMES) addFrame(raw[t], acc)
            FloatArray(BINS).also { finish(acc, it) }
        }
    }
}

class ChromaTemplate(val cells: Array<FloatArray>) {
    fun write(out: OutputStream) = DataOutputStream(java.io.BufferedOutputStream(out)).use { o ->
        o.writeInt(cells.size); o.writeInt(Chroma.BINS)
        for (c in cells) for (v in c) o.writeFloat(v)
    }

    companion object {
        fun read(input: InputStream): ChromaTemplate = DataInputStream(java.io.BufferedInputStream(input)).use { i ->
            val n = i.readInt(); val b = i.readInt()
            require(b == Chroma.BINS)
            ChromaTemplate(Array(n) { FloatArray(b) { i.readFloat() } })
        }
    }
}

/**
 * Hledá posledních [window] buněk kdekoli ve skladbě, pro každou rychlost z [speeds]:
 * výšky se posunou o 36·log2(rychlost) a čas se natáhne. Skóre = průměrná korelace buněk.
 */
class ChromaDetector(
    private val tpl: ChromaTemplate,
    private val window: Int = Config.CHROMA_WINDOW,
    private val speeds: FloatArray = Config.CHROMA_SPEEDS,
) {
    class Score(val corr: Float, val speed: Float, /** konec okna v originále, ve snímcích */ val position: Int)

    private val acc = FloatArray(Chroma.BINS)
    private var accFrames = 0
    private val hist = ArrayDeque<FloatArray?>() // null = ticho
    private var sinceEval = 0
    private var last = Score(0f, 1f, 0)
    @Volatile var lastEvalMs = 0L
        private set

    fun reset() { acc.fill(0f); accFrames = 0; hist.clear(); sinceEval = 0; last = Score(0f, 1f, 0) }

    /** Přidá snímky spektrogramu (null = ticho). Vrací aktuální skóre (přepočítá se každých [Config.CHROMA_EVAL_CELLS] buněk). */
    fun push(rows: List<FloatArray?>): Score {
        for (r in rows) {
            if (r != null) Chroma.addFrame(r, acc)
            if (++accFrames == Chroma.CELL_FRAMES) {
                val c = FloatArray(Chroma.BINS)
                hist.addLast(if (Chroma.finish(acc, c)) c else null)
                while (hist.size > window) hist.removeFirst()
                acc.fill(0f); accFrames = 0; sinceEval++
            }
        }
        if (hist.size >= window && sinceEval >= Config.CHROMA_EVAL_CELLS) { sinceEval = 0
            val t0 = System.nanoTime(); last = evaluate(); lastEvalMs = (System.nanoTime() - t0) / 1_000_000 }
        else if (hist.size < window) last = Score(0f, 1f, 0)
        return last
    }

    private fun evaluate(): Score {
        val q = hist.toList()
        val valid = q.count { it != null }
        if (valid < window * 0.7) return Score(0f, 1f, 0)
        val ref = tpl.cells
        var best = -1f; var bestS = 1f; var bestEnd = 0
        val shifted = Array(window) { FloatArray(Chroma.BINS) }
        val idx = IntArray(window)
        for (s in speeds) {
            // zrychlená verze zní výš → posunout zpět
            val sh = ((Chroma.BINS * log2(s.toDouble())).roundToInt() % Chroma.BINS + Chroma.BINS) % Chroma.BINS
            for (i in 0 until window) {
                idx[i] = (i * s).roundToInt()
                val src = q[i] ?: continue
                for (c in 0 until Chroma.BINS) shifted[i][c] = src[(c + sh) % Chroma.BINS]
            }
            val span = idx[window - 1] + 1
            for (j0 in 0..ref.size - span) {
                var sum = 0f
                for (i in 0 until window) {
                    if (q[i] == null) continue
                    val a = shifted[i]; val b = ref[j0 + idx[i]]
                    var d = 0f
                    for (c in 0 until Chroma.BINS) d += a[c] * b[c]
                    sum += d
                }
                val corr = sum / valid
                if (corr > best) { best = corr; bestS = s; bestEnd = j0 + span }
            }
        }
        return Score(maxOf(0f, best), bestS, bestEnd * Chroma.CELL_FRAMES)
    }
}
