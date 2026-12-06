package eu.deersolutions.songdetector

/** Převzorkování bez závislostí na Androidu (používá ho i nástroj pro tvorbu otisku). */
object Resampler {
    /**
     * Klouzavý průměr přes jeden výstupní vzorek (hrubá dolní propust proti aliasingu),
     * pak lineární interpolace.
     */
    fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || x.isEmpty()) return x
        val ratio = from.toDouble() / to
        val src = if (ratio > 1.5) boxcar(x, ratio.toInt()) else x
        val n = (src.size / ratio).toInt()
        return FloatArray(n) { i ->
            val pos = i * ratio
            val i0 = pos.toInt()
            val i1 = minOf(i0 + 1, src.size - 1)
            val frac = (pos - i0).toFloat()
            src[i0] * (1 - frac) + src[i1] * frac
        }
    }

    private fun boxcar(x: FloatArray, w: Int): FloatArray {
        val out = FloatArray(x.size)
        var acc = 0f
        for (i in x.indices) {
            acc += x[i]
            if (i >= w) acc -= x[i - w]
            out[i] = acc / minOf(i + 1, w)
        }
        return out
    }
}
