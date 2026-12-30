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
        PlayerHolder.ensureEngine(this)
        if (false) {
            val options = arrayListOf(
                "--no-video-title-show",
                "--network-caching=1000",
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
        return START_NOT_STICKY // never resurrect in background on its own
    }

    companion object { const val ACTION_TOGGLE = "com.evpmedia.android.TOGGLE_PLAY" }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from Recents while not playing: stop, free RAM.
        if (PlayerHolder.player?.isPlaying != true) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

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
    @Volatile private var engineStarting = false
    /** Start libVLC early (during the 2s loading screen) so the first
     *  video opens instantly. Safe to call from any thread, once. */
    fun ensureEngine(ctx: android.content.Context) {
        if (libVlc != null || engineStarting) return
        engineStarting = true
        Thread {
            try {
                if (libVlc == null) {
                    val options = arrayListOf(
                        "--no-video-title-show",
                        "--network-caching=1000", // fast start: low cache, local files need almost none
                        "--file-caching=1500",
                        "--audio-time-stretch",
                        "--scaletempo-stride=25",
                        "--scaletempo-overlap=0.25",
                        "--scaletempo-search=14",
                        // Software-fallback quality only (HW direct
                        // rendering below is untouched, so no green/
                        // centring regression): bicubic scaling instead
                        // of fast-bilinear, automatic deinterlace with
                        // yadif only for interlaced streams (progressive
                        // untouched), full deblocking, no fast-decode
                        // shortcuts. No sharpen/postproc filter: that
                        // would force frame copy-back, soften HW path
                        // and add halos.
                        "--swscale-mode=2",
                        "--deinterlace=-1",
                        "--deinterlace-mode=yadif",
                        "--avcodec-skiploopfilter=0",
                        "--avcodec-skip-idct=0",
                        "--avcodec-threads=0",
                        "--no-avcodec-fast",
                        // Full quality = DIRECT rendering, like MX:
                        // MediaCodec hardware decoder renders straight
                        // to the SurfaceView, hardware composer scales.
                        // NO postproc/sharpen filters here:
                        // a filter chain forces libVLC to copy frames
                        // back from the decoder and scale/convert in
                        // software -- that was the soft, low-quality
                        // look vs MX Player. Full deblocking stays as
                        // a per-media option for software fallback only.
                        // Direct rendering is per-media now
                        // (:mediacodec-dr tier 0 / :no-mediacodec-dr
                        // fallback): a global flag forced green
                        // corruption on codecs/phones that cannot
                        // direct-render, with no way to turn it off
                        // for just that video.
                        "--no-mediacodec-dr"
                    )
                    val vlc = LibVLC(ctx.applicationContext, options)
                    player = MediaPlayer(vlc)
                    libVlc = vlc
                }
            } catch (e: Exception) { engineStarting = false }
        }.start()
    }
    /** True only while PlayerActivity is really in PiP. Main uses this to
     *  restore the existing PiP player instead of starting a second one
     *  underneath a stale floating PiP window. */
    @Volatile var pipActive = false
    @Volatile var currentUri: String? = null

    /** Playback fully closed (not Background Play): stop the player and
     *  release the whole libVLC engine so its native RAM is freed and
     *  nothing keeps processing in the background. Next video re-creates
     *  the engine via ensureEngine(). */
    fun releaseEngine() {
        val p = player; val vlc = libVlc
        player = null; libVlc = null; pipActive = false; currentUri = null
        engineStarting = false
        Thread {
            try { p?.setEventListener(null) } catch (e: Exception) {}
            try { p?.vlcVout?.detachViews() } catch (e: Exception) {}
            try { p?.stop() } catch (e: Exception) {}
            try { p?.release() } catch (e: Exception) {}
            try { vlc?.release() } catch (e: Exception) {}
        }.start()
    }
}
