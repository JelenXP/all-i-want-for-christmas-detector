package eu.deersolutions.songdetector

import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * Šablona úvodních zvonků: pro několik málo frekvencí, na kterých zvonky v úvodu hrají,
 * průběh „tónovosti“ v čase (po buňkách 64 ms). Tónovost = o kolik je pásmo silnější
 * než jeho okolí ve spektru; tím se potlačí zabarvení mikrofonu i širokopásmový šum.
 */
class BellTemplate(val bins: IntArray, val cells: Array<FloatArray>) {

    fun write(out: OutputStream) {
        DataOutputStream(java.io.BufferedOutputStream(out)).use { o ->
            o.writeInt(bins.size); o.writeInt(cells.size)
            for (b in bins) o.writeInt(b)
            for (c in cells) for (v in c) o.writeFloat(v)
        }
    }

    companion object {
        const val CELL_FRAMES = 4 // 4 × 16 ms = 64 ms
        private const val NEAR = 1     // tón smí ujet o ±1 bin
        private const val BG_FROM = 5  // okolí pro porovnání: 5–12 binů vedle
        private const val BG_TO = 12

        fun read(input: InputStream): BellTemplate {
            val b = ByteBuffer.wrap(input.use { it.readBytes() })
            val nb = b.getInt(); val nc = b.getInt()
            val bins = IntArray(nb) { b.getInt() }
            val cells = Array(nc) { FloatArray(nb) { b.getFloat() } }
            return BellTemplate(bins, cells)
        }

        /** Tónovost vybraných pásem v jednom snímku spektrogramu. */
        fun frameFeature(row: FloatArray, bins: IntArray, out: FloatArray) {
            for (k in bins.indices) {
                val f = bins[k]
                var peak = Float.NEGATIVE_INFINITY
                for (d in -NEAR..NEAR) peak = maxOf(peak, row[f + d])
                var bg = 0f; var n = 0
                for (d in BG_FROM..BG_TO) { bg += row[f - d] + row[f + d]; n += 2 }
                out[k] = peak - bg / n
            }
        }

        /** Buňky (průměr [CELL_FRAMES] snímků) ze snímků from until to. */
        fun cellsOf(raw: Array<FloatArray>, from: Int, to: Int, bins: IntArray): List<FloatArray> {
            val out = ArrayList<FloatArray>()
            val tmp = FloatArray(bins.size)
            var t = from
            while (t + CELL_FRAMES <= to) {
                val acc = FloatArray(bins.size)
                for (k in 0 until CELL_FRAMES) {
                    frameFeature(raw[t + k], bins, tmp)
                    for (i in acc.indices) acc[i] += tmp[i] / CELL_FRAMES
                }
                out += acc; t += CELL_FRAMES
            }
            return out
        }

        /** Vybere pásma, kde jsou zvonky v úvodu nejvýraznější, a spočítá jejich průběh. */
        fun build(raw: Array<FloatArray>, introFrames: Int, bands: Int): BellTemplate {
            val n = minOf(introFrames, raw.size)
            val lo = BG_TO + NEAR + 1
            val hi = minOf(Config.MAX_BIN, raw[0].size - BG_TO - NEAR - 1)
            val avg = FloatArray(raw[0].size)
            for (t in 0 until n) for (f in avg.indices) avg[f] += raw[t][f] / n
            val tone = FloatArray(avg.size)
            val one = IntArray(1)
            for (f in maxOf(lo, Config.MIN_BIN)..hi) {
                one[0] = f; val o = FloatArray(1); frameFeature(avg, one, o); tone[f] = o[0]
            }
            // lokální maxima tónovosti, nejsilnější první, aspoň 3 biny od sebe
            val cand = (maxOf(lo, Config.MIN_BIN)..hi).filter { f ->
                (-3..3).all { d -> d == 0 || f + d !in tone.indices || tone[f + d] <= tone[f] }
            }.sortedByDescending { tone[it] }
            val picked = ArrayList<Int>()
            for (f in cand) {
                if (picked.size >= bands) break
                if (picked.all { kotlin.math.abs(it - f) >= 3 }) picked += f
            }
            val bins = picked.sorted().toIntArray()
            return BellTemplate(bins, cellsOf(raw, 0, n, bins).toTypedArray())
        }
    }
}

/**
 * Hledá průběh úvodních zvonků v posledních sekundách z mikrofonu.
 * Skóre = korelace (−1..1) časového průběhu tónovosti s šablonou při nejlepším posunu.
 * Průměr každého pásma se odečítá, takže rozhoduje jen to, kdy které tóny zní.
 */
class BellDetector(private val tpl: BellTemplate) {
    private val history = ArrayDeque<FloatArray>()
    private val maxCells = tpl.cells.size + 8
    val bins: IntArray get() = tpl.bins

    class Score(val corr: Float, /** pozice v nahrávce na konci okna, ve snímcích */ val position: Int)

    fun reset() = history.clear()

    fun push(cells: List<FloatArray>) {
        for (c in cells) history.addLast(c)
        while (history.size > maxCells) history.removeFirst()
    }

    fun score(): Score {
        val h = history.size
        val minOverlap = Config.BELL_MIN_CELLS
        if (h < minOverlap) return Score(0f, 0)
        val nb = tpl.bins.size
        val tc = tpl.cells.size
        val sx = DoubleArray(nb); val sy = DoubleArray(nb)
        val sxx = DoubleArray(nb); val syy = DoubleArray(nb); val sxy = DoubleArray(nb)
        var best = 0f; var bestP = 0
        // p = index buňky šablony, který odpovídá nejnovější buňce z mikrofonu
        for (p in minOverlap - 1 until tc) {
            val m = minOf(h, p + 1)
            sx.fill(0.0); sy.fill(0.0); sxx.fill(0.0); syy.fill(0.0); sxy.fill(0.0)
            for (i in 0 until m) {
                val q = history[h - 1 - i]
                val t = tpl.cells[p - i]
                for (b in 0 until nb) {
                    val x = q[b].toDouble(); val y = t[b].toDouble()
                    sx[b] += x; sy[b] += y; sxx[b] += x * x; syy[b] += y * y; sxy[b] += x * y
                }
            }
            var num = 0.0; var vx = 0.0; var vy = 0.0
            for (b in 0 until nb) {
                num += sxy[b] - sx[b] * sy[b] / m
                vx += sxx[b] - sx[b] * sx[b] / m
                vy += syy[b] - sy[b] * sy[b] / m
            }
            if (vx < 1e-6 || vy < 1e-6) continue
            val c = (num / sqrt(vx * vy)).toFloat()
            if (c > best) { best = c; bestP = p }
        }
        return Score(best, (bestP + 1) * BellTemplate.CELL_FRAMES)
    }
}
