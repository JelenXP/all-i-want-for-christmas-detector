package eu.deersolutions.songdetector

import android.content.Context
import kotlin.math.ceil

/**
 * Kalibrace prahu podle okolí: během hlídání si pamatuje nejvyšší úroveň shody, když skladba nehrála.
 * Úrovně se započítají až po minutě bez nálezu, takže samotná skladba (a dojezd po ní) se nepočítá.
 * Ukládá se po hodinách, nejvýš za posledních 7 dní.
 */
object Calibration {
    private const val PREFS = "calibration"
    private const val KEY = "hours"
    /** Kolik kroků (≈ 60 s) čekat, než se úroveň započítá. */
    private const val HOLD = 240
    private const val KEEP_HOURS = 7 * 24
    /** Kolik hodin hlídání je potřeba, než aplikace práh doporučí. */
    const val MIN_HOURS = 2f
    /** Rezerva nad nejvyšší náhodnou shodou, stejná jako v testu Evaluate (+3 body skóre). */
    private const val MARGIN = 3

    private class Bucket(val hour: Long, var max: Int, var count: Int)

    private val pending = ArrayDeque<Int>()
    private var buckets: MutableList<Bucket>? = null
    private var dirty = 0

    class Stats(val hours: Float, val maxPct: Int, val suggestedStep: Int)

    /** Úroveň jednoho kroku v procentech výchozího prahu (jako graf). */
    @Synchronized fun onLevel(ctx: Context, pct: Int) {
        pending.addLast(pct)
        if (pending.size <= HOLD) return
        val v = pending.removeFirst()
        val list = load(ctx)
        val hour = System.currentTimeMillis() / 3_600_000
        val b = list.lastOrNull()?.takeIf { it.hour == hour } ?: Bucket(hour, 0, 0).also { list += it }
        b.max = maxOf(b.max, v); b.count++
        while (list.size > KEEP_HOURS) list.removeAt(0)
        if (++dirty >= 60) save(ctx)
    }

    /** Nález: posledních ~60 s mohla už hrát skladba, proto se zahodí. */
    @Synchronized fun onHit() { pending.clear() }

    /** Konec hlídání: nevyřízené úrovně se zahodí (nevíme, co následovalo) a stav se uloží. */
    @Synchronized fun flush(ctx: Context) { pending.clear(); save(ctx) }

    @Synchronized fun stats(ctx: Context): Stats? {
        val list = load(ctx)
        val steps = list.sumOf { it.count }
        val hours = steps * Config.STEP.toFloat() / Config.SR / 3600f
        if (hours < MIN_HOURS) return null
        val maxPct = list.maxOf { it.max }
        val step = (ceil(maxPct * Config.MIN_MATCHES / 100.0).toInt() + MARGIN)
            .coerceIn(DetectorState.MIN_STEP, DetectorState.MAX_STEP)
        return Stats(hours, maxPct, step)
    }

    /** Odhad, kolik hodin hlídání už je nasbíráno (i pod [MIN_HOURS]). */
    @Synchronized fun hours(ctx: Context): Float =
        load(ctx).sumOf { it.count } * Config.STEP.toFloat() / Config.SR / 3600f

    @Synchronized fun reset(ctx: Context) {
        pending.clear(); buckets = mutableListOf(); save(ctx)
    }

    private fun load(ctx: Context): MutableList<Bucket> {
        buckets?.let { return it }
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
        val list = raw.split(';').mapNotNull { e ->
            val p = e.split(':'); if (p.size != 3) null
            else Bucket(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toIntOrNull() ?: 0, p[2].toIntOrNull() ?: 0)
        }.toMutableList()
        buckets = list
        return list
    }

    private fun save(ctx: Context) {
        dirty = 0
        val list = buckets ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, list.joinToString(";") { "${it.hour}:${it.max}:${it.count}" }).apply()
    }
}
