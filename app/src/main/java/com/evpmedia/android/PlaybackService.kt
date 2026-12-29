package com.evpmedia.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.MediaPlayer

/** Background playback: the libVLC engine lives here so Background Play and
 *  Audio Only keep playing when the player screen is left. Foreground service
 *  with a plain notification (libVLC has no Media3 session). */
class PlaybackService : Service() {
    override fun onCreate() {
        super.onCreate()
        // Must be first: startForegroundService() crashes the app if
        // startForeground() is not called promptly (libVLC init can be slow).
        startForegroundCompat()
        if (PlayerHolder.libVlc == null) {
            val options = arrayListOf(
                "--no-video-title-show",
                "--network-caching=3000",
                "--file-caching=1500",
                "--audio-time-stretch",
                // Pitch-preserving tempo (scaletempo): finer stride +
                // wider overlap = smoother speed changes, no audio gap.
                "--scaletempo-stride=25",
                "--scaletempo-overlap=0.25",
                "--scaletempo-search=14",
                // Full quality, never a compressed/low look:
                // bicubic scaling instead of fast-bilinear, proper
                // deinterlacing instead of discarding half the lines,
                // full deblocking in software decode, max postproc.
                "--swscale-mode=2",
                "--deinterlace-mode=yadif",
                "--avcodec-skiploopfilter=0",
                "--no-avcodec-fast",
                "--postproc-q=6"
            )
            val libVlc = LibVLC(this, options)
            PlayerHolder.libVlc = libVlc
            PlayerHolder.player = MediaPlayer(libVlc)
        }
    }

    private fun startForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(1, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(1, buildNotification())
        } catch (e: Exception) {
            try { startForeground(1, buildNotification()) } catch (e2: Exception) {}
        }
    }

    private fun buildNotification(): Notification {
        val channelId = "evp_playback"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(channelId) == null)
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "Playback", NotificationManager.IMPORTANCE_LOW))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channelId) else Notification.Builder(this)
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val toggle = PendingIntent.getService(
            this, 1,
            Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val playing = PlayerHolder.player?.isPlaying == true
        return builder
            .setContentTitle("EVP Media")
            .setContentText(if (playing) "Playing" else "Paused")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (playing) "Pause" else "Play", toggle)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE) {
            PlayerHolder.player?.let { p ->
                try { if (p.isPlaying) p.pause() else p.play() } catch (e: Exception) {}
            }
        }
        startForegroundCompat() // also refreshes Play/Pause label
        return START_STICKY
    }

    companion object { const val ACTION_TOGGLE = "com.evpmedia.android.TOGGLE_PLAY" }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        PlayerHolder.player?.let {
            try { it.setEventListener(null) } catch (e: Exception) {}
            try { it.vlcVout.detachViews() } catch (e: Exception) {}
            try { it.stop() } catch (e: Exception) {}
            it.release()
        }
        PlayerHolder.libVlc?.release()
        PlayerHolder.player = null
        PlayerHolder.libVlc = null
        PlayerHolder.pipActive = false
        PlayerHolder.currentUri = null
        super.onDestroy()
    }
}

object PlayerHolder {
    var libVlc: LibVLC? = null
    var player: MediaPlayer? = null
    /** True only while PlayerActivity is really in PiP. Main uses this to
     *  restore the existing PiP player instead of starting a second one
     *  underneath a stale floating PiP window. */
    @Volatile var pipActive = false
    @Volatile var currentUri: String? = null
}
