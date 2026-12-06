package eu.deersolutions.songdetector

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * Přístup k notifikacím dává přehled o tom, co hrají přehrávače (Spotify, YouTube, YouTube Music…).
 * Když začne skladba hrát, hned ji pozastaví – podle názvu, ještě než zazní.
 * Samotné notifikace aplikace nečte.
 */
class MediaWatcher : NotificationListenerService() {

    // jazyk aplikace i v oznámeních na Androidu 12 a starším
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    private val main = Handler(Looper.getMainLooper())
    private val watched = HashMap<Any, Pair<MediaController, MediaController.Callback>>()
    private var msm: MediaSessionManager? = null
    private val onSessions = MediaSessionManager.OnActiveSessionsChangedListener { update(it) }

    override fun onListenerConnected() {
        val m = getSystemService(MediaSessionManager::class.java) ?: return
        msm = m
        val cn = ComponentName(this, MediaWatcher::class.java)
        try {
            m.addOnActiveSessionsChangedListener(onSessions, cn, main)
            update(m.getActiveSessions(cn))
        } catch (e: SecurityException) {
            Log.w(TAG, "bez přístupu k přehrávačům", e)
        }
    }

    override fun onListenerDisconnected() {
        msm?.removeOnActiveSessionsChangedListener(onSessions)
        for ((c, cb) in watched.values) c.unregisterCallback(cb)
        watched.clear()
    }

    private fun update(list: List<MediaController>?) {
        val now = list.orEmpty().associateBy { it.sessionToken }
        val gone = watched.keys - now.keys
        for (k in gone) watched.remove(k)?.let { (c, cb) -> c.unregisterCallback(cb) }
        for ((token, c) in now) {
            if (token in watched) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = check(c)
                override fun onPlaybackStateChanged(state: PlaybackState?) = check(c)
            }
            c.registerCallback(cb, main)
            watched[token] = c to cb
            check(c)
        }
    }

    private fun check(c: MediaController) {
        if (!PhoneAudio.muteEnabled(this)) return
        val state = c.playbackState?.state
        if (state != PlaybackState.STATE_PLAYING && state != PlaybackState.STATE_BUFFERING &&
            state != PlaybackState.STATE_CONNECTING) return
        val md = c.metadata ?: return
        val text = listOf(
            MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_ARTIST,
            MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
            MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
        ).mapNotNull { md.getString(it) }.joinToString(" · ")
        if (!SongMatch.matches(text)) return

        Log.i(TAG, "přehrávač ${c.packageName} hraje: $text → pauza")
        c.transportControls.pause()
        // kdyby přehrávač pauzu ignoroval, aspoň ztlumit
        main.postDelayed({
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) PhoneAudio.mute(this)
        }, 400)
        PhoneAudio.noticeTitle(this, getString(R.string.media_paused, appName(c.packageName)))
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    companion object { private const val TAG = "SongDetector" }
}
