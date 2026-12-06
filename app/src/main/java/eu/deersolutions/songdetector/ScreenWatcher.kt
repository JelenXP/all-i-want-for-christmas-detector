package eu.deersolutions.songdetector

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Služba přístupnosti: na Instagramu, TikToku, Facebooku, YouTube a v prohlížečích čte viditelný text
 * (u reelsů je dole název hudby). Když se objeví název skladby, ztlumí média; když zmizí, zvuk vrátí.
 * Text se nikam neukládá ani neposílá.
 */
class ScreenWatcher : AccessibilityService() {

    // jazyk aplikace i v oznámeních na Androidu 12 a starším
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    private val main = Handler(Looper.getMainLooper())
    private var lastScan = 0L
    private var pending = false
    private var mutedHere = false
    /** Zvuk vrátit jen tehdy, když před naším ztlumením nebyl ztlumený už uživatelem. */
    private var restore = false
    /** Od kdy název na obrazovce chybí; zvuk se vrací až po [RELEASE_MS], ať při přechodech neblikne. */
    private var missingSince = 0L

    override fun onServiceConnected() {
        Log.i(TAG, "hlídání obrazovky zapnuto")
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (!watched(pkg)) {
            // jiná aplikace v popředí: pokud jsme ztlumili my, vrátit zvuk
            if (mutedHere && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg !in IGNORE) release()
            return
        }
        if (!PhoneAudio.muteEnabled(this)) { if (mutedHere) release(); return }
        // obsah se mění pořád (běžící text, video); stačí kontrolovat nejvýš ~4× za sekundu
        val wait = SCAN_MS - (SystemClock.uptimeMillis() - lastScan)
        if (wait <= 0) scan()
        else if (!pending) { pending = true; main.postDelayed({ pending = false; scan() }, wait) }
    }

    private fun scan() {
        lastScan = SystemClock.uptimeMillis()
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (!watched(pkg)) return
        val hit = find(root)
        if (hit != null) {
            missingSince = 0L
            if (!mutedHere) {
                restore = !PhoneAudio.isMuted(this) || PhoneAudio.mutedByApp
                Log.i(TAG, "na obrazovce $pkg: $hit → ztlumeno (vrátit=$restore)")
                val app = appName(pkg)
                PhoneAudio.noticeTitle(this,
                    getString(if (restore) R.string.screen_muted else R.string.screen_already, app),
                    cooldownMs = 10_000)
                mutedHere = true
            }
            // i když uživatel mezitím zvuk přidal, dokud je skladba na obrazovce, zůstane ztlumená
            PhoneAudio.mute(this)
        } else if (mutedHere) {
            val now = SystemClock.uptimeMillis()
            if (missingSince == 0L) missingSince = now
            if (now - missingSince >= RELEASE_MS) release()
            // obsah se už nemusí měnit, tak se podívat znovu sám
            else main.postDelayed({ if (mutedHere) scan() }, RELEASE_MS + 50)
        }
    }

    private fun release() {
        mutedHere = false
        missingSince = 0L
        if (restore) PhoneAudio.unmute(this)
        Log.i(TAG, "název zmizel, zvuk zpět=$restore")
    }

    /** Projde viditelné prvky a vrátí text, který obsahuje název skladby. */
    private fun find(root: AccessibilityNodeInfo): String? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var n = 0
        while (stack.isNotEmpty() && n++ < MAX_NODES) {
            val node = stack.removeLast()
            // reelsy předem načtené mimo obrazovku nejsou „viditelné“ a nepočítají se
            if (!node.isVisibleToUser) continue
            // vyhledávací pole: to, co uživatel píše, ještě nic nepřehrává
            if (node.isEditable) continue
            for (t in arrayOf(node.text, node.contentDescription)) if (SongMatch.matches(t)) return t.toString()
            for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
        }
        return null
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (mutedHere) release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SongDetector"
        private const val SCAN_MS = 250L
        private const val RELEASE_MS = 1000L
        private const val MAX_NODES = 3000
        /** Začátky názvů balíčků; pokrývají i upravené verze (Instagram Piko, YouTube ReVanced…). */
        private val APPS = listOf(
            "com.instagram.", "com.zhiliaoapp.musically", "com.ss.android.ugc.",
            "com.facebook.katana", "com.facebook.lite", "com.google.android.youtube", "app.revanced.android.youtube",
            "com.snapchat.android",
            // prohlížeče: YouTube na webu, Shorts a videa vložená na stránkách
            "com.android.chrome", "com.chrome.", "org.mozilla.", "com.microsoft.emmx", "com.opera.",
            "com.brave.browser", "com.sec.android.app.sbrowser", "com.mi.globalbrowser", "com.android.browser",
            "com.duckduckgo.mobile.android", "com.vivaldi.browser", "com.kiwibrowser.browser",
            "com.google.android.googlequicksearchbox",
        )

        fun watched(pkg: String) = APPS.any { pkg == it.trimEnd('.') || pkg.startsWith(it) }
        /** Okna, která se přes aplikaci jen překryjí (lišta, klávesnice). */
        private val IGNORE = setOf("com.android.systemui", "eu.deersolutions.songdetector")
    }
}
