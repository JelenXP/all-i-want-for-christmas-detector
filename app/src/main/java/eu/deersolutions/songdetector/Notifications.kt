package eu.deersolutions.songdetector

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object Notifications {
    const val CH_SERVICE = "service"
    const val CH_HIT = "hit"
    const val SERVICE_ID = 1
    const val HIT_ID = 2
    const val CH_BLOCKED = "blocked_high"
    const val BLOCKED_ID = 3
    val HIT_VIBRATION = longArrayOf(0, 600, 150, 600, 150, 600)

    /** Vibrace přímo ze služby – zabere, i když je kanál notifikací ztlumený. */
    fun vibrate(ctx: Context) {
        val v = if (Build.VERSION.SDK_INT >= 31)
            ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
        else
            @Suppress("DEPRECATION") ctx.getSystemService(android.os.Vibrator::class.java)
        if (v == null || !v.hasVibrator()) return
        v.vibrate(android.os.VibrationEffect.createWaveform(HIT_VIBRATION, -1))
    }

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, ctx.getString(R.string.ch_service), NotificationManager.IMPORTANCE_LOW))
        nm.deleteNotificationChannel("blocked")
        nm.createNotificationChannel(
            NotificationChannel(CH_BLOCKED, ctx.getString(R.string.ch_blocked), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            })
        nm.createNotificationChannel(
            NotificationChannel(CH_HIT, ctx.getString(R.string.ch_hit), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = HIT_VIBRATION
            })
    }

    fun notifyBlocked(ctx: Context, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        createChannels(ctx)
        NotificationManagerCompat.from(ctx).notify(
            BLOCKED_ID,
            NotificationCompat.Builder(ctx, CH_BLOCKED)
                .setSmallIcon(R.drawable.ic_listen)
                .setContentTitle(ctx.getString(R.string.blocked_title, Config.SONG_TITLE))
                .setContentText(text)
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true)
                .setTimeoutAfter(15_000)
                .build()
        )
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun serviceNotification(ctx: Context): Notification {
        val stop = PendingIntent.getService(
            ctx, 1,
            Intent(ctx, DetectorService::class.java).setAction(DetectorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_listen)
            .setContentTitle(ctx.getString(R.string.notif_listening))
            .setContentText(Config.SONG_TITLE)
            .setContentIntent(openApp(ctx))
            .addAction(0, ctx.getString(R.string.notif_stop), stop)
            .setOngoing(true)
            .build()
    }

    fun position(sec: Int) = "%d:%02d".format(sec / 60, sec % 60)

    fun notifyHit(ctx: Context, m: Detector.Result, muted: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return

        val version = when {
            m.speed > 1.04f -> ctx.getString(R.string.hit_faster)
            m.speed < 0.96f -> ctx.getString(R.string.hit_slower)
            else -> ""
        }
        val where = version + ctx.getString(if (m.isIntro) R.string.hit_intro else R.string.hit_pos, position(m.positionSeconds))
        val text = ctx.getString(if (muted) R.string.hit_muted else R.string.hit_cover, where)
        NotificationManagerCompat.from(ctx).notify(
            HIT_ID,
            NotificationCompat.Builder(ctx, CH_HIT)
                .setSmallIcon(R.drawable.ic_listen)
                .setContentTitle(ctx.getString(R.string.hit_title, Config.SONG_TITLE))
                .setContentText(text)
                .setContentIntent(openApp(ctx))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .build()
        )
    }
}
