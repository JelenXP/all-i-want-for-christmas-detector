package eu.deersolutions.songdetector

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.util.Log

/** Zvuk, který přehrává sám telefon: zachytávání a ztlumení. */
object PhoneAudio {
    private const val TAG = "SongDetector"

    fun muteEnabled(ctx: Context) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).getBoolean("muteOnPhone", false)

    fun setMuteEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).edit().putBoolean("muteOnPhone", on).apply()

    /** Navíc poslouchat zvuk telefonu přes záznam obrazovky (ptá se při každém spuštění hlídání). */
    fun captureEnabled(ctx: Context) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).getBoolean("useCapture", false)

    fun setCaptureEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences("detector", Context.MODE_PRIVATE).edit().putBoolean("useCapture", on).apply()

    fun notificationAccess(ctx: Context) =
        androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    fun accessibilityOn(ctx: Context): Boolean {
        val cn = android.content.ComponentName(ctx, ScreenWatcher::class.java).flattenToString()
        val list = android.provider.Settings.Secure.getString(
            ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.equals(cn, ignoreCase = true) }
    }

    /** Přehrává teď telefon nějaká média (Instagram, YouTube, hudba…)? */
    fun isPlaying(ctx: Context): Boolean = ctx.getSystemService(AudioManager::class.java).isMusicActive

    /** Média ztlumila tahle aplikace (ne uživatel), takže je smí zase pustit. */
    @Volatile var mutedByApp = false
        private set

    /** Ztlumí hlasitost médií. Vrátí ji hlasitostní tlačítko. */
    fun mute(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java)
        try {
            if (!isMuted(ctx)) mutedByApp = true
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        } catch (e: SecurityException) {
            // režim Nerušit může změnu hlasitosti zakázat
            Log.w(TAG, "ztlumení selhalo", e)
        }
    }

    /** Média jsou ztlumená nebo na nule. */
    fun isMuted(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    fun unmute(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java)
        try {
            mutedByApp = false
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "zrušení ztlumení selhalo", e)
        }
    }

    private var lastTitleNotice = 0L

    /** Upozornění, že skladba byla zastavena nebo ztlumena podle názvu (ne častěji než [cooldownMs]). */
    @Synchronized fun noticeTitle(ctx: Context, what: String, cooldownMs: Long = 60_000) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastTitleNotice != 0L && now - lastTitleNotice < cooldownMs) return
        lastTitleNotice = now
        Notifications.notifyBlocked(ctx, what)
    }

    /**
     * AudioRecord se zvukem ostatních aplikací (Android 10+). Aplikace, které zachytávání zakazují,
     * v něm chybí; ty pokryje mikrofon. Vrací záznam a jeho vzorkovací frekvenci.
     */
    @SuppressLint("MissingPermission") // RECORD_AUDIO kontroluje MainActivity
    fun captureRecord(projection: MediaProjection): Pair<AudioRecord, Int>? {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        for (sr in intArrayOf(Config.SR, 48_000, 44_100)) {
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(maxOf(min, sr / 2 * 2))
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "zachytávání při $sr Hz nejde", e); null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec to sr
            rec?.release()
        }
        return null
    }
}
