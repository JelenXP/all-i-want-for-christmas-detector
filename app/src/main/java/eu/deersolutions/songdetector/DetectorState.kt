package eu.deersolutions.songdetector

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/** Sdílený stav mezi službou a obrazovkou. Posluchači se volají na hlavním vlákně. */
object DetectorState {
    enum class Phase { STOPPED, WARMING_UP, LISTENING, SILENCE, COOLDOWN }

    /** Hodnota v historii pro okno, které se nepočítalo (ticho, pauza po nálezu). */
    const val NO_SCORE = -1
    const val HISTORY = 80 // 80 kroků × 0,256 s ≈ 20 s
    /** Hodnoty v historii jsou procenta výchozího prahu (100 = výchozí práh). */
    const val DEFAULT_LEVEL = 100

    /**
     * Práh nastavený uživatelem jako celé skóre (výchozí [Config.MIN_MATCHES]).
     * Práh pro úvod se posouvá ve stejném poměru.
     */
    const val MIN_STEP = 3
    const val MAX_STEP = 25
    @Volatile var thresholdStep = Config.MIN_MATCHES
        private set
    val thresholdFactor: Float get() = thresholdStep.toFloat() / Config.MIN_MATCHES
    /** Práh v jednotkách grafu (procenta výchozího prahu). */
    val thresholdLevel: Int get() = thresholdStep * DEFAULT_LEVEL / Config.MIN_MATCHES

    fun loadThreshold(ctx: Context) {
        thresholdStep = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt("thresholdStep", Config.MIN_MATCHES).coerceIn(MIN_STEP, MAX_STEP)
    }

    fun setThreshold(ctx: Context, step: Int) {
        thresholdStep = step.coerceIn(MIN_STEP, MAX_STEP)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("thresholdStep", thresholdStep).apply()
    }

    class Snapshot(
        val phase: Phase,
        val scores: IntArray,
        val lastHitAt: Long,
        val lastHitScore: Int,
        val lastHitPos: Int,
        val cooldownUntil: Long,
    )

    private const val PREFS = "detector"
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    private var phase = Phase.STOPPED
    private val history = IntArray(HISTORY) { NO_SCORE }
    private var count = 0
    private var cooldownUntil = 0L

    /** Služba právě zachytává zvuk přehrávaný telefonem. */
    @Volatile var capturing = false
        private set

    fun setCapturing(on: Boolean) { capturing = on; notifyListeners() }

    @Synchronized fun setPhase(p: Phase) {
        phase = p
        if (p == Phase.STOPPED || p == Phase.WARMING_UP) { history.fill(NO_SCORE); count = 0 }
        if (p == Phase.STOPPED) capturing = false
        notifyListeners()
    }

    @Synchronized fun push(score: Int, p: Phase) {
        System.arraycopy(history, 1, history, 0, HISTORY - 1)
        history[HISTORY - 1] = score
        count = minOf(HISTORY, count + 1)
        phase = p
        notifyListeners()
    }

    @Synchronized fun hit(ctx: Context, m: Detector.Result, wallClock: Long, cooldownEnd: Long) {
        cooldownUntil = cooldownEnd
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("lastHitAt", wallClock).putInt("lastHitScore", m.score)
            .putInt("lastHitPos", m.positionSeconds).apply()
    }

    @Synchronized fun snapshot(ctx: Context): Snapshot {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(
            phase,
            history.copyOfRange(HISTORY - count, HISTORY),
            p.getLong("lastHitAt", 0L),
            p.getInt("lastHitScore", 0),
            p.getInt("lastHitPos", 0),
            cooldownUntil,
        )
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun notifyListeners() {
        main.post { listeners.forEach { it() } }
    }
}
