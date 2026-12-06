package eu.deersolutions.songdetector

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlin.concurrent.thread

/**
 * Hlídá mikrofon a volitelně i zvuk, který přehrává sám telefon (zachytávání přes záznam
 * obrazovky). Když skladbu hraje telefon a uživatel to zapnul, ztlumí média.
 */
class DetectorService : Service() {

    // jazyk aplikace i v oznámeních na Androidu 12 a starším
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    @Volatile private var running = false
    @Volatile private var capturing = false
    private var micThread: Thread? = null
    private var captureThread: Thread? = null
    private var projection: MediaProjection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var ref: Map<Int, IntArray>? = null

    /** Čas posledního upozornění; během pauzy po něm se neupozorňuje znovu. */
    @Volatile private var lastNotify = -Config.COOLDOWN_MS

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_CAPTURE_OFF -> { stopCapture(); return START_STICKY }
        }
        val consent = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_CONSENT, Intent::class.java) }
        if (running && consent == null) return START_STICKY

        Notifications.createChannels(this)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (consent != null) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        try {
            ServiceCompat.startForeground(this, Notifications.SERVICE_ID, Notifications.serviceNotification(this), type)
        } catch (e: Exception) {
            // typicky: pokus o start z pozadí (Android 14+) → je nutné otevřít aplikaci
            Log.e(TAG, "startForeground selhal", e)
            if (!running) stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            DetectorState.loadThreshold(this)
            val r = ReferenceStore.load(this)
            if (r == null) { stopSelf(); return START_NOT_STICKY }
            ref = r
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "songdetector:listen")
                .apply { acquire() }
            running = true
            DetectorState.setPhase(DetectorState.Phase.WARMING_UP)
            micThread = thread(name = "detector-mic") { micLoop() }
        }
        if (consent != null) startCapture(intent.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED), consent)
        return START_STICKY
    }

    // ---------- mikrofon ----------

    @SuppressLint("MissingPermission") // oprávnění se kontroluje v MainActivity
    private fun micLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            Config.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // UNPROCESSED / VOICE_RECOGNITION: bez potlačení šumu a AGC, které hudbu z reproduktoru ořezávají
        val am = getSystemService(android.media.AudioManager::class.java)
        val source = if (am.getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
            MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val rec = AudioRecord(
            source, Config.SR,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, Config.STEP * 2 * 2)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord se nepodařilo inicializovat")
            rec.release(); stopSelf(); return
        }
        val detector = Detector(ref!!, ReferenceStore.bells(), ReferenceStore.speeds(), ReferenceStore.chroma())
        val ok = pump(rec, Config.SR, { running }) { samples ->
            val now = SystemClock.elapsedRealtime()
            // po upozornění se pauzuje; dál se hlídá jen kvůli ztlumení, když hraje sám telefon
            val pause = now - lastNotify < Config.COOLDOWN_MS
            if (pause && !(PhoneAudio.muteEnabled(this) && PhoneAudio.isPlaying(this))) {
                DetectorState.push(DetectorState.NO_SCORE, DetectorState.Phase.COOLDOWN); return@pump
            }
            val r = detector.feed(samples)
            when {
                !r.ready -> return@pump
                r.silent && r.score == 0 -> {
                    DetectorState.push(DetectorState.NO_SCORE,
                        if (pause) DetectorState.Phase.COOLDOWN else DetectorState.Phase.SILENCE)
                    return@pump
                }
            }
            Log.d(TAG, "mic score=${r.score} intro=${r.introScore} bells=${"%.2f".format(r.bellCorr)} chroma=${"%.2f".format(r.chromaCorr)}@${"%.2f".format(r.chromaSpeed)} level=${"%.2f".format(r.level)} pos=${r.positionSeconds}s chromaMs=${detector.chromaMs}")
            if (!pause) Calibration.onLevel(this, (r.exactLevel * 100).toInt())
            DetectorState.push(if (pause) DetectorState.NO_SCORE else (r.level * 100).toInt(),
                if (pause) DetectorState.Phase.COOLDOWN else DetectorState.Phase.LISTENING)
            if (r.hitAt(DetectorState.thresholdFactor)) {
                onHit(r, fromPhone = false)
                detector.reset()
            }
        }
        // ukončeno chybou čtení (např. mikrofon převzala jiná aplikace)
        if (!ok && running) stopSelf()
    }

    // ---------- zvuk z telefonu ----------

    private fun startCapture(resultCode: Int, consent: Intent) {
        stopCapture()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = try { mpm.getMediaProjection(resultCode, consent) } catch (e: Exception) {
            Log.e(TAG, "MediaProjection nejde", e); null
        } ?: return
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // uživatel záznam ukončil (lišta, zamčení…); mikrofon hlídá dál
                capturing = false
                DetectorState.setCapturing(false)
            }
        }, Handler(Looper.getMainLooper()))
        val got = PhoneAudio.captureRecord(p)
        if (got == null) { p.stop(); return }
        projection = p
        capturing = true
        DetectorState.setCapturing(true)
        captureThread = thread(name = "detector-phone") {
            val (rec, sr) = got
            val detector = Detector(ref!!, ReferenceStore.bells(), ReferenceStore.speeds(), ReferenceStore.chroma())
            pump(rec, sr, { running && capturing }) { samples ->
                val r = detector.feed(samples)
                if (r.ready && !r.silent && r.level > 0.3f)
                    Log.d(TAG, "phone score=${r.score} bells=${"%.2f".format(r.bellCorr)} chroma=${"%.2f".format(r.chromaCorr)}@${"%.2f".format(r.chromaSpeed)} level=${"%.2f".format(r.level)} pos=${r.positionSeconds}s")
                if (r.ready && r.hitAt(DetectorState.thresholdFactor)) {
                    onHit(r, fromPhone = true)
                    detector.reset()
                }
            }
        }
    }

    private fun stopCapture() {
        capturing = false
        captureThread?.join(1000); captureThread = null
        projection?.stop(); projection = null
        DetectorState.setCapturing(false)
    }

    // ---------- společné ----------

    /** Čte záznam po krocích [Config.STEP] vzorků 16 kHz. Vrací false při chybě čtení. */
    private fun pump(rec: AudioRecord, sr: Int, alive: () -> Boolean, step: (FloatArray) -> Unit): Boolean {
        val block = if (sr == Config.SR) Config.STEP else sr / 4
        val raw = ShortArray(block)
        val acc = FloatArray(Config.STEP * 4)
        var accN = 0
        val samples = FloatArray(Config.STEP)
        rec.startRecording()
        try {
            while (alive()) {
                var read = 0
                while (read < block && alive()) {
                    val r = rec.read(raw, read, block - read)
                    if (r < 0) { Log.e(TAG, "AudioRecord.read = $r"); return false }
                    read += r
                }
                if (!alive()) break
                var x = FloatArray(block) { raw[it] / 32768f }
                if (sr != Config.SR) x = Resampler.resample(x, sr, Config.SR)
                System.arraycopy(x, 0, acc, accN, x.size); accN += x.size
                while (accN >= Config.STEP) {
                    System.arraycopy(acc, 0, samples, 0, Config.STEP)
                    System.arraycopy(acc, Config.STEP, acc, 0, accN - Config.STEP)
                    accN -= Config.STEP
                    step(samples)
                }
            }
            return true
        } finally {
            rec.stop(); rec.release()
        }
    }

    @Synchronized private fun onHit(r: Detector.Result, fromPhone: Boolean) {
        // ztlumit, jen když zvuk opravdu jde z telefonu
        Calibration.onHit()
        val muted = PhoneAudio.muteEnabled(this) && (fromPhone || PhoneAudio.isPlaying(this))
        if (muted) PhoneAudio.mute(this)
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "nález (${if (fromPhone) "telefon" else "mikrofon"}), ztlumeno=$muted")
        if (now - lastNotify < Config.COOLDOWN_MS) return
        lastNotify = now
        Notifications.vibrate(this)
        Notifications.notifyHit(this, r, muted)
        val wall = System.currentTimeMillis()
        DetectorState.hit(this, r, wall, wall + Config.COOLDOWN_MS)
    }

    override fun onDestroy() {
        running = false
        stopCapture()
        micThread?.join(1000)
        Calibration.flush(this)
        wakeLock?.let { if (it.isHeld) it.release() }
        DetectorState.setPhase(DetectorState.Phase.STOPPED)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "eu.deersolutions.songdetector.STOP"
        const val ACTION_CAPTURE_OFF = "eu.deersolutions.songdetector.CAPTURE_OFF"
        const val EXTRA_RESULT = "projectionResult"
        const val EXTRA_CONSENT = "projectionConsent"
        private const val TAG = "SongDetector"

        /** Na Androidu 14+ lze zvolit „celou obrazovku“ rovnou; jen ta dává zvuk všech aplikací. */
        fun consentIntent(mpm: MediaProjectionManager): Intent =
            if (Build.VERSION.SDK_INT >= 34)
                mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
    }
}
