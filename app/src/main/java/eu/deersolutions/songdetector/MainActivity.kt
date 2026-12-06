package eu.deersolutions.songdetector

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Date
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private lateinit var countdown: TextView
    private lateinit var refName: TextView
    private lateinit var refMeta: TextView
    private lateinit var dot: View
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var scores: ScoreView
    private lateinit var toggle: Button
    private lateinit var error: TextView
    private lateinit var batteryRow: View
    private lateinit var resetThreshold: TextView
    private lateinit var muteSwitch: Switch
    private lateinit var muteInfo: TextView
    private lateinit var muteOptions: View
    private lateinit var updateCard: View
    private lateinit var updateTitle: TextView
    private lateinit var updateText: TextView
    private lateinit var updateButton: Button
    private lateinit var updateSwitch: Switch
    private lateinit var updateInfo: TextView
    private lateinit var calibInfo: TextView
    private lateinit var calibApply: TextView
    private lateinit var notifLink: TextView
    private lateinit var a11yLink: TextView
    private lateinit var restrictedHint: View
    private lateinit var captureSwitch: Switch

    private val onState: () -> Unit = { render() }

    private val perms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) startWithConsent()
        else showError("Bez přístupu k mikrofonu nemůžu hlídat. Povol ho v nastavení aplikace.")
    }

    /** Souhlas se záznamem obrazovky; aplikace z něj používá jen zvuk. */
    private val consent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val ok = res.resultCode == Activity.RESULT_OK && res.data != null
        if (!ok && !isRunning())
            showError("Záznam obrazovky jsi nepovolil, hlídám bez něj.")
        startDetector(if (ok) res else null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val content = findViewById<View>(R.id.content)
        val padTop = content.paddingTop
        val padBottom = content.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            content.updatePadding(top = padTop + bars.top, bottom = padBottom + bars.bottom)
            insets
        }

        countdown = findViewById(R.id.countdown)
        refName = findViewById(R.id.refName)
        refMeta = findViewById(R.id.refMeta)
        dot = findViewById(R.id.dot)
        status = findViewById(R.id.status)
        statusDetail = findViewById(R.id.statusDetail)
        scores = findViewById(R.id.scores)
        toggle = findViewById(R.id.toggle)
        error = findViewById(R.id.error)
        batteryRow = findViewById(R.id.batteryRow)
        resetThreshold = findViewById(R.id.resetThreshold)
        muteSwitch = findViewById(R.id.muteSwitch)
        muteInfo = findViewById(R.id.muteInfo)

        muteOptions = findViewById(R.id.muteOptions)
        calibInfo = findViewById(R.id.calibInfo)
        calibApply = findViewById(R.id.calibApply)
        calibApply.setOnClickListener {
            val st = Calibration.stats(this) ?: return@setOnClickListener
            DetectorState.setThreshold(this, st.suggestedStep)
            scores.setThresholdStep(st.suggestedStep)
            renderThreshold(st.suggestedStep)
            render()
        }
        notifLink = findViewById(R.id.notifLink)
        a11yLink = findViewById(R.id.a11yLink)
        restrictedHint = findViewById(R.id.restrictedHint)
        captureSwitch = findViewById(R.id.captureSwitch)

        muteSwitch.isChecked = PhoneAudio.muteEnabled(this)
        muteSwitch.setOnCheckedChangeListener { _, on ->
            PhoneAudio.setMuteEnabled(this, on)
            hideError()
            if (isRunning()) {
                if (on && PhoneAudio.captureEnabled(this)) askConsent()
                if (!on) captureOff()
            }
            render()
        }
        captureSwitch.isChecked = PhoneAudio.captureEnabled(this)
        captureSwitch.setOnCheckedChangeListener { _, on ->
            PhoneAudio.setCaptureEnabled(this, on)
            hideError()
            if (isRunning()) { if (on) askConsent() else captureOff() }
            render()
        }
        notifLink.setOnClickListener { openNotificationAccess() }
        a11yLink.setOnClickListener { openAccessibility() }

        DetectorState.loadThreshold(this)
        scores.setThresholdStep(DetectorState.thresholdStep)
        scores.onThresholdChange = { step, done ->
            // služba čte práh průběžně, takže změna platí hned
            if (done) DetectorState.setThreshold(this, step)
            renderThreshold(step)
            render()
        }
        resetThreshold.setOnClickListener {
            DetectorState.setThreshold(this, Config.MIN_MATCHES)
            scores.setThresholdStep(Config.MIN_MATCHES)
            renderThreshold(Config.MIN_MATCHES)
        }
        renderThreshold(DetectorState.thresholdStep)

        toggle.setOnClickListener {
            hideError()
            if (isRunning()) stopService(Intent(this, DetectorService::class.java))
            else requestAndStart()
        }
        findViewById<View>(R.id.batteryLink).setOnClickListener { requestBatteryExemption() }

        updateCard = findViewById(R.id.updateCard)
        updateTitle = findViewById(R.id.updateTitle)
        updateText = findViewById(R.id.updateText)
        updateButton = findViewById(R.id.updateButton)
        updateSwitch = findViewById(R.id.updateSwitch)
        updateInfo = findViewById(R.id.updateInfo)
        updateSwitch.isChecked = Updater.enabled(this)
        renderUpdateInfo()
        updateSwitch.setOnCheckedChangeListener { _, on ->
            Updater.setEnabled(this, on)
            renderUpdateInfo()
            if (on) checkUpdate() else updateCard.visibility = View.GONE
        }
        // jen když aplikaci otevře uživatel (ne po otočení obrazovky ani na pozadí)
        if (savedInstanceState == null && Updater.enabled(this)) checkUpdate()

        if (!ReferenceStore.isLoaded) thread(name = "reference") {
            ReferenceStore.preload(applicationContext)
            runOnUiThread { render() }
        }
    }

    override fun onStart() {
        super.onStart()
        DetectorState.addListener(onState)
        render()
    }

    override fun onResume() {
        super.onResume()
        renderCountdown()
        render()
        val pm = getSystemService(PowerManager::class.java)
        batteryRow.visibility =
            if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE
    }

    override fun onStop() {
        DetectorState.removeListener(onState)
        super.onStop()
    }

    private fun isRunning() = DetectorState.snapshot(this).phase != DetectorState.Phase.STOPPED

    private fun render() {
        val s = DetectorState.snapshot(this)
        val running = s.phase != DetectorState.Phase.STOPPED
        val ref = ReferenceStore.info()

        refName.text = Config.SONG_TITLE
        refMeta.text = when {
            ref != null ->
                "Otisk celé nahrávky, ${Notifications.position(ref.seconds)}. Poznám jen originál, ne cover ani živé provedení."
            ReferenceStore.missing ->
                "V aplikaci chybí otisk skladby. Vytvoř ho skriptem tools/make-reference.ps1 a aplikaci sestav znovu."
            else -> "Načítám otisk skladby…"
        }

        val last = s.scores.lastOrNull()
        status.text = when (s.phase) {
            DetectorState.Phase.STOPPED -> "Zastaveno"
            DetectorState.Phase.WARMING_UP -> "Spouštím"
            DetectorState.Phase.LISTENING -> "Hlídám"
            DetectorState.Phase.SILENCE -> "Ticho"
            DetectorState.Phase.COOLDOWN -> "Skladba zazněla"
        }
        statusDetail.text = when (s.phase) {
            DetectorState.Phase.STOPPED ->
                if (s.lastHitAt > 0) "Naposledy ${formatWhen(s.lastHitAt)}, nahrávka byla na ${Notifications.position(s.lastHitPos)}"
                else "Spusť hlídání a nech telefon u sebe"
            DetectorState.Phase.WARMING_UP -> "Nahrávám první 2 s, pak začnu porovnávat"
            DetectorState.Phase.LISTENING ->
                "Shoda ${(last ?: 0) * Config.MIN_MATCHES / DetectorState.thresholdStep} % prahu"
            DetectorState.Phase.SILENCE -> "Kolem je ticho, čekám na zvuk"
            DetectorState.Phase.COOLDOWN ->
                "Zachyceno ${formatWhen(s.lastHitAt)} na ${Notifications.position(s.lastHitPos)}. Znovu hlídám od ${formatClock(s.cooldownUntil)}"
        }
        dot.backgroundTintList = ContextCompat.getColorStateList(
            this, if (running) R.color.accent else R.color.bar)
        scores.setScores(s.scores)

        toggle.text = if (running) "Přestat hlídat" else "Začít hlídat"
        toggle.isEnabled = running || ref != null

        renderCalibration()

        val on = muteSwitch.isChecked
        muteOptions.visibility = if (on) View.VISIBLE else View.GONE
        val notif = PhoneAudio.notificationAccess(this)
        val a11y = PhoneAudio.accessibilityOn(this)
        setLink(notifLink, notif, "Povolit přístup k notifikacím")
        setLink(a11yLink, a11y, "Zapnout v nastavení přístupnosti")
        restrictedHint.visibility = if (notif && a11y) View.GONE else View.VISIBLE
        muteInfo.text = when {
            !on -> "Když skladbu pustí Instagram, YouTube nebo jiná aplikace, zastavím ji nebo ztlumím dřív, než zazní zpěv."
            DetectorState.capturing ->
                "Slyším i přímo zvuk telefonu, skladbu poznám zhruba do sekundy."
            else ->
                "Při hlídání ztlumím i tehdy, když skladbu z reproduktoru telefonu chytí mikrofon."
        }
    }

    private var calibCheckedAt = 0L

    private fun renderCalibration() {
        // statistiky se mění pomalu; render běží 4× za sekundu
        val now = android.os.SystemClock.uptimeMillis()
        if (calibCheckedAt != 0L && now - calibCheckedAt < 10_000) return
        calibCheckedAt = now
        val st = Calibration.stats(this)
        if (st == null) {
            val h = Calibration.hours(this)
            calibInfo.text = "Práh podle okolí doporučím po ${Calibration.MIN_HOURS.toInt()} h hlídání, zatím %.1f h.".format(h)
            calibApply.visibility = View.GONE
            return
        }
        val cur = DetectorState.thresholdStep
        calibInfo.text = "Za %.0f h hlídání byla nejvyšší náhodná shoda %d %% výchozího prahu. ".format(st.hours, st.maxPct) +
            if (st.suggestedStep == cur) "Práh $cur tomu odpovídá."
            else "Doporučený práh je ${st.suggestedStep}, aby nehlásilo planě a přitom chytalo co nejdřív."
        calibApply.text = "Použít práh ${st.suggestedStep}"
        calibApply.visibility = if (st.suggestedStep == cur) View.GONE else View.VISIBLE
    }

    private fun renderThreshold(step: Int) {
        calibCheckedAt = 0L
        resetThreshold.visibility = if (step == Config.MIN_MATCHES) View.GONE else View.VISIBLE
        resetThreshold.text = "Vrátit výchozí práh ${Config.MIN_MATCHES}"
    }

    private fun renderCountdown() {
        val today = LocalDate.now()
        val days = ChronoUnit.DAYS.between(today, LocalDate.of(today.year, 12, 24))
        countdown.text = when {
            today.monthValue != 12 || days < 0 -> "Hra běží od 1. do 24. prosince"
            days == 0L -> "Dnes je Štědrý den, vydrž do večera"
            days == 1L -> "Do Štědrého dne zbývá 1 den"
            days in 2..4 -> "Do Štědrého dne zbývají $days dny"
            else -> "Do Štědrého dne zbývá $days dní"
        }
    }

    private fun requestAndStart() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        val missing = list.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startWithConsent() else perms.launch(missing.toTypedArray())
    }

    private fun renderUpdateInfo() {
        updateInfo.text = if (updateSwitch.isChecked)
            "Při otevření aplikace se jednou zeptám GitHubu (api.github.com), jestli je novější verze. " +
                "Neposílám nic o tobě ani o tom, co aplikace slyší nebo vidí. Máš ${BuildConfig.VERSION_NAME}."
        else
            "Aplikace se nikam nepřipojuje. Nové verze najdeš na github.com/${BuildConfig.UPDATE_REPO}. Máš ${BuildConfig.VERSION_NAME}."
    }

    private fun checkUpdate() = thread(name = "update") {
        val rel = Updater.latest() ?: return@thread
        if (!Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)) return@thread
        runOnUiThread {
            if (isFinishing || !Updater.enabled(this)) return@runOnUiThread
            updateTitle.text = "Je tu nová verze ${rel.version}"
            val notes = rel.notes.lineSequence().map { it.trim().trimStart('-', '*', ' ') }
                .filter { it.isNotEmpty() && !it.startsWith("#") }.take(3).joinToString("\n")
            updateText.text = (if (notes.isNotEmpty()) "$notes\n\n" else "") +
                "Máš ${BuildConfig.VERSION_NAME}. Po stažení klepni na oznámení a aktualizaci nainstaluj."
            updateButton.isEnabled = true
            updateButton.text = "Stáhnout aktualizaci"
            updateButton.setOnClickListener {
                try {
                    Updater.download(this, rel)
                    updateButton.isEnabled = false
                    updateButton.text = "Stahuje se"
                    updateText.text = "Stahuji ${rel.apkName} do Stažených souborů. Až bude hotovo, klepni na oznámení o stažení a potvrď instalaci."
                } catch (e: Exception) {
                    showError("Stažení se nepodařilo spustit: ${e.message}")
                }
            }
            updateCard.visibility = View.VISIBLE
        }
    }

    private fun startWithConsent() {
        if (PhoneAudio.muteEnabled(this) && PhoneAudio.captureEnabled(this)) askConsent() else startDetector(null)
    }

    private fun captureOff() {
        startService(Intent(this, DetectorService::class.java).setAction(DetectorService.ACTION_CAPTURE_OFF))
    }

    private fun setLink(v: TextView, granted: Boolean, action: String) {
        v.text = if (granted) "Povoleno" else action
        v.isEnabled = !granted
        v.setTextColor(ContextCompat.getColor(this, if (granted) R.color.text_secondary else R.color.accent_text))
    }

    private fun openNotificationAccess() {
        val cn = android.content.ComponentName(this, MediaWatcher::class.java).flattenToString()
        val detail = if (Build.VERSION.SDK_INT >= 30)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn) else null
        openSettings(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun openAccessibility() {
        openSettings(null, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openSettings(first: Intent?, fallback: Intent) {
        for (i in listOfNotNull(first, fallback)) {
            try { startActivity(i); return } catch (_: android.content.ActivityNotFoundException) { }
        }
        showError("Nastavení se nepodařilo otevřít. Najdi ho v Nastavení telefonu.")
    }

    private fun askConsent() {
        consent.launch(DetectorService.consentIntent(getSystemService(MediaProjectionManager::class.java)))
    }

    private fun startDetector(projection: androidx.activity.result.ActivityResult?) {
        if (ReferenceStore.info() == null) {
            showError("Bez otisku skladby nemám s čím porovnávat."); return
        }
        val i = Intent(this, DetectorService::class.java)
        if (projection != null) i.putExtra(DetectorService.EXTRA_RESULT, projection.resultCode)
            .putExtra(DetectorService.EXTRA_CONSENT, projection.data)
        // musí se volat, když je aktivita v popředí (Android 14+)
        ContextCompat.startForegroundService(this, i)
    }

    @SuppressLint("BatteryLife") // aplikace se distribuuje mimo Google Play
    private fun requestBatteryExemption() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            "package:$packageName".toUri()))
    }

    private fun showError(msg: String) { error.text = msg; error.visibility = View.VISIBLE }
    private fun hideError() { error.visibility = View.GONE }

    private fun formatClock(t: Long) = DateFormat.getTimeFormat(this).format(Date(t))

    private fun formatWhen(t: Long): String =
        if (DateUtils.isToday(t)) "dnes v ${formatClock(t)}"
        else "${DateFormat.getMediumDateFormat(this).format(Date(t))} v ${formatClock(t)}"
}
