package eu.deersolutions.songdetector

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln

object Fingerprinter {
    data class Peak(val t: Int, val f: Int)
    data class Landmark(val hash: Int, val time: Int)

    private val window = FloatArray(Config.FFT_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (Config.FFT_SIZE - 1))).toFloat()
    }

    /** Log výkonové spektrum bez úprav (používá ho i detektor zvonků). */
    fun spectrogramRaw(x: FloatArray): Array<FloatArray> {
        val n = Config.FFT_SIZE
        if (x.size < n) return emptyArray()
        val frames = (x.size - n) / Config.HOP + 1
        val re = FloatArray(n)
        val im = FloatArray(n)
        return Array(frames) { t ->
            val off = t * Config.HOP
            for (i in 0 until n) { re[i] = x[off + i] * window[i]; im[i] = 0f }
            Fft.fft(re, im)
            FloatArray(n / 2) { k -> ln(1e-9f + re[k] * re[k] + im[k] * im[k]) }
        }
    }

    fun spectrogram(x: FloatArray): Array<FloatArray> = prepare(spectrogramRaw(x))

    /** Kopie surového spektrogramu připravená pro hledání špiček. */
    private fun prepare(raw: Array<FloatArray>): Array<FloatArray> =
        Array(raw.size) { raw[it].copyOf() }.also { if (Config.WHITEN) whiten(it) }

    /** Od každého pásma odečte jeho klouzavý průměr v čase (±WHITEN_RADIUS snímků). */
    private fun whiten(s: Array<FloatArray>) {
        if (s.isEmpty()) return
        val r = Config.WHITEN_RADIUS
        val n = s.size
        val col = FloatArray(n)
        val pre = DoubleArray(n + 1)
        for (f in Config.MIN_BIN - Config.PEAK_F..minOf(s[0].size - 1, Config.MAX_BIN + Config.PEAK_F)) {
            if (f < 0) continue
            for (t in 0 until n) { col[t] = s[t][f]; pre[t + 1] = pre[t] + col[t] }
            for (t in 0 until n) {
                val a = maxOf(0, t - r); val b = minOf(n, t + r + 1)
                s[t][f] = col[t] - ((pre[b] - pre[a]) / (b - a)).toFloat()
            }
        }
    }

    fun peaks(s: Array<FloatArray>): List<Peak> {
        val out = ArrayList<Peak>()
        val cand = ArrayList<Pair<Int, Float>>()
        for (t in s.indices) {
            val row = s[t]
            // práh relativní ke snímku → stejné chování pro referenci i 2s dotaz
            var sum = 0f
            for (f in Config.MIN_BIN..Config.MAX_BIN) sum += row[f]
            val thr = sum / (Config.MAX_BIN - Config.MIN_BIN + 1) + Config.PEAK_ABOVE_MEAN

            cand.clear()
            for (f in Config.MIN_BIN..Config.MAX_BIN) {
                val v = row[f]
                if (v >= thr && isLocalMax(s, t, f, v)) cand.add(f to v)
            }
            cand.sortByDescending { it.second }
            for (c in cand.take(Config.MAX_PEAKS_PER_FRAME)) out.add(Peak(t, c.first))
        }
        return out // seřazeno podle t
    }

    private fun isLocalMax(s: Array<FloatArray>, t: Int, f: Int, v: Float): Boolean {
        for (dt in -Config.PEAK_T..Config.PEAK_T) {
            val tt = t + dt
            if (tt < 0 || tt >= s.size) continue
            val row = s[tt]
            for (df in -Config.PEAK_F..Config.PEAK_F) {
                if (dt == 0 && df == 0) continue
                val ff = f + df
                if (ff < 0 || ff >= row.size) continue
                if (row[ff] > v) return false
            }
        }
        return true
    }

    fun landmarks(x: FloatArray): List<Landmark> = landmarksFromRaw(spectrogramRaw(x))

    fun landmarksFromRaw(raw: Array<FloatArray>): List<Landmark> {
        val p = peaks(prepare(raw))
        val out = ArrayList<Landmark>()
        for (i in p.indices) {
            val a = p[i]
            var fan = 0
            var j = i + 1
            while (j < p.size && fan < Config.FAN_OUT) {
                val b = p[j]
                val dt = b.t - a.t
                if (dt > Config.TARGET_DT_MAX) break
                if (dt >= Config.TARGET_DT_MIN && abs(b.f - a.f) <= Config.TARGET_DF) {
                    val hash = (a.f shl 15) or (b.f shl 6) or dt
                    out.add(Landmark(hash, a.t))
                    fan++
                }
                j++
            }
        }
        return out
    }
}
