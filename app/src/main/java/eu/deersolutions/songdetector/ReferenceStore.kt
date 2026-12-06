package eu.deersolutions.songdetector

import android.content.Context
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Otisk skladby je přibalený v assets/reference.bin (vytváří ho tools/make-reference.ps1).
 * Formát: int počet, pak dvojice (int hash, int čas ve snímcích), big-endian;
 * na konci volitelně int počet rychlostí a jejich float hodnoty (varianta k = čas + k × VARIANT_FRAMES).
 */
object ReferenceStore {

    class Info(val hashes: Int, val seconds: Int, val speeds: FloatArray)

    @Volatile private var cached: Map<Int, IntArray>? = null
    @Volatile private var cachedInfo: Info? = null

    fun write(out: OutputStream, lms: List<Fingerprinter.Landmark>, speeds: FloatArray = floatArrayOf(1f)) {
        DataOutputStream(java.io.BufferedOutputStream(out)).use { o ->
            o.writeInt(lms.size)
            for (l in lms) { o.writeInt(l.hash); o.writeInt(l.time) }
            o.writeInt(speeds.size)
            for (s in speeds) o.writeFloat(s)
        }
    }

    fun read(input: InputStream): Pair<Map<Int, IntArray>, Info> {
        val buf = ByteBuffer.wrap(input.use { it.readBytes() }) // big-endian jako DataOutputStream
        val n = buf.getInt()
        val hashes = IntArray(n); val times = IntArray(n)
        val counts = HashMap<Int, Int>(n)
        var maxT = 0
        for (k in 0 until n) {
            hashes[k] = buf.getInt(); times[k] = buf.getInt()
            counts[hashes[k]] = (counts[hashes[k]] ?: 0) + 1
            val local = times[k] % Config.VARIANT_FRAMES
            if (times[k] < Config.VARIANT_FRAMES && local > maxT) maxT = local
        }
        val out = HashMap<Int, IntArray>(counts.size * 2)
        val fill = HashMap<Int, Int>(counts.size * 2)
        for (k in 0 until n) {
            val h = hashes[k]
            val arr = out.getOrPut(h) { IntArray(counts[h]!!) }
            val i = fill[h] ?: 0
            arr[i] = times[k]; fill[h] = i + 1
        }
        val speeds = if (buf.remaining() >= 4) FloatArray(buf.getInt()) { buf.getFloat() } else floatArrayOf(1f)
        return out to Info(n, (maxT * Config.FRAME_S).toInt(), speeds)
    }

    /** Null, když v APK otisk chybí (nebyl vytvořen před buildem). */
    @Synchronized fun load(ctx: Context): Map<Int, IntArray>? {
        cached?.let { return it }
        val r = try {
            read(ctx.assets.open(Config.REFERENCE_ASSET))
        } catch (e: java.io.IOException) {
            return null
        }
        cachedBells = try {
            BellTemplate.read(ctx.assets.open(Config.BELLS_ASSET))
        } catch (e: java.io.IOException) { null }
        cachedChroma = try {
            ChromaTemplate.read(ctx.assets.open(Config.CHROMA_ASSET))
        } catch (e: java.io.IOException) { null }
        cached = r.first; cachedInfo = r.second
        return r.first
    }

    @Volatile private var cachedBells: BellTemplate? = null

    /** Šablona úvodních zvonků; null, když v APK chybí. Načte se spolu s otiskem. */
    fun bells(): BellTemplate? = cachedBells

    @Volatile private var cachedChroma: ChromaTemplate? = null

    /** Harmonický otisk; null, když v APK chybí. */
    fun chroma(): ChromaTemplate? = cachedChroma

    fun speeds(): FloatArray = cachedInfo?.speeds ?: floatArrayOf(1f)

    @Volatile var missing = false
        private set

    /** Načte otisk, pokud ještě není v paměti. Volat mimo hlavní vlákno. */
    fun preload(ctx: Context) { if (load(ctx) == null) missing = true }

    val isLoaded: Boolean get() = cached != null

    /** Neblokuje: null, dokud otisk není načtený (nebo když chybí). */
    fun info(): Info? = cachedInfo
}
