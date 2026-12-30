package com.evpmedia.android

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.*
import android.widget.*
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.util.concurrent.Executors

class PlayerActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var playerView: SurfaceView
    private var blackCover: View? = null // hides decoder green first frame (SurfaceView has no alpha)
    private var skeletonOverlay: View? = null // 2s skeleton before every video
    private var skeletonUntilMs = 0L
    private lateinit var controls: FrameLayout
    private var blurBackdrop: ImageView? = null
    private var topBlurBackdrop: ImageView? = null
    private var bottomPanel: LinearLayout? = null
    private var topPanel: LinearLayout? = null
    private var titlePanel: LinearLayout? = null
    private lateinit var titleView: TextView
    private lateinit var timeView: TextView
    private lateinit var timeline: TimelineView
    private lateinit var hud: LinearLayout
    private lateinit var hudIcon: ImageView
    private lateinit var hudText: TextView
    private lateinit var hudBar: LinearLayout
    private lateinit var hudFill: View
    private lateinit var metaView: TextView
    private var speedValueView: TextView? = null
    private var zoomScale = 1f; private var zoomTx = 0f; private var zoomTy = 0f
    private var blueLightOverlay: View? = null
    private var blueAlphaCurrent = 0
    private var resumePill: LinearLayout? = null
    private var resumePillText: TextView? = null
    private var resumePillUntil = 0L
    private var resumePillMs = 0L
    private val hideResumePill = Runnable { fadeResumePill() }
    private var fillLabelView: TextView? = null
    private var pendingPipLoad: Pair<Int, Long>? = null
    private var restoringPip = false
    private lateinit var thumbPreview: ImageView
    private lateinit var thumbTime: TextView
    private lateinit var thumbBox: LinearLayout
    private lateinit var playBtnIcon: ImageView
    private lateinit var audioOnlyView: LinearLayout
    private lateinit var popup: GlassPopup
    private var player: MediaPlayer? = null
    private var currentIndex = 0
    private var repeatMode = 0 // 0 off, 1 one, 2 all
    private var speed = 1f
    private var ended = false
    private var videoW = 0
    private var videoH = 0
    private var uris: List<Uri> = emptyList()
    private var titles: List<String> = emptyList()
    private val handler = Handler(Looper.getMainLooper())
    private var locked = false
    private var controlsVisible = true
    private var fullscreen = false
    private var audioOnly = false
    private var fillIndex = 0
    private var sleepAt = 0L
    private var sleepAtEnd = false
    private var sleepChoice = 0 // minutes, -1 = end of video
    private var zoomPill: LinearLayout? = null
    private var zoomPillText: TextView? = null
    private var abA = -1L; private var abB = -1L
    private var equalizer: MediaPlayer.Equalizer? = null
    // Equalizer On/Off (remembered). Default OFF: merely opening the
    // equalizer must NOT change the sound -- it only applies after the
    // user turns it On. Off = normal/original sound again.
    private fun eqEnabled() =
        getSharedPreferences("evp", MODE_PRIVATE).getBoolean("eqEnabled", false)
    private fun ensureEqualizer(): MediaPlayer.Equalizer? {
        if (equalizer == null) {
            val saved = getSharedPreferences("evp", MODE_PRIVATE).getInt("eqPreset", -1)
            equalizer = try {
                if (saved in 0 until MediaPlayer.Equalizer.getPresetCount())
                    MediaPlayer.Equalizer.createFromPreset(saved)
                else MediaPlayer.Equalizer.create()
            } catch (e: Exception) { null }
        }
        return equalizer
    }
    /** Apply EQ to the player only when switched On; Off clears it. */
    private fun applyEqualizerState() {
        val p = player ?: return
        try {
            if (eqEnabled()) ensureEqualizer()?.let { p.setEqualizer(it) }
            else p.setEqualizer(null)
        } catch (e: Exception) {}
    }
    private var backgroundRequested = false
    private var enteringPip = false
    private var pendingSeekMs = -1L
    private var pendingSeekAt = 0L
    private var pendingResumeMs = 0L
    private var currentPfd: android.os.ParcelFileDescriptor? = null
    private var softwareDecode = false
    // Decoder tier: 0 = HW direct rendering (best quality, most videos),
    // 1 = HW without direct rendering, 2 = software. Some codecs on some
    // phones (realme C25s / MediaTek) render solid GREEN in tier 0 -- the
    // chroma planes never reach the surface. A green-frame check under
    // the black cover escalates the tier automatically and remembers it
    // per video, so the user never sees the corruption twice.
    private var decoderTier = 0
    private var greenCheckGen = -1
    private var manualOrientation = false
    private var orientationIndex = -1
    private var loadGeneration = 0
    private var preOrientedIndex = -1
    private val orientCache = mutableMapOf<String, Boolean>() // uri -> landscape?
    private var lastVoutW = -1
    private var lastVoutH = -1
    // Intended video rect + root size from the last applyFill(). The tick
    // re-applies Fill if the measured view/root no longer match (rotate
    // on some phones finishes layout AFTER onConfigurationChanged posts
    // ran, leaving a landscape video in the old portrait rect = bars /
    // pushed to one side, the recurring landscape Fill fault).
    private var rectW = -1; private var rectH = -1
    private var rectRootW = -1; private var rectRootH = -1
    private var displayRatio = 0f // video display aspect (SAR + rotation)
    // Next/Previous zoom fault (seen on another phone): applyFill() in
    // loadIndex ran BEFORE the media swap, so updateVideoSize() read the
    // PREVIOUS video's track and restored its aspect; on slower phones
    // Vout/Playing still reported the old track, so the new video stayed
    // in the old rect = zoomed/cropped, with nothing left to correct it.
    // Guard: track size is only accepted after this load's own
    // Vout/ESAdded/Playing event, the rect is seeded from the file's
    // metadata ratio, and the tick re-checks the ratio and re-applies.
    private var acceptTrackSize = false
    private var appliedRatio = 0f
    private val ratioCache = mutableMapOf<String, Float>() // uri -> display ratio
    private var zoomAnimator: ValueAnimator? = null
    private var lastBufferW = -1; private var lastBufferH = -1
    private var nextOverlay: View? = null
    private var nextCountdown: Runnable? = null
    private var nextPendingIndex = -1
    private var blurFrame: Bitmap? = null
    private var blurFrameAt = 0L
    private var blurBusy = false
    private var playWatchdog: Runnable? = null
    private var retriever: MediaMetadataRetriever? = null
    private var thumbBusy = false
    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var audioManager: AudioManager
    private var boostPercent = 100 // Audio Booster: 100 = normal, up to 200
    private var brightness = 0.5f
    // Press-and-hold 2x: `speed` always stays the user's chosen speed;
    // only the player rate is temporarily 2x while the finger is down.
    private var holdSpeedActive = false
    private var holdPrevSpeed = 1f
    // Smooth rate ramp: a sudden 1x->2x setRate makes libVLC's scaletempo
    // flush/re-sync and the audio briefly stops. Ramping in small steps
    // keeps audio continuous (pitch stays via --audio-time-stretch).
    private var currentRate = 1f
    private var rateRamp: Runnable? = null
    private fun smoothSetRate(target: Float, durationMs: Long = 550) {
        val p = player ?: return
        rateRamp?.let { handler.removeCallbacks(it) }; rateRamp = null
        val from = currentRate
        if (kotlin.math.abs(from - target) < 0.01f || !p.isPlaying) {
            try { p.setRate(target) } catch (e: Exception) {}
            currentRate = target; return
        }
        val steps = 11
        var step = 0
        val r = object : Runnable {
            override fun run() {
                step++
                val f = step.toFloat() / steps
                // geometric interpolation: equal perceived steps, ease ends
                val eased = f * f * (3f - 2f * f)
                val rate = (from * Math.pow((target / from).toDouble(), eased.toDouble())).toFloat()
                try { player?.setRate(rate) } catch (e: Exception) {}
                currentRate = rate
                if (step < steps) handler.postDelayed(this, durationMs / steps)
                else { currentRate = target; rateRamp = null }
            }
        }
        rateRamp = r
        handler.postDelayed(r, durationMs / steps)
    }
    private var holdRunnable: Runnable? = null
    private var holdPill: LinearLayout? = null
    private var centreFeedback: ImageView? = null
    private var singleTapRunnable: Runnable? = null
    private var errorResumeMs = 0L
    private var focusPaused = false
    private var suppressPauseOnce = false
    private var audioFocusRequest: android.media.AudioFocusRequest? = null
    private val centreFeedbackHide = Runnable {
        centreFeedback?.animate()?.alpha(0f)?.scaleX(1.25f)?.scaleY(1.25f)
            ?.setDuration(220)?.withEndAction { centreFeedback?.visibility = View.GONE }?.start()
    }
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusPaused = false
                if (player?.isPlaying == true) { player?.pause(); updatePlayIcon() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (player?.isPlaying == true) {
                    focusPaused = true; player?.pause(); updatePlayIcon()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                try { player?.volume = 30 } catch (e: Exception) {}
            AudioManager.AUDIOFOCUS_GAIN -> {
                try { player?.volume = boostPercent } catch (e: Exception) {}
                if (focusPaused) {
                    focusPaused = false
                    if (!ended && !isFinishing) { player?.play(); updatePlayIcon() }
                }
            }
        }
    }
    private val noisyReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            // Headphones unplugged: pause instead of blasting the speaker.
            if (player?.isPlaying == true) {
                focusPaused = false; player?.pause(); updatePlayIcon(); saveProgress(force = true)
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                // Reveal only once real frames are flowing (time past
                // 300ms): revealing on Vout/Playing showed the decoder's
                // first uninitialised GREEN frame as a flash at start.
                if (p.isPlaying && p.time > 700) hideBlackCover(animated = false)
                val dur = p.length.coerceAtLeast(0)
                val pos = p.time.coerceAtLeast(0)
                timeline.durationMs = dur
                val seekPending = pendingSeekMs >= 0 &&
                    System.currentTimeMillis() - pendingSeekAt < 2500 &&
                    kotlin.math.abs(pos - pendingSeekMs) > 1200
                if (!seekPending) {
                    if (pendingSeekMs >= 0 && System.currentTimeMillis() - pendingSeekAt >= 2500) pendingSeekMs = -1
                    timeline.updatePlayback(pos, p.isPlaying, if (holdSpeedActive) 2f else speed)
                    timeline.bufferedMs = pos
                    timeView.text = fmtTime(pos) + " / " + fmtTime(dur)
                }
                if (::metaView.isInitialized && videoH > 0)
                    metaView.text = "${videoW}×${videoH} · ${fmtTime(dur)}"
                // Fill settle guard: if rotation/layout finished after
                // applyFill ran, the rect is stale — fix it within 500ms
                // instead of leaving landscape bars until the next tap.
                if (::root.isInitialized && rectW > 0 &&
                    (root.width != rectRootW || root.height != rectRootH))
                    applyFill()
                // Ratio settle guard: on some phones the real track size
                // arrives after Vout/Playing (or those events still
                // reported the previous video). If the true ratio now
                // differs from the rect's, re-apply — Next/Previous can
                // never stay zoomed/cropped in the old video's rect.
                if (acceptTrackSize) {
                    updateVideoSize()
                    if (displayRatio > 0f && (appliedRatio <= 0f ||
                        kotlin.math.abs(displayRatio - appliedRatio) > appliedRatio * 0.005f))
                        applyFill()
                }
                // Rect/vout settle guard (Private Folder fault): a vault
                // file is local and starts almost instantly, so the
                // surface-size callback can land AFTER applyFill() and
                // push libVLC's window back to the old full-root size.
                // The rect stayed right but libVLC rendered into the
                // stale window = small / zoomed / pushed to one side,
                // and nothing re-applied because ratio and root size
                // never changed again. If the vout window or the
                // measured view no longer matches the intended centred
                // rect, re-apply within 500ms.
                if (::playerView.isInitialized && rectW > 0 && rectH > 0 &&
                    playerView.width > 0 && playerView.height > 0 &&
                    (lastVoutW != rectW || lastVoutH != rectH ||
                        kotlin.math.abs(playerView.width - rectW) > 2 ||
                        kotlin.math.abs(playerView.height - rectH) > 2 ||
                        (kotlin.math.abs(zoomScale - 1f) <= 0.01f &&
                            (playerView.translationX != 0f || playerView.translationY != 0f ||
                                playerView.scaleX != 1f || playerView.scaleY != 1f))))
                    applyFill()
                if (abA >= 0 && abB > abA && pos >= abB &&
                    !(pendingSeekMs == abA &&
                        System.currentTimeMillis() - pendingSeekAt < 1500)) seekTo(abA)
                if (sleepAt in 1..System.currentTimeMillis()) {
                    p.pause(); sleepAt = 0; sleepChoice = 0; updatePlayIcon()
                    timeline.setPlaying(false, speed)
                    toast("Sleep timer: paused") }
                saveProgress()
            }
            handler.postDelayed(this, 500)
        }
    }
    private val blurTick = object : Runnable {
        override fun run() { updateGlassBlur(); handler.postDelayed(this, 160) }
    }
    private val hideRunnable = Runnable { if (!locked && player?.isPlaying == true) setControls(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        useMaxRefreshRate()
        // No wide-colour-gamut window: it washed/green-tinted the
        // SurfaceView picture on some panels. Plain sRGB like MX.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        boostPercent = getSharedPreferences("evp", MODE_PRIVATE)
            .getInt("audioBoost", 100).coerceIn(100, 200)
        uris = (intent.getStringArrayListExtra("uris") ?: arrayListOf()).map { Uri.parse(it) }
        titles = intent.getStringArrayListExtra("titles") ?: uris.map { it.lastPathSegment ?: "Video" }
        seedRatios(intent)
        brightness = window.attributes.screenBrightness.takeIf { it > 0 } ?: 0.5f
        // Orient BEFORE building UI / starting playback: rotating after play
        // starts rebuilt the whole UI mid-start and glitched the first frames.
        val initialIndex = intent.getIntExtra("index", 0)
            .coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        uris.getOrNull(initialIndex)?.let {
            orientationIndex = initialIndex; autoOrient(it); preOrientedIndex = initialIndex
        }
        buildUi()
        popup = makePopup()
        try {
            val filter = android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= 33)
                registerReceiver(noisyReceiver, filter, RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(noisyReceiver, filter)
            }
        } catch (e: Exception) {}
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
        // NO foreground service for normal playback (it stayed active
        // forever, eating RAM). Engine runs in-process; the service is
        // started only when Background Play is actually chosen.
        PlayerHolder.ensureEngine(this)
        waitForPlayer(intent.getIntExtra("index", 0))
    }

    /** Library display sizes (rotation applied) seed the aspect, so a
     *  vertical video is right from the first frame even when its
     *  metadata cannot be read here (vertical MKV/reels zoomed/shrank). */
    private fun seedRatios(i: Intent) {
        val ws = i.getIntegerArrayListExtra("widths") ?: return
        val hs = i.getIntegerArrayListExtra("heights") ?: return
        uris.forEachIndexed { idx, uri ->
            val w = ws.getOrNull(idx) ?: 0; val h = hs.getOrNull(idx) ?: 0
            if (w > 0 && h > 0) ratioCache[uri.toString()] = w.toFloat() / h
        }
    }

    private fun makePopup() = GlassPopup(root).apply {
        onShow = { handler.removeCallbacks(hideRunnable); if (!portrait) hideBottomForPopup() }
        onDismiss = { handler.postDelayed({ if (!popup.isShowing) restoreBottomAfterPopup() }, 70) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        val restoreOnly = intent.getBooleanExtra("restoreOnly", false)
        val newUris = (intent.getStringArrayListExtra("uris") ?: arrayListOf()).map { Uri.parse(it) }
        if (isInPictureInPictureMode || PlayerHolder.pipActive) {
            // Never start a second player under the floating PiP window
            // (that left a stale black PiP rectangle over the new video).
            // Remember a different requested video, expand PiP first, and
            // load it only after PiP has actually exited.
            if (!restoreOnly && newUris.isNotEmpty()) {
                val idx = intent.getIntExtra("index", 0)
                    .coerceIn(0, (newUris.size - 1).coerceAtLeast(0))
                if (newUris.getOrNull(idx)?.toString() != PlayerHolder.currentUri) {
                    saveProgress(force = true)
                    uris = newUris
                    titles = intent.getStringArrayListExtra("titles")
                        ?: uris.map { it.lastPathSegment ?: "Video" }
                    seedRatios(intent)
                    pendingPipLoad = idx to resumePosition(uris.getOrNull(idx), idx)
                }
            }
            exitPipToFullscreen()
            return
        }
        if (restoreOnly || newUris.isEmpty()) return
        saveProgress(force = true)
        uris = newUris
        titles = intent.getStringArrayListExtra("titles") ?: uris.map { it.lastPathSegment ?: "Video" }
        seedRatios(intent)
        enteringPip = false; backgroundRequested = false; audioOnly = false
        if (::audioOnlyView.isInitialized) audioOnlyView.visibility = View.GONE
        val idx = intent.getIntExtra("index", 0).coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        if (player != null) loadIndex(idx, resumePosition(uris.getOrNull(idx), idx))
        else waitForPlayer(idx)
    }

    /** Programmatically expand PiP back to fullscreen. */
    private fun exitPipToFullscreen() {
        if (restoringPip) return
        restoringPip = true
        handler.post {
            try {
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("restoreOnly", true)
                })
            } catch (e: Exception) { restoringPip = false }
            handler.postDelayed({ restoringPip = false }, 1200)
        }
    }

    private fun waitForPlayer(index: Int, attempt: Int = 0) {
        val p = PlayerHolder.player
        if (p == null || PlayerHolder.libVlc == null) {
            // Never spin forever if the service/engine failed to start.
            if (attempt > 250) { toast("Cannot start the player"); setControls(true); return }
            handler.postDelayed({ waitForPlayer(index, attempt + 1) }, 30); return
        }
        player = p
        attachVideo()
        p.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Playing -> { ended = false; errorResumeMs = 0; cancelWatchdog(); updatePlayIcon()
                    acceptTrackSize = true
                    updateVideoSize(); applyFill() // settle this video's own Fill rect
                    // No instant reveal: the first hardware-decoder frame
                    // can be solid green (HEVC/MOV especially). Black
                    // until frames flow, then fade the video in.
                    val gen = loadGeneration
                    handler.postDelayed({
                        if (gen == loadGeneration) checkGreenFrame(gen, 0)
                    }, 800)
                    if (pendingResumeMs > 0) {
                        // :start-time normally lands on the resume point. Only
                        // seek as a fallback, after it has had time to settle:
                        // seeking immediately on Playing double-seeked and
                        // glitched/jumped the first moments.
                        val target = pendingResumeMs; val gen = loadGeneration
                        handler.postDelayed({
                            if (gen == loadGeneration && pendingResumeMs == target) {
                                pendingResumeMs = 0
                                if (p.time.coerceAtLeast(0) < target - 1500) {
                                    pendingSeekMs = target
                                    pendingSeekAt = System.currentTimeMillis(); p.time = target
                                }
                            }
                        }, 700)
                    }
                    if (Build.VERSION.SDK_INT >= 26) try { setPictureInPictureParams(pipParams()) } catch (e: Exception) {}
                }
                MediaPlayer.Event.Paused -> { if (!ended) updatePlayIcon() }
                MediaPlayer.Event.EndReached -> onEnded()
                MediaPlayer.Event.EncounteredError -> onPlaybackError()
                MediaPlayer.Event.Vout, MediaPlayer.Event.ESAdded -> {
                    // NOT alpha here: Vout fires before the first decoded
                    // frame — that was the green flash at video start.
                    acceptTrackSize = true
                    updateVideoSize(); applyFill()
                }
            }
        }
        loadIndex(index.coerceIn(0, (uris.size - 1).coerceAtLeast(0)),
            resumePosition(uris.getOrNull(index), index))
        val sleepMin = Prefs.sleepMinutes(this)
        if (sleepMin > 0) { sleepAt = System.currentTimeMillis() + sleepMin * 60_000L; sleepChoice = sleepMin }
        handler.post(tick); scheduleHide() // no blur tick: solid panels
        if (Build.VERSION.SDK_INT >= 26) try { setPictureInPictureParams(pipParams()) } catch (e: Exception) {}
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) >= max &&
                boostPercent < 200) {
                applyBoost(boostPercent + 10)
                showHud(R.drawable.ic_speaker_high, "Booster $boostPercent%",
                    boostPercent / 200f); hideHudSoon()
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && boostPercent > 100) {
            applyBoost(boostPercent - 10)
            showHud(R.drawable.ic_speaker_high,
                if (boostPercent > 100) "Booster $boostPercent%" else "Volume 100%",
                boostPercent / 200f); hideHudSoon()
            return true
        }
        if (locked && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) toast("Unlock first")
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onBackPressed() {
        if (locked) { toast("Unlock first"); return }
        if (::popup.isInitialized && popup.isShowing) { popup.dismiss(); return }
        // Back = full exit: sound stops, unless the user explicitly chose
        // Background Play / Audio Only for this video.
        finish()
    }

    override fun finish() {
        endHoldSpeed()
        PlayerHolder.pipActive = false; enteringPip = false
        saveProgress(force = true)
        if (!backgroundRequested && !audioOnly) {
            // Pause AND clear any stale background state, so audio can
            // never keep playing after leaving with Back.
            try { player?.pause() } catch (e: Exception) {}
            backgroundRequested = false
            stopBackgroundService()
        }
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_left, R.anim.exit_right)
    }
    private fun showBlackCover() {
        blackCover?.let { it.animate().cancel(); it.alpha = 1f; it.visibility = View.VISIBLE }
    }
    private fun hideBlackCover(animated: Boolean = true) {
        // Skeleton first: never reveal video before its 2s are done.
        if (System.currentTimeMillis() < skeletonUntilMs) return
        val c = blackCover ?: return
        if (c.visibility != View.VISIBLE) return
        if (animated) c.animate().alpha(0f).setDuration(160)
            .withEndAction { c.visibility = View.GONE }.start()
        else { c.animate().cancel(); c.alpha = 0f; c.visibility = View.GONE }
    }
    /** Foreground service ONLY for real Background Play / Audio Only
     *  leaving the screen. Normal playback runs in-process: no service,
     *  no ongoing notification, no background RAM/process. */
    private fun startBackgroundService() {
        try {
            val svc = Intent(this, PlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        } catch (e: Exception) {}
    }
    private fun stopBackgroundService() {
        try { stopService(Intent(this, PlaybackService::class.java)) } catch (e: Exception) {}
    }

    /** setWindowSize with the same size repeatedly resized the surface and
     *  glitched the first frames; only send real size changes. */
    private fun setVoutWindowSize(w: Int, h: Int, force: Boolean = false) {
        if (w <= 0 || h <= 0) return
        if (!force && w == lastVoutW && h == lastVoutH) { applyNativeBuffer(w, h); return }
        lastVoutW = w; lastVoutH = h
        try { player?.vlcVout?.setWindowSize(w, h) } catch (e: Exception) {}
        applyNativeBuffer(w, h)
    }

    /**
     * Full quality, MX-style: SurfaceView + MediaCodec direct rendering.
     * The surface buffer is the video's NATIVE size (never downscaled
     * into a smaller buffer, never upscaled by libVLC software): the
     * hardware decoder renders native frames and the hardware composer
     * scales that buffer to the on-screen rect. TextureView forced
     * every frame through a GL texture with bilinear scaling -- the
     * soft look vs MX/MS Player. Buffer aspect follows the rect (Fit/
     * Fill rects already have the video aspect, so buffer = exact
     * native size there); capped at 4K.
     */
    private fun applyNativeBuffer(rectW: Int = 0, rectH: Int = 0) {
        // Deliberately NO holder.setFixedSize(). Forcing a native-size
        // buffer while also resizing the SurfaceView to a custom rect
        // made Android/libVLC disagree on the surface frame: videos
        // rendered small, pushed to the left/top, cropped, or with
        // green/purple decoder corruption (wrong stride/crop) on the
        // realme C25s -- landscape, square and vertical alike.
        // Standard libVLC layout instead: full-screen SurfaceView,
        // MediaCodec direct rendering (quality unchanged), libVLC
        // letterboxes/crops centred inside it via videoScale.
    }
    private fun attachVideo() {
        val p = player ?: return
        if (!::playerView.isInitialized || playerView.holder.surface?.isValid != true) return // wait for surface
        val vout = p.vlcVout
        if (vout.areViewsAttached()) { // rotate: keep same surface, never restart/slow video
            // Keep libVLC's window on the intended Fit rect, not on
            // whatever the view happens to measure mid-rotation.
            applyFill()
            return
        }
        vout.setVideoView(playerView)
        // libVLC centering fix: window size = SCREEN size, set BEFORE
        // attachViews (and re-set on surface/config change below).
        // A wrong/late window size is what left video small, pushed
        // to one side, or off-screen.
        val dm = resources.displayMetrics
        val sw = if (::root.isInitialized && root.width > 0) root.width
            else if (playerView.width > 0) playerView.width else dm.widthPixels
        val sh = if (::root.isInitialized && root.height > 0) root.height
            else if (playerView.height > 0) playerView.height else dm.heightPixels
        setVoutWindowSize(sw, sh, force = true)
        vout.attachViews { _, width, height, _, _, _, _ ->
            if (width > 0 && height > 0) {
                // Coded size only until the track gives display size
                // (rotation/SAR) in updateVideoSize().
                if (displayRatio <= 0f) { videoW = width; videoH = height }
                updateVideoSize(); applyNativeBuffer()
                // Real size of THIS video just arrived: settle its rect
                // now (per-video Fill), never leave the previous rect.
                if (::root.isInitialized) root.post { applyFill() }
            }
        }
    }

    private fun detachVideo() {
        try { player?.vlcVout?.detachViews() } catch (e: Exception) {}
    }

    private fun updateVideoSize() {
        if (!acceptTrackSize) return // still the previous video's track
        val vt = try { player?.currentVideoTrack } catch (e: Exception) { null }
        if (vt != null && vt.width > 0 && vt.height > 0) {
            // Display size, not coded size: phone videos often store
            // 1080x1920 + rotation, or non-square pixels (SAR). Using the
            // coded size made landscape Fill/Fit compute the wrong rect.
            var dw = vt.width.toFloat(); var dh = vt.height.toFloat()
            if (vt.sarNum > 0 && vt.sarDen > 0) dw *= vt.sarNum.toFloat() / vt.sarDen
            if (vt.orientation >= 4) { val t = dw; dw = dh; dh = t } // Left/Right = transposed
            // Camera videos: coded 1920x1080 + rotation 90. The retriever
            // ratio already has rotation applied and is the truth for the
            // on-screen shape; the track orientation enum alone made some
            // camera videos zoom/shift/shrink. Prefer the retriever ratio,
            // keeping the track's pixel count for the native buffer.
            val metaRatio = uris.getOrNull(currentIndex)?.let { ratioCache[it.toString()] } ?: 0f
            if (metaRatio > 0f && kotlin.math.abs(metaRatio - dw / dh) > 0.02f) {
                val area = dw * dh
                dh = kotlin.math.sqrt(area / metaRatio); dw = dh * metaRatio
            }
            videoW = dw.toInt().coerceAtLeast(1); videoH = dh.toInt().coerceAtLeast(1)
            displayRatio = dw / dh
            applyNativeBuffer() }
    }

    private fun loadIndex(index: Int, startMs: Long, software: Boolean = false, tier: Int = -1) {
        val p = player ?: return
        val libVlc = PlayerHolder.libVlc ?: return
        val uri = uris.getOrNull(index) ?: return
        cancelNextCountdown()
        endHoldSpeed() // a held 2x must never leak into the next video
        if (index != currentIndex && sleepAtEnd) { sleepAtEnd = false; sleepChoice = 0 }
        pendingSeekMs = -1 // stale seek target must not block/save into this video
        currentIndex = index
        loadGeneration++
        // Remembered tier for this exact video wins (a video that went
        // green before opens straight in the decoder that worked).
        decoderTier = when {
            software -> 2
            tier >= 0 -> tier
            else -> try { getSharedPreferences("evp", MODE_PRIVATE)
                .getInt("decoderTier_" + uri.hashCode(), 0) } catch (e: Exception) { 0 }
        }
        softwareDecode = decoderTier >= 2
        val software = softwareDecode
        ended = false
        // Hide the previous video's last frame until this one's output is
        // ready (Vout/Playing restores alpha): no old-frame flash at start.
        if (!audioOnly) showBlackCover()
        // Every video: 2 second skeleton loading (no seconds number)
        // while the engine loads underneath, muted. Video+audio only
        // start for the viewer when the skeleton finishes.
        skeletonUntilMs = System.currentTimeMillis() + 2000
        skeletonOverlay?.let { it.animate().cancel(); it.alpha = 1f; it.visibility = View.VISIBLE }
        videoW = 0; videoH = 0; displayRatio = 0f; lastBufferW = 0; lastBufferH = 0 // never scale a new video with the old size
        acceptTrackSize = false; appliedRatio = 0f
        zoomAnimator?.cancel(); zoomAnimator = null // no stale zoom animation into this video
        rectW = -1; rectH = -1; rectRootW = -1; rectRootH = -1
        PlayerHolder.currentUri = uri.toString()
        abA = -1; abB = -1; try { retriever?.release() } catch (e: Exception) {}; retriever = null
        titleView.text = shortName(titles.getOrNull(index) ?: "")
        if (index != orientationIndex) { orientationIndex = index; manualOrientation = false }
        if (index == preOrientedIndex) preOrientedIndex = -1 // done in onCreate
        else autoOrient(uri) // also fills ratioCache; respects manualOrientation
        // Seed THIS video's ratio from its own metadata (autoOrient read
        // it) so the first rect is already right — never the old video's.
        ratioCache[uri.toString()]?.let { r ->
            // Ratio only -- never fake pixel size: a made-up 1777x1000
            // sized the surface buffer wrong for 720p/480p videos.
            if (r > 0f) displayRatio = r }
        // Content URIs: hand libVLC a real file descriptor (scoped storage /
        // many providers fail when libVLC tries to open content:// itself).
        // Plain files (Private vault lives in our own folder): hand
        // libVLC the file itself, like a normal local video — an fd
        // media has no name/path for the demuxer to work from.
        var pfd: android.os.ParcelFileDescriptor? = null
        val media = try {
            if (uri.scheme == "content") {
                pfd = contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) Media(libVlc, pfd.fileDescriptor) else Media(libVlc, uri)
            } else Media(libVlc, uri)
        } catch (e: Exception) {
            try { Media(libVlc, uri) } catch (e2: Exception) { null }
        }
        if (media == null) { onPlaybackError(); return }
        // Tier 0: HW direct rendering (MX-style, full quality).
        // Tier 1: HW decode WITHOUT direct rendering + JNI codec path --
        // fixes the solid-green chroma corruption some codecs/phones
        // show in direct rendering, still hardware, still native size.
        // Tier 2: software.
        // HW is NOT forced: forcing made libVLC keep a decoder that
        // cannot really handle the profile (10-bit/HDR/odd sizes) and
        // paint green instead of falling back.
        media.setHWDecoderEnabled(!software, false)
        if (software) media.addOption(":avcodec-skiploopfilter=0") // full deblock, SW only
        media.addOption(when (decoderTier) {
            2 -> ":codec=avcodec,none"
            1 -> ":codec=mediacodec_jni,mediacodec_ndk,avcodec,none"
            else -> ":codec=mediacodec_ndk,mediacodec_jni,avcodec,none"
        })
        media.addOption(if (decoderTier == 0) ":mediacodec-dr" else ":no-mediacodec-dr")
        if (decoderTier == 1) media.addOption(":android-display-chroma=RV32")
        media.addOption(":file-caching=1500") // preload ahead like YouTube, smoother seek/play
        if (startMs > 0) media.addOption(":start-time=${startMs / 1000.0}")
        val prefs = getSharedPreferences("evp", MODE_PRIVATE)
        media.addOption(":freetype-relative-fontsize=" + when (prefs.getString("subSize", "Medium")) {
            "Small" -> "24"; "Large" -> "10"; else -> "16" })
        media.addOption(":freetype-color=" + when (prefs.getString("subColor", "White")) {
            "Yellow" -> "16776960"; "Orange" -> "16753920"; else -> "16777215" })
        pendingResumeMs = startMs
        attachVideo()
        p.aspectRatio = null; p.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
        // Per-video Fill: this video's own saved choice only. A video
        // with no saved choice starts at Fit (whole video visible) —
        // one video's Fill never leaks into another video.
        fillIndex = savedFillIndex(uri)
        resetZoom(animate = false) // new video starts unzoomed
        applyFill() // rect for THIS video (previous Fill must not zoom/cut it)
        p.media = media
        media.release()
        val oldPfd = currentPfd; currentPfd = pfd
        try { oldPfd?.close() } catch (e: Exception) {}
        requestAudioFocus()
        p.play()
        // Failsafe: the black cover must never stay over a playing/
        // paused video (black-screen reports). Real frames have long
        // flowed by 1.6s; the green first frame is gone by then too.
        val coverGen = loadGeneration
        handler.postDelayed({
            if (coverGen == loadGeneration && !audioOnly && greenCheckGen != coverGen &&
                (player?.isPlaying == true || (player?.time ?: 0) > 0))
                hideBlackCover()
        }, 4000)
        try { p.volume = 0 } catch (e: Exception) {} // silent during skeleton
        val skelGen = loadGeneration; val skelStart = startMs
        handler.postDelayed({
            if (skelGen == loadGeneration) {
                skeletonUntilMs = 0
                // Start from the real start/resume point, not 2s in.
                try {
                    val t = player?.time ?: 0
                    if (t > skelStart + 400 && t < skelStart + 4500)
                        player?.time = skelStart
                } catch (e: Exception) {}
                try { player?.volume = boostPercent } catch (e: Exception) {}
                skeletonOverlay?.animate()?.alpha(0f)?.setDuration(220)
                    ?.withEndAction { skeletonOverlay?.visibility = View.GONE }?.start()
                hideBlackCover()
            }
        }, 2000)
        applyEqualizerState() // EQ only if user switched it On
        // Small resume popup just above the timeline (not for decoder retry)
        if (startMs >= 5000 && !software) showResumePill(startMs) else hideResumePillNow()
        rateRamp?.let { handler.removeCallbacks(it) }; rateRamp = null
        try { p.setRate(speed) } catch (e: Exception) {}; currentRate = speed
        updatePlayIcon()
        armWatchdog(startMs)
    }

    /** Landscape video opens landscape, portrait video opens portrait.
     *  Cached per file: re-opening it with the retriever on every retry /
     *  next-previous blocked the UI thread right at video start. */
    private fun autoOrient(uri: Uri) {
        orientCache[uri.toString()]?.let { landscape ->
            if (!manualOrientation) requestedOrientation =
                if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            return
        }
        run {
            var w = 0; var h = 0; var rot = 0
            // Private-vault videos are plain files in our own folder:
            // read metadata by PATH (same way library thumbnails do),
            // not through a content-resolver fd. For content URIs keep
            // the fd OPEN while extracting — the old code closed it
            // right after setDataSource, before extractMetadata ran,
            // which can leave width/height/rotation empty and the
            // first Fit rect guessed. Fall back to the other route if
            // the first gives no size.
            fun readWith(r: MediaMetadataRetriever) {
                w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            }
            fun tryPath(): Boolean = try {
                val path = uri.path
                if (uri.scheme == "file" && !path.isNullOrEmpty()) {
                    val r = MediaMetadataRetriever()
                    try { r.setDataSource(path); readWith(r) }
                    finally { try { r.release() } catch (e: Exception) {} }
                    w > 0 && h > 0
                } else false
            } catch (e: Exception) { false }
            fun tryFd(): Boolean = try {
                val r = MediaMetadataRetriever()
                try {
                    contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        r.setDataSource(pfd.fileDescriptor); readWith(r) }
                } finally { try { r.release() } catch (e: Exception) {} }
                w > 0 && h > 0
            } catch (e: Exception) { false }
            fun tryUri(): Boolean = try {
                val r = MediaMetadataRetriever()
                try { r.setDataSource(this, uri); readWith(r) }
                finally { try { r.release() } catch (e: Exception) {} }
                w > 0 && h > 0
            } catch (e: Exception) { false }
            if (uri.scheme == "file") { if (!tryPath()) tryFd() }
            else if (uri.scheme == "content") { if (!tryFd()) tryUri() }
            else tryUri()
            // Retriever cannot read some vertical MKV/HEVC files: without
            // size+rotation the rect was guessed and vertical videos
            // zoomed/shrank. MediaExtractor reads those containers.
            if (w <= 0 || h <= 0 || rot == 0) try {
                val ex = android.media.MediaExtractor()
                try {
                    if (uri.scheme == "file" && !uri.path.isNullOrEmpty())
                        ex.setDataSource(uri.path!!)
                    else ex.setDataSource(this@PlayerActivity, uri, null)
                    for (t in 0 until ex.trackCount) {
                        val f = ex.getTrackFormat(t)
                        if ((f.getString(android.media.MediaFormat.KEY_MIME) ?: "")
                                .startsWith("video/")) {
                            val ew = if (f.containsKey(android.media.MediaFormat.KEY_WIDTH))
                                f.getInteger(android.media.MediaFormat.KEY_WIDTH) else 0
                            val eh = if (f.containsKey(android.media.MediaFormat.KEY_HEIGHT))
                                f.getInteger(android.media.MediaFormat.KEY_HEIGHT) else 0
                            val erot = if (f.containsKey(android.media.MediaFormat.KEY_ROTATION))
                                f.getInteger(android.media.MediaFormat.KEY_ROTATION) else 0
                            if (ew > 0 && eh > 0 && (w <= 0 || h <= 0 ||
                                    (rot == 0 && (erot == 90 || erot == 270)))) {
                                w = ew; h = eh; rot = erot
                            }
                            break
                        }
                    }
                } finally { try { ex.release() } catch (e: Exception) {} }
            } catch (e: Exception) {}
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            if (w > 0 && h > 0) {
                orientCache[uri.toString()] = w > h
                ratioCache[uri.toString()] = w.toFloat() / h
                if (!manualOrientation) requestedOrientation =
                    if (w > h) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }
    private fun shortName(name: String): String =
        if (name.length > 26) name.take(25).trimEnd() + "\u2026" else name
    private fun cancelWatchdog() {
        playWatchdog?.let { handler.removeCallbacks(it) }; playWatchdog = null
    }
    /** If nothing is playing shortly after start, retry once in software decode. */
    private fun armWatchdog(startMs: Long) {
        cancelWatchdog()
        val r = Runnable {
            val p = player ?: return@Runnable
            if (!ended && !p.isPlaying && p.time <= 0) onPlaybackError()
        }
        playWatchdog = r
        val scheme = uris.getOrNull(currentIndex)?.scheme
        val network = scheme == "http" || scheme == "https" || scheme == "rtsp"
        handler.postDelayed(r, if (network) 15000 else 4500) // slow network != decoder failure
    }
    /** Solid-green corruption check, run under the black cover ~800ms
     *  after Playing. Samples the centre of the surface via PixelCopy:
     *  if most sampled pixels are saturated green (G far above R and B),
     *  the decoder's chroma never arrived -- escalate decoder tier,
     *  reload at the same position, remember the tier for this video.
     *  Two consecutive green samples required, so a genuinely green
     *  scene or one bad first frame never triggers a reload. Any
     *  PixelCopy failure just reveals the video (never trap on black). */
    private fun checkGreenFrame(gen: Int, attempt: Int) {
        if (gen != loadGeneration || audioOnly || blackCover?.visibility != View.VISIBLE) { hideBlackCover(); return }
        greenCheckGen = gen
        if (!::playerView.isInitialized || playerView.width <= 0 || playerView.height <= 0) {
            greenCheckGen = -1; hideBlackCover(); return
        }
        val bmp = try { Bitmap.createBitmap(96, 54, Bitmap.Config.ARGB_8888) }
            catch (e: Exception) { greenCheckGen = -1; hideBlackCover(); return }
        try {
            android.view.PixelCopy.request(playerView, bmp, { result ->
                if (gen != loadGeneration) { try { bmp.recycle() } catch (e: Exception) {}; return@request }
                var green = 0; var total = 0
                if (result == android.view.PixelCopy.SUCCESS) {
                    // centre 70% only: letterbox bars / overlays excluded
                    var y = 8
                    while (y < 46) {
                        var x = 14
                        while (x < 82) {
                            val px = bmp.getPixel(x, y)
                            val r = android.graphics.Color.red(px)
                            val g = android.graphics.Color.green(px)
                            val b = android.graphics.Color.blue(px)
                            total++
                            if (g > 80 && g > r * 17 / 10 && g > b * 17 / 10) green++
                            x += 4
                        }
                        y += 4
                    }
                }
                try { bmp.recycle() } catch (e: Exception) {}
                val corrupted = total > 0 && green * 100 / total >= 55
                when {
                    corrupted && attempt == 0 ->
                        handler.postDelayed({ if (gen == loadGeneration) checkGreenFrame(gen, 1) }, 600)
                    corrupted && decoderTier < 2 -> {
                        val pos = player?.time?.coerceAtLeast(0) ?: 0
                        val next = decoderTier + 1
                        uris.getOrNull(currentIndex)?.let { u ->
                            try { getSharedPreferences("evp", MODE_PRIVATE).edit()
                                .putInt("decoderTier_" + u.hashCode(), next).apply() }
                            catch (e: Exception) {}
                        }
                        toast("Fixing video colour\u2026")
                        greenCheckGen = -1
                        loadIndex(currentIndex, pos, tier = next)
                    }
                    else -> { greenCheckGen = -1; hideBlackCover() }
                }
            }, handler)
        } catch (e: Exception) { greenCheckGen = -1; hideBlackCover() }
    }

    private fun onPlaybackError() {
        cancelWatchdog()
        if (decoderTier < 2) {
            // this decoder failed on this file/phone: next tier down
            val pos = player?.time?.coerceAtLeast(0) ?: 0
            toast("Trying another decoder\u2026")
            loadIndex(currentIndex, pos, tier = decoderTier + 1)
        } else {
            endHoldSpeed()
            hideBlackCover(animated = false)
            // Play button retries from here instead of a dead paused state.
            ended = true; focusPaused = false
            errorResumeMs = player?.time?.coerceAtLeast(0) ?: 0
            val scheme = uris.getOrNull(currentIndex)?.scheme
            val network = scheme == "http" || scheme == "https" || scheme == "rtsp"
            val name = titles.getOrNull(currentIndex) ?: "this file"
            toast(if (network) "Cannot play — check internet connection" else "Cannot play: $name")
            if (::metaView.isInitialized) metaView.text = "Cannot play this file"
            updatePlayIcon(); setControls(true)
        }
    }


    // ---------- Up Next countdown (5-6s, thumbnail, Play now / Exit) ----------
    private fun cancelNextCountdown() {
        nextCountdown?.let { handler.removeCallbacks(it) }; nextCountdown = null
        nextPendingIndex = -1
        nextOverlay?.let { ov -> (ov.parent as? ViewGroup)?.removeView(ov) }
        nextOverlay = null
    }
    private fun showNextCountdown(nextIndex: Int) {
        cancelNextCountdown()
        ended = true; updatePlayIcon(); setControls(true)
        nextPendingIndex = nextIndex
        val nextUri = uris.getOrNull(nextIndex) ?: return
        // Small bar on the RIGHT, just above the timeline -- not a big
        // centre card, no dim over the video.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@PlayerActivity, 18f, 235); elevation = dp(18f).toFloat()
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }
        val thumb = ImageView(this).apply {
            // Centre-crop always: portrait thumbs fill their tall box,
            // landscape fill the wide box -- never stretched/squeezed.
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(28, 28, 28))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cdp(10f).toFloat())
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(92f), dp(54f))
        }
        bar.addView(thumb)
        pool.execute {
            var bmp: Bitmap? = null
            try {
                bmp = if (Build.VERSION.SDK_INT >= 29)
                    contentResolver.loadThumbnail(nextUri, android.util.Size(480, 480), null)
                else null
            } catch (e: Exception) {}
            if (bmp == null) try {
                val r = MediaMetadataRetriever()
                r.setDataSource(this@PlayerActivity, nextUri)
                bmp = r.getFrameAtTime(1_000_000)
                r.release()
            } catch (e: Exception) {}
            val b = bmp
            if (b != null) runOnUiThread {
                if (nextPendingIndex == nextIndex) {
                    // Box follows the thumbnail's own shape.
                    thumb.layoutParams = if (b.height > b.width)
                        LinearLayout.LayoutParams(dp(40f), dp(60f))
                    else LinearLayout.LayoutParams(dp(92f), dp(54f))
                    thumb.setImageBitmap(b)
                }
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), 0, dp(8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val countText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD; maxLines = 1
        }
        texts.addView(countText)
        texts.addView(TextView(this).apply {
            text = shortName(titles.getOrNull(nextIndex) ?: "Next video")
            setTextColor(Color.argb(205, 255, 255, 255)); textSize = 12f
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        bar.addView(texts)
        fun nextBtn(label: String, primary: Boolean, run: () -> Unit) = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = cdp(12f).toFloat()
                setColor(if (primary) Color.WHITE else Color.rgb(52, 52, 52)) }
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                if (!primary) leftMargin = dp(6f) }
            rubberDrag { run() }
        }
        bar.addView(nextBtn("Play now", true) {
            val i = nextPendingIndex; cancelNextCountdown()
            if (i >= 0) loadIndex(i, 0) })
        bar.addView(nextBtn("Cancel", false) {
            cancelNextCountdown(); ended = true; updatePlayIcon() })
        val panelH = bottomPanel?.height ?: 0
        val aboveTimeline = if (panelH > 0)
            panelH + dp(if (portrait) 14f else 2f) + dp(10f)
        else dp(if (portrait) 170f else 110f)
        val lp = FrameLayout.LayoutParams(
            minOf(dp(360f), (resources.displayMetrics.widthPixels * 0.92f).toInt()), -2,
            Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(14f); bottomMargin = aboveTimeline }
        nextOverlay = bar
        root.addView(bar, lp)
        bar.alpha = 0f; bar.translationX = dp(36f).toFloat()
        bar.animate().alpha(1f).translationX(0f).setDuration(240)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
        var left = 6
        countText.text = "Up next in $left"
        val tick = object : Runnable {
            override fun run() {
                if (nextPendingIndex != nextIndex) return
                left--
                if (left <= 0) {
                    val i = nextPendingIndex; cancelNextCountdown()
                    if (i >= 0) loadIndex(i, 0)
                } else {
                    countText.text = "Up next in $left"
                    nextCountdown = this; handler.postDelayed(this, 1000)
                }
            }
        }
        nextCountdown = tick; handler.postDelayed(tick, 1000)
    }

    private fun onEnded() {
        if (sleepAtEnd) {
            sleepAtEnd = false; sleepChoice = 0; ended = true
            try { player?.pause() } catch (e: Exception) {}
            timeline.setPlaying(false, speed)
            updatePlayIcon(); toast("Sleep timer: paused at end of video"); return
        }
        when {
            repeatMode == 1 -> loadIndex(currentIndex, 0)
            currentIndex + 1 < uris.size -> showNextCountdown(currentIndex + 1)
            repeatMode == 2 && uris.isNotEmpty() -> showNextCountdown(0)
            else -> { ended = true; updatePlayIcon()
                uris.getOrNull(currentIndex)?.let { u ->
                    getSharedPreferences("evp", MODE_PRIVATE).edit()
                        .remove("pos_${u.hashCode()}").apply() } }
        }
    }

    // ---------- UI ----------
    private val portrait get() = resources.configuration.orientation ==
        android.content.res.Configuration.ORIENTATION_PORTRAIT

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        endHoldSpeed()
        val wasPopupShowing = ::popup.isInitialized && popup.isShowing
        if (wasPopupShowing) popup.dismiss(instant = true)
        buildUi(); popup = makePopup() // keep VLC surface attached: rotate must not restart video // callbacks must survive rotation (three-dot)
        // Rotate mid-play keeps the frame; rotate at the very start
        // must not reveal the green first frame either.
        if ((player?.time ?: 0) > 300) hideBlackCover(animated = false) else showBlackCover()
        attachVideo()
        root.post { // new orientation size: force libVLC to the new window size at once
            setVoutWindowSize(playerView.width, playerView.height, force = true); applyFill()
        }
        titleView.text = shortName(titles.getOrNull(currentIndex) ?: "")
        updatePlayIcon()
        // Restore timeline/time immediately instead of stale 0:00 until next tick
        player?.let { p ->
            timeline.durationMs = p.length.coerceAtLeast(0)
            timeline.positionMs = p.time.coerceAtLeast(0)
            timeView.text = fmtTime(p.time.coerceAtLeast(0)) + " / " + fmtTime(p.length.coerceAtLeast(0))
        }
        root.post { applyFill() }
        // Rotation layout can settle late on some phones: re-apply once
        // the new landscape/portrait size is final so Fill/Fit never
        // stays in the old orientation's rect.
        handler.postDelayed({ if (!isFinishing) applyFill() }, 180)
        handler.postDelayed({ if (!isFinishing) applyFill() }, 450)
        if (isInPictureInPictureMode || enteringPip) {
            controls.visibility = View.GONE; hud.visibility = View.GONE; thumbBox.visibility = View.GONE
        } else { setControls(true); scheduleHide(); updateZoomPill() }
    }

    private fun buildUi() {
        // Rotate fix: keep the SAME root + SurfaceView attached to the window
        // and rebuild only the overlays. Detaching/re-adding the SurfaceView
        // (old code) destroyed its surface, so libVLC showed black for a
        // while after every rotate until it recovered on its own.
        val reuseRoot = ::root.isInitialized && ::playerView.isInitialized && playerView.parent === root
        if (reuseRoot) {
            for (i in root.childCount - 1 downTo 0) {
                val child = root.getChildAt(i)
                if (child !== playerView) root.removeViewAt(i)
            }
        } else {
            root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
            if (::playerView.isInitialized) (playerView.parent as? android.view.ViewGroup)?.removeView(playerView)
            else playerView = SurfaceView(this)
        }
        playerView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { attachVideo() }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                // Surface/config change: libVLC window = new screen
                // size, then re-centre (applyFill re-sets it too).
                if (w > 0 && h > 0) setVoutWindowSize(
                    if (::root.isInitialized && root.width > 0) root.width else w,
                    if (::root.isInitialized && root.height > 0) root.height else h)
                root.post { applyFill() }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // New surface starts with a default buffer: forget the
                // old fixed size or setFixedSize is skipped as "same"
                // and vertical video renders into a wrong-aspect buffer.
                lastBufferW = -1; lastBufferH = -1; lastVoutW = -1; lastVoutH = -1
                detachVideo()
            }
        })
        root.setPadding(0, 0, 0, 0)
        root.clipChildren = true; root.clipToPadding = true // Fill overflow is cropped, not drawn over UI
        if (!reuseRoot) {
            root.addView(playerView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
                if ((r - l) != (orr - ol) || (b - t) != (ob - ot)) root.post { applyFill() }
            }
        }

        // Black cover over the video only: hides the decoder's green
        // first frame / previous video until real frames flow.
        val coverWasVisible = blackCover?.visibility == View.VISIBLE
        blackCover = View(this).apply {
            setBackgroundColor(Color.BLACK); isClickable = false; isFocusable = false
            visibility = if (coverWasVisible) View.VISIBLE else View.GONE
        }
        root.addView(blackCover, FrameLayout.LayoutParams(-1, -1))

        // Plain black loading screen: nothing spinning/showing.
        skeletonOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK); isClickable = false; isFocusable = false
            visibility = View.GONE
        }
        root.addView(skeletonOverlay, FrameLayout.LayoutParams(-1, -1))

        // Blue light filter: warm overlay over the VIDEO only (under the
        // gesture layer and controls, never blocks touches, UI stays true).
        blueLightOverlay = View(this).apply {
            isClickable = false; isFocusable = false
            setBackgroundColor(Color.argb(Prefs.blueLightAlpha(this@PlayerActivity), 255, 154, 60))
        }
        blueAlphaCurrent = Prefs.blueLightAlpha(this)
        root.addView(blueLightOverlay, FrameLayout.LayoutParams(-1, -1))

        audioOnlyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            visibility = if (audioOnly) View.VISIBLE else View.GONE
            background = pageBg(this@PlayerActivity)
            addView(ImageView(this@PlayerActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = LinearLayout.LayoutParams(dp(120f), dp(120f))
            })
            addView(TextView(this@PlayerActivity).apply {
                text = "Audio Only"; setTextColor(Prefs.fg(this@PlayerActivity)); textSize = 18f; gravity = Gravity.CENTER
            })
        }
        root.addView(audioOnlyView, FrameLayout.LayoutParams(-1, -1))
        playerView.visibility = if (audioOnly) View.INVISIBLE else View.VISIBLE

        val gesture = View(this)
        root.addView(gesture, FrameLayout.LayoutParams(-1, -1))
        attachGestures(gesture)

        controls = FrameLayout(this)
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))

        // No faint black scrim over the video (removed: ~5-11% overlay was visible)

        // Back + title + meta, top-left, plain (no pill) like the picture
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        titlePanel = titleCol
        val backBtn = plainButton(this, R.drawable.ic_caret_left, null, 38f) { finish() }
        titleCol.addView(backBtn)
        titleCol.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(2f), dp(2f), 0, 0)
            titleView = TextView(this@PlayerActivity).apply {
                setTextColor(Color.WHITE); textSize = if (portrait) 19f else 21f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setShadowLayer(8f, 0f, 2f, Color.argb(210, 0, 0, 0))
            }
            metaView = TextView(this@PlayerActivity).apply {
                text = ""; setTextColor(Color.argb(215, 255, 255, 255)); textSize = 12.5f
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setShadowLayer(6f, 0f, 2f, Color.argb(210, 0, 0, 0))
            }
            addView(titleView); addView(metaView)
        })
        controls.addView(titleCol, FrameLayout.LayoutParams(
            dp(if (portrait) 158f else 350f), -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(10f); topMargin = dp(16f)
        })

        // ONE Lock button, left side, under the title: solid corner square + label
        val lockCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; tag = "lock"
        }
        val lockBtn = glassButton(this, R.drawable.ic_lock, null, 34f) { toggleLock() }
        lockBtn.background = glassBg(this, 14f, 86)
        lockCol.addView(lockBtn)
        lockCol.addView(TextView(this).apply {
            text = "Lock"; setTextColor(Color.WHITE); textSize = 9f; gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.argb(210, 0, 0, 0))
            setPadding(0, dp(3f), 0, 0)
        })
        controls.addView(lockCol, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(20f); topMargin = dp(78f)
        })

        // Top options: plain icon+label, no boxes, slightly left from the edge
        val topRow = LinearLayout(this).apply { clipChildren=false; clipToPadding=false;
            orientation = LinearLayout.HORIZONTAL
            background = glassBg(this@PlayerActivity, 24f, 118)
            elevation = dp(10f).toFloat()
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
        }
        topPanel = topRow
        fun top(icon: Int, label: String?, action: (View) -> Unit) {
            // ONE rubber/click handler only (no double registration blocking taps)
            // Press-hold opens options, drag finger, release selects (iPhone style)
            lateinit var b: LinearLayout
            val hold = label == null // three-dot
            b = plainButton(this, icon, label, if (portrait) 48f else 46f,
                onHold = if (hold) ({ action(b) }) else null,
                onDragRaw = if (hold) ({ x, y -> popup.highlightAt(x, y) }) else null,
                onReleaseRaw = if (hold) ({ x, y -> popup.selectAt(x, y) }) else null
            ) { action(b) }
            b.isClickable = true; b.isFocusable = true
            if (label == null) b.contentDescription = "More options"
            topRow.addView(b)
        }
        if (portrait) {
            top(R.drawable.ic_picture_in_picture, "Background\nPlay") { backgroundPlay() }
            top(R.drawable.ic_music_note, "Audio\nOnly") { toggleAudioOnly() }
            top(R.drawable.ic_dots_three_vertical, null) { v -> threeDotPopup(v) }
        } else {
            top(R.drawable.ic_picture_in_picture, "Background\nPlay") { backgroundPlay() }
            top(R.drawable.ic_music_note, "Audio\nOnly") { toggleAudioOnly() }
            top(R.drawable.ic_eye, "Blue\nLight") { v -> blueLightPopup(v) }
            top(R.drawable.ic_moon, "Sleep\nTimer") { v -> sleepPopup(v) }
            top(R.drawable.ic_playlist, "Playlist") { v -> playlistPopup(v) }
            top(R.drawable.ic_share, "Share") { shareCurrent() }
            top(R.drawable.ic_dots_three_vertical, null) { v -> threeDotPopup(v) }
        }
        val topBlur = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY; alpha = 0f; visibility = View.GONE // blur removed
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cdp(11f).toFloat())
                }
            }
            clipToOutline = false // dragged/scaled buttons must not enter a black clipped box
        }
        topBlurBackdrop = topBlur
        // solid panel instead of blur backdrop
        topRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val lp = topBlur.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && topRow.width > 0 &&
                (lp.width != topRow.width || lp.height != topRow.height)) {
                lp.width = topRow.width; lp.height = topRow.height; topBlur.layoutParams = lp
            }
        }
        controls.addView(topBlur, FrameLayout.LayoutParams(dp(180f), dp(60f), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(18f); topMargin = dp(16f)
        })
        controls.addView(topRow, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(18f); topMargin = dp(16f)
        })

        // Bottom: solid low-opacity corner panel (no blur)
        val bottom = LinearLayout(this).apply { clipChildren=false; clipToPadding=false;
            orientation = LinearLayout.VERTICAL
            background = glassBg(this@PlayerActivity, 28f, 118)
            elevation = dp(12f).toFloat()
            if (!portrait) setPadding(dp(16f), dp(2f), dp(16f), dp(2f))
            else setPadding(dp(14f), dp(8f), dp(14f), dp(10f))
        }
        bottomPanel = bottom
        // Timeline row: time LEFT only, timeline, Fill + Fullscreen RIGHT beside timeline
        val tlRow = LinearLayout(this).apply { clipChildren=false; clipToPadding=false; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        timeView = TextView(this).apply {
            text = "0:00"; setTextColor(Color.WHITE); textSize = if (portrait) 15f else 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setShadowLayer(7f, 0f, 2f, Color.argb(230, 0, 0, 0))
            setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
            layoutParams = LinearLayout.LayoutParams(dp(62f), -2).apply { rightMargin = dp(6f) }
        }
        tlRow.addView(timeView)
        timeline = TimelineView(this).apply { compact = !portrait; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        timeline.onScrub = { pos, finished, frac -> onScrub(pos, finished, frac) }
        timeline.onScrubCancel = { thumbBox.visibility = View.GONE }
        tlRow.addView(timeline)
        tlRow.addView(spacer(this, 10f))
        lateinit var fillBtn: LinearLayout
        fillBtn = plainButton(this, R.drawable.ic_arrows_out_simple, fillModes[fillIndex],
            if (portrait) 40f else 34f, heightDp = if (portrait) null else 36f,
            onHold = { fillPopup(fillBtn) },
            onDragRaw = { x, y -> popup.highlightAt(x, y) },
            onReleaseRaw = { x, y -> popup.selectAt(x, y) }) { cycleFill() }
        fillLabelView = fillBtn.getChildAt(1) as? TextView
        tlRow.addView(fillBtn)
        val fullBtn = plainButton(this, R.drawable.ic_corners_out, "Fullscreen", if (portrait) 50f else 40f, heightDp = if (portrait) null else 36f) { toggleFullscreen() }
        tlRow.addView(fullBtn)
        bottom.addView(tlRow)

        // Buttons row
        val btnRow = LinearLayout(this).apply { clipChildren=false; clipToPadding=false
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(if (portrait) 2f else 0f), 0, 0)
        }
        if (portrait) {
            btnRow.addView(controllerButton(R.drawable.ic_skip_back, 34f) { previous() })
            btnRow.addView(spacer(this, 10f))
            val playBtn = controllerButton(R.drawable.ic_pause, 44f) { togglePlay() }
            playBtnIcon = playBtn.getChildAt(0) as ImageView
            btnRow.addView(playBtn)
            btnRow.addView(spacer(this, 10f))
            btnRow.addView(controllerButton(R.drawable.ic_skip_forward, 34f) { next() })
        } else {
            val prev = plainButton(this, R.drawable.ic_skip_back, null, 40f, heightDp = 36f) { previous() }
            (prev.getChildAt(0) as ImageView).layoutParams = LinearLayout.LayoutParams(dp(22f), dp(22f))
            btnRow.addView(prev); btnRow.addView(spacer(this, 12f))
            val playBtn = controllerButton(R.drawable.ic_pause, 34f) { togglePlay() }
            playBtnIcon = playBtn.getChildAt(0) as ImageView
            (playBtn.getChildAt(0) as ImageView).layoutParams = LinearLayout.LayoutParams(dp(22f), dp(22f))
            btnRow.addView(playBtn); btnRow.addView(spacer(this, 12f))
            val next = plainButton(this, R.drawable.ic_skip_forward, null, 40f, heightDp = 36f) { next() }
            (next.getChildAt(0) as ImageView).layoutParams = LinearLayout.LayoutParams(dp(22f), dp(22f))
            btnRow.addView(next)
            btnRow.addView(View(this).apply {
                setBackgroundColor(Color.argb(70, 255, 255, 255))
                layoutParams = LinearLayout.LayoutParams(dp(1f), dp(36f)).apply {
                    leftMargin = dp(18f); rightMargin = dp(6f) }
            })
        }
        btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        fun small(icon: Int, label: String, sub: String? = null, action: (View) -> Unit) {
            val w = if (portrait) 44f else 42f
            lateinit var b: LinearLayout
            val hold = label in listOf("Speed", "Audio\nTrack", "Subtitle", "Equalizer")
            b = plainButton(this, icon, label, w, sub, heightDp = if (portrait) null else 36f,
                onHold = if (hold) ({ action(b) }) else null,
                onDragRaw = if (hold) ({ x, y -> popup.highlightAt(x, y) }) else null,
                onReleaseRaw = if (hold) ({ x, y -> popup.selectAt(x, y) }) else null
            ) { action(b) }
            b.isClickable = true; b.isFocusable = true
            if (label == "Speed") speedValueView = b.findViewWithTag("sub")
            btnRow.addView(b)
        }
        val speedLabel = if (speed == 1f) "1x" else "${speed}x"
        if (portrait) {
            // Portrait bottom kept light: no Loop, no Subtitle here (both in three-dot)
            small(R.drawable.ic_speaker_high, "Audio\nTrack") { v -> audioTrackPopup(v) }
            small(R.drawable.ic_gauge, "Speed", speedLabel) { v -> speedPopup(v) }
            small(R.drawable.ic_arrows_clockwise, "Rotate") { rotate() }
        } else {
            small(R.drawable.ic_arrows_clockwise, "Rotate") { rotate() }
            small(R.drawable.ic_repeat, "Loop") { cycleLoop() }
            small(R.drawable.ic_speaker_high, "Audio\nTrack") { v -> audioTrackPopup(v) }
            small(R.drawable.ic_subtitles, "Subtitle") { v -> subtitlePopup(v) }
            small(R.drawable.ic_sliders_horizontal, "Equalizer") { v -> equalizerPopup(v) }
            small(R.drawable.ic_camera, "Screenshot") { screenshot() }
            small(R.drawable.ic_gauge, "Speed", speedLabel) { v -> speedPopup(v) }
        }
        bottom.addView(btnRow)

        val blur = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            alpha = 0f; visibility = View.GONE // blur removed
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cdp(12f).toFloat())
                }
            }
            clipToOutline = false // dragged/scaled buttons must not enter a black clipped box
        }
        blurBackdrop = blur
        // solid panel instead of blur backdrop
        val bottomLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(14f); rightMargin = dp(14f); bottomMargin = dp(if (portrait) 14f else 2f)
        }
        // backdrop height follows the panel after layout
        bottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val lp = blur.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && bottom.height > 0 && lp.height != bottom.height) {
                lp.height = bottom.height; blur.layoutParams = lp
            }
        }
        controls.addView(blur, FrameLayout.LayoutParams(-1, dp(120f), Gravity.BOTTOM).apply {
            leftMargin = dp(14f); rightMargin = dp(14f)
            bottomMargin = dp(if (portrait) 14f else 2f)
        })
        controls.addView(bottom, bottomLp)

        // Small resume popup sitting just above the timeline/bottom panel:
        // "Resumed from 12:34" + Start over. Solid, no gradient, no border.
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@PlayerActivity, 18f, 215)
            elevation = dp(14f).toFloat()
            setPadding(dp(12f), dp(6f), dp(6f), dp(6f))
            visibility = View.GONE; tag = "resumePill"
        }
        resumePill = pill
        pill.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_clock_counter_clockwise)
            setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { rightMargin = dp(7f) }
        })
        resumePillText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        pill.addView(resumePillText)
        pill.addView(TextView(this).apply {
            text = "Start over"; setTextColor(Color.WHITE); textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12f), dp(4f), dp(8f), dp(4f))
            isClickable = true
            setOnClickListener {
                // Restart this video from 0 and forget the saved point
                pendingResumeMs = 0; pendingSeekMs = 0
                pendingSeekAt = System.currentTimeMillis()
                try { player?.time = 0 } catch (e: Exception) {}
                timeline.positionMs = 0; timeView.text = fmtTime(0) + " / " + fmtTime(player?.length?.coerceAtLeast(0) ?: 0)
                uris.getOrNull(currentIndex)?.let { u ->
                    val title = titles.getOrNull(currentIndex) ?: ""
                    val ed = getSharedPreferences("evp", MODE_PRIVATE).edit()
                        .remove("pos_${u.hashCode()}")
                    if (title.isNotBlank()) ed.remove("pos_title_${title.hashCode()}")
                    ed.apply()
                }
                hideResumePillNow(); scheduleHide()
            }
        })
        controls.addView(pill, FrameLayout.LayoutParams(-2, -2,
            Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(18f)
            bottomMargin = dp(if (portrait) 158f else 98f) // refined after panel layout
        })
        // Keep the pill exactly above the timeline panel in both orientations
        bottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val lp = pill.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && bottom.height > 0) {
                val want = bottomLp.bottomMargin + bottom.height + dp(8f)
                if (lp.bottomMargin != want) { lp.bottomMargin = want; pill.layoutParams = lp }
            }
        }
        if (resumePillUntil > System.currentTimeMillis() && resumePillMs >= 5000) {
            resumePillText?.text = "Resumed from ${fmtTime(resumePillMs)}"
            pill.visibility = View.VISIBLE; pill.alpha = 1f
        }

        // Clear Zoom-out option: while zoomed, a visible pill stays above
        // the bottom panel (not just a fading HUD) — tap it to zoom back out.
        val zp = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@PlayerActivity, 18f, 225); elevation = dp(16f).toFloat()
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f)); visibility = View.GONE; tag = "zoomPill"
        }
        zoomPill = zp
        zp.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_shrink); setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply { rightMargin = dp(7f) } })
        zoomPillText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD }
        zp.addView(zoomPillText)
        zp.rubberDrag() {
            if (!locked) { resetZoom(); showHud(R.drawable.ic_shrink, "Zoom 100%", 0f); hideHudSoon() } }
        // In root, NOT controls: controls auto-hide while zoomed, and the
        // zoom-out pill must stay visible/tappable above the bottom panel.
        root.addView(zp, FrameLayout.LayoutParams(-2, -2,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(if (portrait) 210f else 150f) })
        bottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val lp = zp.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && bottom.height > 0) {
                val want = bottomLp.bottomMargin + bottom.height + dp(52f)
                if (lp.bottomMargin != want) { lp.bottomMargin = want; zp.layoutParams = lp }
            }
        }
        updateZoomPill()

        // Scrub thumbnail preview above timeline
        thumbBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            background = glassBg(this@PlayerActivity, 16f, 200); setPadding(dp(6f), dp(6f), dp(6f), dp(4f))
        }
        thumbPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(128f), dp(72f))
        }
        thumbTime = TextView(this).apply { setTextColor(Prefs.fg(this@PlayerActivity)); textSize = 12f; gravity = Gravity.CENTER }
        thumbBox.addView(thumbPreview); thumbBox.addView(thumbTime)
        root.addView(thumbBox, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(if (portrait) 150f else 104f)
        })

        // Centre medium square rounded volume/brightness HUD (icon + bar + %)
        hud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            background = glassBg(this@PlayerActivity, 30f, 150)
            elevation = dp(12f).toFloat()
            setPadding(dp(20f), dp(18f), dp(20f), dp(16f))
        }
        hudIcon = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(dp(42f), dp(42f)) }
        hudBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = glassBg(this@PlayerActivity, 3f, 80)
            layoutParams = LinearLayout.LayoutParams(dp(104f), dp(5f)).apply { topMargin = dp(14f) }
        }
        hudFill = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = cdp(3f).toFloat(); setColor(Color.WHITE) }
            layoutParams = LinearLayout.LayoutParams(dp(52f), dp(5f))
        }
        hudBar.addView(hudFill)
        hudText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
            setPadding(0, dp(8f), 0, 0)
        }
        hud.addView(hudIcon); hud.addView(hudBar); hud.addView(hudText)
        root.addView(hud, FrameLayout.LayoutParams(dp(152f), dp(152f), Gravity.CENTER))

        // Hold-2x pill: small, solid, top centre, never intercepts touches.
        holdPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@PlayerActivity, 18f, 225); elevation = dp(18f).toFloat()
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            visibility = View.GONE; isClickable = false; isFocusable = false; tag = "holdPill"
            addView(ImageView(this@PlayerActivity).apply {
                setImageResource(R.drawable.ic_fast_forward); setColorFilter(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { rightMargin = dp(6f) } })
            addView(TextView(this@PlayerActivity).apply {
                text = "2x"; setTextColor(Color.WHITE); textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD })
        }
        root.addView(holdPill, FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(if (portrait) 84f else 72f) })
        if (holdSpeedActive) holdPill?.visibility = View.VISIBLE

        // Centre double-tap play/pause feedback: brief solid icon, no touch.
        centreFeedback = ImageView(this).apply {
            background = glassBg(this@PlayerActivity, 36f, 205); elevation = dp(16f).toFloat()
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
            visibility = View.GONE; isClickable = false; isFocusable = false
        }
        root.addView(centreFeedback, FrameLayout.LayoutParams(dp(76f), dp(76f), Gravity.CENTER))

        if (locked) applyLockVisibility() // rotate while locked keeps only Lock
        if (!reuseRoot) setContentView(root)
        if (isInPictureInPictureMode || enteringPip || PlayerHolder.pipActive) hideOverlaysForPip()
    }

    private fun hideOverlaysForPip() {
        if (::popup.isInitialized && popup.isShowing) popup.dismiss(instant = true)
        if (::controls.isInitialized) controls.visibility = View.GONE
        if (::hud.isInitialized) hud.visibility = View.GONE
        if (::thumbBox.isInitialized) thumbBox.visibility = View.GONE
        zoomPill?.visibility = View.GONE
        holdPill?.visibility = View.GONE
        centreFeedback?.visibility = View.GONE
        handler.removeCallbacks(hideRunnable); handler.removeCallbacks(hideHudRunnable)
    }


    /** Prev / play-pause / next: slight fill (not heavy black) + light black shadow
     *  underneath so they look lightly floating/raised and stand out separately. */
    private fun controllerButton(icon: Int, sizeDp: Float, onClick: () -> Unit): LinearLayout {
        val b = glassButton(this, icon, null, sizeDp, onClick)
        b.background = glassBg(this, sizeDp / 2f, 118) // slight fill
        b.elevation = dp(7f).toFloat()
        b.outlineAmbientShadowColor = Color.BLACK
        b.outlineSpotShadowColor = Color.BLACK
        if (Build.VERSION.SDK_INT >= 28) b.outlineSpotShadowColor = Color.argb(160, 0, 0, 0)
        return b
    }

    /** Blur removed: solid low-opacity corner panels need no backdrop. */
    private fun updateGlassBlur() { /* no-op */ }

    // ---------- pinch zoom ----------
    private fun clampZoom() {
        // Zoom OUT below normal (down to 50%) stays perfectly centred.
        if (zoomScale <= 1.001f) { zoomTx = 0f; zoomTy = 0f; return }
        // Gallery-style pan: drag the zoomed video around, edges stop
        // at the screen edges (also when the fit rect is narrower
        // than the screen, e.g. portrait camera video in landscape).
        val maxTx = kotlin.math.abs(playerView.width * zoomScale - root.width) / 2f
        val maxTy = kotlin.math.abs(playerView.height * zoomScale - root.height) / 2f
        zoomTx = zoomTx.coerceIn(-maxTx, maxTx); zoomTy = zoomTy.coerceIn(-maxTy, maxTy)
    }
    private fun applyZoom() {
        // Pivot always the rect centre: a stale pivot from an old rect
        // size shifted the picture to one side when zooming/Fill changed.
        if (playerView.width > 0) { playerView.pivotX = playerView.width / 2f
            playerView.pivotY = playerView.height / 2f }
        clampZoom()
        playerView.scaleX = zoomScale; playerView.scaleY = zoomScale
        playerView.translationX = zoomTx; playerView.translationY = zoomTy
        updateZoomPill()
    }
    private fun updateZoomPill() {
        val pill = zoomPill ?: return
        if (kotlin.math.abs(zoomScale - 1f) > 0.01f && !locked && !isInPictureInPictureMode && !enteringPip) {
            zoomPillText?.text = "Zoom ${(zoomScale * 100).toInt()}%  ·  Reset"
            if (pill.visibility != View.VISIBLE) {
                pill.visibility = View.VISIBLE; pill.alpha = 0f; pill.scaleX = 0.8f; pill.scaleY = 0.8f
                pill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
            }
        } else pill.visibility = View.GONE
    }
    private fun resetZoom(animate: Boolean = true) {
        zoomAnimator?.cancel(); zoomAnimator = null
        if (!animate || (zoomScale == 1f && zoomTx == 0f && zoomTy == 0f)) {
            zoomScale = 1f; zoomTx = 0f; zoomTy = 0f
            if (::playerView.isInitialized) {
                playerView.pivotX = playerView.width / 2f
                playerView.pivotY = playerView.height / 2f }
            applyZoom(); return
        }
        val s0 = zoomScale; val x0 = zoomTx; val y0 = zoomTy
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedFraction
                zoomScale = s0 + (1f - s0) * f; zoomTx = x0 * (1f - f); zoomTy = y0 * (1f - f)
                playerView.scaleX = zoomScale; playerView.scaleY = zoomScale
                playerView.translationX = zoomTx; playerView.translationY = zoomTy
                updateZoomPill()
            }
            start()
        }
    }

    // ---------- hold 2x / centre feedback / audio focus ----------
    private fun startHoldSpeed() {
        if (holdSpeedActive || locked || ended) return
        if (::popup.isInitialized && popup.isShowing) return
        val p = player ?: return
        if (!p.isPlaying) return // paused: hold does nothing, never starts playback
        holdPrevSpeed = speed
        holdSpeedActive = true
        singleTapRunnable?.let { handler.removeCallbacks(it) }; singleTapRunnable = null
        handler.removeCallbacks(hideRunnable) // controls must not toggle while held
        smoothSetRate(2f, 350)
        if (::timeline.isInitialized) timeline.setPlaying(true, 2f)
        holdPill?.apply {
            animate().cancel(); visibility = View.VISIBLE; alpha = 0f
            scaleX = 0.8f; scaleY = 0.8f
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        }
    }
    private fun endHoldSpeed() {
        holdRunnable?.let { handler.removeCallbacks(it) }; holdRunnable = null
        if (!holdSpeedActive) return
        holdSpeedActive = false
        holdPill?.animate()?.cancel(); holdPill?.visibility = View.GONE
        // Restore the chosen speed exactly; `speed` itself was never changed,
        // so the Speed popup/button already show the restored value.
        smoothSetRate(holdPrevSpeed, 350)
        if (::timeline.isInitialized)
            timeline.setPlaying(player?.isPlaying == true, holdPrevSpeed)
        speedValueView?.text = speedLabel(speed).removeSuffix(" Normal")
        if (controlsVisible && player?.isPlaying == true) scheduleHide()
    }
    private fun showCentreFeedback(icon: Int) {
        val fb = centreFeedback ?: return
        fb.setImageResource(icon); fb.setColorFilter(Prefs.icon(this))
        handler.removeCallbacks(centreFeedbackHide)
        fb.animate().cancel(); fb.visibility = View.VISIBLE
        fb.alpha = 0f; fb.scaleX = 0.8f; fb.scaleY = 0.8f
        fb.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.5f)).start()
        handler.postDelayed(centreFeedbackHide, 550)
    }
    private fun requestAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                if (audioFocusRequest == null) audioFocusRequest =
                    android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build())
                        .setOnAudioFocusChangeListener(audioFocusListener)
                        .build()
                audioManager.requestAudioFocus(audioFocusRequest!!)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(audioFocusListener,
                    AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        } catch (e: Exception) {}
    }

    // ---------- gestures ----------
    private fun attachGestures(v: View) {
        var downX = 0f; var downY = 0f; var downT = 0L
        var mode = 0 // 1 seek 2 vol 3 bright 4 pinch 5 pan (zoomed)
        var startPos = 0L; var startVol = 0f; var startBright = 0f
        var startTx = 0f; var startTy = 0f
        var lastTapT = 0L; var lastTapX = 0f
        val pinch = android.view.ScaleGestureDetector(this,
            object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean {
                    mode = 4; lastTapT = 0; endHoldSpeed(); return true
                }
                override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                    val old = zoomScale
                    val new = (old * d.scaleFactor).coerceIn(0.5f, 4f)
                    if (new != old) {
                        // keep the point between the fingers fixed while zooming
                        val cx = root.width / 2f; val cy = root.height / 2f
                        val ratio = new / old
                        zoomTx = (d.focusX - cx) - ((d.focusX - cx) - zoomTx) * ratio
                        zoomTy = (d.focusY - cy) - ((d.focusY - cy) - zoomTy) * ratio
                        zoomScale = new; applyZoom()
                        showHud(R.drawable.ic_expand, "Zoom ${(zoomScale * 100).toInt()}%",
                            (zoomScale - 0.5f) / 3.5f)
                    }
                    return true
                }
            })
        v.setOnTouchListener { _, e ->
            if (locked) return@setOnTouchListener true
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downT = System.currentTimeMillis(); mode = 0
                    // A second press inside the double-tap window must not let
                    // the first tap's delayed controls-toggle fire underneath.
                    if (downT - lastTapT < 340) {
                        singleTapRunnable?.let { handler.removeCallbacks(it) }
                        singleTapRunnable = null
                    }
                    holdRunnable?.let { handler.removeCallbacks(it) }
                    if (!locked && !(::popup.isInitialized && popup.isShowing) &&
                        !touchOnControls(e.x, e.y)) {
                        val r = Runnable {
                            if (mode == 0) { lastTapT = 0; startHoldSpeed() }
                        }
                        holdRunnable = r; handler.postDelayed(r, 400)
                    }
                    startPos = player?.time?.coerceAtLeast(0) ?: 0
                    run {
                        val maxV = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val sys = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        // Unified 0..200: system volume first, then booster.
                        startVol = if (sys >= maxV && boostPercent > 100)
                            boostPercent.toFloat() else sys * 100f / maxV
                    }
                    startBright = brightness; startTx = zoomTx; startTy = zoomTy
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    mode = 4; lastTapT = 0; endHoldSpeed(); true }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 4 || e.pointerCount > 1) return@setOnTouchListener true
                    if (mode == 6) return@setOnTouchListener true // hold cancelled: consume rest
                    val dx = e.x - downX; val dy = e.y - downY
                    if (kotlin.math.hypot(dx, dy) > dp(16f)) {
                        // Moving = swipe seek / volume / brightness / pan, not hold.
                        if (holdSpeedActive) { endHoldSpeed(); mode = 6
                            return@setOnTouchListener true }
                        holdRunnable?.let { handler.removeCallbacks(it) }; holdRunnable = null
                    }
                    if (mode == 0 && (kotlin.math.abs(dx) > dp(24f) || kotlin.math.abs(dy) > dp(24f))) {
                        mode = when {
                            zoomScale > 1.01f -> 5 // zoomed: drag pans the video
                            kotlin.math.abs(dx) > kotlin.math.abs(dy) ->
                                if (Prefs.gestureSeek(this@PlayerActivity)) 1 else 0
                            !Prefs.gestureVolBright(this@PlayerActivity) -> 0
                            downX < v.width / 2 -> 3
                            else -> 2
                        }
                    }
                    when (mode) {
                        5 -> { zoomTx = startTx + dx; zoomTy = startTy + dy; applyZoom() }
                        1 -> { // swipe seek
                            val dur = player?.length?.coerceAtLeast(0) ?: 0
                            if (dur > 0) {
                                val target = (startPos + (dx / v.width * dur)).toLong().coerceIn(0, dur)
                                showHud(R.drawable.ic_fast_forward, fmtTime(target), target.toFloat() / dur)
                                timeline.positionMs = target
                            }
                        }
                        2 -> { // right side: volume 0-100%, then Audio Booster to 200%
                            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val total = (startVol + (-dy / v.height * 200f))
                                .coerceIn(0f, 200f)
                            if (total <= 100f) {
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC,
                                    (total / 100f * max).toInt().coerceIn(0, max), 0)
                                if (boostPercent != 100) applyBoost(100)
                            } else {
                                audioManager.setStreamVolume(
                                    AudioManager.STREAM_MUSIC, max, 0)
                                applyBoost(total.toInt())
                            }
                            showHud(R.drawable.ic_speaker_high,
                                if (total > 100f) "Booster ${total.toInt()}%"
                                else "Volume ${total.toInt()}%",
                                total / 200f)
                        }
                        3 -> { // left side: brightness
                            brightness = (startBright + (-dy / v.height)).coerceIn(0.02f, 1f)
                            window.attributes = window.attributes.apply { screenBrightness = brightness }
                            showHud(R.drawable.ic_sun, "Brightness ${(brightness * 100).toInt()}%", brightness)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val now = System.currentTimeMillis()
                    holdRunnable?.let { handler.removeCallbacks(it) }; holdRunnable = null
                    if (holdSpeedActive || mode == 6) {
                        // Release after hold: restore speed only. No controls
                        // toggle, no double-tap, no seek.
                        endHoldSpeed(); lastTapT = 0; mode = 0
                        return@setOnTouchListener true
                    }
                    when {
                        mode == 1 -> {
                            val dur = player?.length?.coerceAtLeast(0) ?: 0
                            if (dur > 0) seekTo((startPos + ((e.x - downX) / v.width * dur)).toLong().coerceIn(0, dur))
                            hideHudSoon()
                        }
                        mode == 2 || mode == 3 || mode == 5 -> hideHudSoon()
                        mode == 4 -> {
                            if (zoomScale in 0.95f..1.05f) resetZoom() // tiny pinch snaps back
                            hideHudSoon()
                        }
                        now - downT < 260 -> {
                            if (Prefs.gestureDoubleTap(this@PlayerActivity) && now - lastTapT < 320 && kotlin.math.abs(e.x - lastTapX) < dp(80f)) {
                                if (e.x >= v.width / 3f && e.x <= v.width * 2f / 3f) {
                                    // Centre double-tap: pause/play, even while
                                    // zoomed (pill/pinch still zoom out).
                                    lastTapT = 0
                                    val wasEnded = ended
                                    togglePlay()
                                    val playing = wasEnded || player?.isPlaying == true
                                    showCentreFeedback(
                                        if (playing) R.drawable.ic_play else R.drawable.ic_pause)
                                    if (!playing) setControls(true)
                                    mode = 0; return@setOnTouchListener true
                                }
                                if (kotlin.math.abs(zoomScale - 1f) > 0.01f) {
                                    resetZoom(); showHud(R.drawable.ic_expand, "Zoom 100%", 0.14f)
                                    hideHudSoon(); lastTapT = 0
                                    mode = 0; return@setOnTouchListener true
                                }
                                // double-tap sides: -10s / +10s (no on-screen 10s buttons)
                                val delta = if (e.x < v.width / 2) -10_000L else 10_000L
                                // Base on the pending seek target when taps
                                // come fast: player.time still reports the
                                // old position until libVLC settles, so
                                // repeated double-taps would not add up.
                                val base = if (pendingSeekMs >= 0 &&
                                    System.currentTimeMillis() - pendingSeekAt < 2500)
                                    pendingSeekMs else player?.time?.coerceAtLeast(0) ?: 0
                                seekTo(base + delta)
                                showHud(if (delta < 0) R.drawable.ic_rewind else R.drawable.ic_fast_forward,
                                    if (delta < 0) "-10s" else "+10s", 0.5f); hideHudSoon()
                                lastTapT = 0
                            } else {
                                lastTapT = now; lastTapX = e.x
                                val r = Runnable {
                                    if (lastTapT == now) { setControls(!controlsVisible); if (controlsVisible) scheduleHide() }
                                }
                                singleTapRunnable = r; handler.postDelayed(r, 330)
                            }
                        }
                    }
                    mode = 0; true
                }
                MotionEvent.ACTION_CANCEL -> {
                    endHoldSpeed(); lastTapT = 0; mode = 0; hideHudSoon(); true
                }
                else -> true
            }
        }
    }

    private fun showHud(icon: Int, text: String, frac: Float) {
        hudIcon.setImageResource(icon); hudIcon.setColorFilter(Prefs.icon(this))
        hudText.text = text
        hudFill.layoutParams = LinearLayout.LayoutParams(
            (dp(104f) * frac.coerceIn(0f, 1f)).toInt().coerceAtLeast(dp(5f)), dp(5f))
        hudFill.requestLayout()
        if (hud.visibility != View.VISIBLE) {
            hud.visibility = View.VISIBLE; hud.alpha = 0f; hud.scaleX = 0.85f; hud.scaleY = 0.85f
            hud.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).start()
        }
        handler.removeCallbacks(hideHudRunnable)
    }
    private val hideHudRunnable = Runnable { hud.animate().alpha(0f).setDuration(200).withEndAction { hud.visibility = View.GONE }.start() }
    private fun hideHudSoon() { handler.removeCallbacks(hideHudRunnable); handler.postDelayed(hideHudRunnable, 650) }

    // ---------- controls ----------
    private fun setControls(show: Boolean) {
        if (isInPictureInPictureMode || enteringPip) { hideOverlaysForPip(); return }
        controlsVisible = show
        val bottom = bottomPanel; val blur = blurBackdrop
        val top = topPanel; val title = titlePanel; val topBlur = topBlurBackdrop
        if (show) {
            controls.visibility = View.VISIBLE
            controls.animate().cancel(); controls.alpha = 0f
            controls.animate().alpha(1f).setDuration(220).start()
            // bottom panel + its blur slide up with a spring overshoot
            listOf(bottom, blur).forEach { v ->
                v?.animate()?.cancel(); v?.translationY = dp(24f).toFloat()
                v?.animate()?.translationY(0f)?.setDuration(340)
                    ?.setInterpolator(android.view.animation.DecelerateInterpolator())?.start()
            }
            // top options + title slide down
            listOf(top, title, topBlur).forEach { v ->
                v?.animate()?.cancel(); v?.translationY = -dp(16f).toFloat()
                v?.animate()?.translationY(0f)?.setDuration(320)
                    ?.setInterpolator(android.view.animation.DecelerateInterpolator())?.start()
            }
            updateGlassBlur()
        } else {
            listOf(bottom, blur).forEach { v ->
                v?.animate()?.translationY(dp(36f).toFloat())?.setDuration(230)
                    ?.setInterpolator(android.view.animation.AccelerateInterpolator())?.start()
            }
            listOf(top, title, topBlur).forEach { v ->
                v?.animate()?.translationY(-dp(24f).toFloat())?.setDuration(230)
                    ?.setInterpolator(android.view.animation.AccelerateInterpolator())?.start()
            }
            controls.animate().alpha(0f).setDuration(240)
                .withEndAction { if (!controlsVisible) controls.visibility = View.GONE }.start()
        }
    }
    /** Landscape popup open: bottom controller disappears; close: springs back. */
    private fun hideBottomForPopup() {
        handler.removeCallbacks(hideRunnable)
        // Only the popup stays: bottom, top, title all morph away together
        listOf(bottomPanel, blurBackdrop).forEach { v ->
            v?.animate()?.cancel()
            v?.animate()?.alpha(0f)?.translationY(dp(26f).toFloat())?.setDuration(210)
                ?.setInterpolator(android.view.animation.AccelerateInterpolator())
                ?.withEndAction { v.visibility = View.GONE }?.start()
        }
        listOf(topPanel, topBlurBackdrop, titlePanel).forEach { v ->
            v?.animate()?.cancel()
            v?.animate()?.alpha(0f)?.translationY(-dp(20f).toFloat())?.setDuration(210)
                ?.setInterpolator(android.view.animation.AccelerateInterpolator())
                ?.withEndAction { v.visibility = View.GONE }?.start()
        }
    }
    private fun restoreBottomAfterPopup() {
        if (!controlsVisible) return
        listOf(bottomPanel, blurBackdrop).forEach { v ->
            if (v == null) return@forEach
            v.animate().cancel(); v.visibility = View.VISIBLE
            v.alpha = 0f; v.translationY = dp(26f).toFloat()
            v.animate().alpha(1f).translationY(0f).setDuration(360)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        listOf(topPanel, topBlurBackdrop, titlePanel).forEach { v ->
            if (v == null) return@forEach
            v.animate().cancel(); v.visibility = View.VISIBLE
            v.alpha = 0f; v.translationY = -dp(20f).toFloat()
            v.animate().alpha(1f).translationY(0f).setDuration(360)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        updateGlassBlur(); scheduleHide()
    }
    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        if (player?.isPlaying == true &&
            !(::popup.isInitialized && popup.isShowing))
            handler.postDelayed(hideRunnable, 4000)
    }
    /** True when the touch lands on a controller panel (empty panel area
     *  falls through to the gesture layer): hold-2x must not start there.
     *  Buttons/popups/timeline already consume their own touches. */
    private fun touchOnControls(x: Float, y: Float): Boolean {
        if (!controlsVisible || !::controls.isInitialized ||
            controls.visibility != View.VISIBLE) return false
        if (x < dp(80f) && y in dp(64f).toFloat()..dp(150f).toFloat()) return true // Lock
        val rl = IntArray(2); root.getLocationOnScreen(rl)
        for (panel in listOf(bottomPanel, topPanel, titlePanel)) {
            if (panel == null || panel.visibility != View.VISIBLE) continue
            val l = IntArray(2); panel.getLocationOnScreen(l)
            val left = l[0] - rl[0]; val top = l[1] - rl[1]
            if (x >= left && x <= left + panel.width &&
                y >= top && y <= top + panel.height) return true
        }
        return false
    }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (controlsVisible && !locked) scheduleHide()
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Full lock: Android screen pinning (lock task) + immersive bars,
     * so while locked there is NO notification panel, NO Back, NO Home
     * and NO Recents — only the Lock button to unlock. Android shows
     * its own "pin this app" confirmation the first time.
     */
    private fun applyFullLock(on: Boolean) {
        try {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            if (on) {
                if (am.lockTaskModeState == android.app.ActivityManager.LOCK_TASK_MODE_NONE)
                    startLockTask()
            } else if (am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE) {
                stopLockTask()
            }
        } catch (e: Exception) {}
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController
            if (on) {
                c?.hide(WindowInsets.Type.systemBars())
                c?.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else if (!fullscreen) c?.show(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on || fullscreen)
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
        }
    }

    private fun applyLockVisibility() {
        if (!::controls.isInitialized) return
        // hide everything except the one Lock button
        for (i in 0 until controls.childCount) {
            val c = controls.getChildAt(i)
            c.visibility = when {
                locked && c.tag != "lock" -> View.GONE
                c.tag == "resumePill" ->
                    if (resumePillUntil > System.currentTimeMillis()) View.VISIBLE else View.GONE
                else -> View.VISIBLE
            }
        }
        if (locked) zoomPill?.visibility = View.GONE else updateZoomPill()
    }
    private fun toggleLock() {
        locked = !locked
        if (locked) endHoldSpeed()
        applyFullLock(locked)
        toast(if (locked) "Locked — tap Lock to unlock" else "Unlocked")
        applyLockVisibility()
        if (!locked) scheduleHide()
    }

    private fun togglePlay() {
        val p = player ?: return
        endHoldSpeed(); focusPaused = false
        if (ended) {
            val at = errorResumeMs; errorResumeMs = 0
            loadIndex(currentIndex, at); scheduleHide(); return
        }
        if (p.isPlaying) {
            p.pause(); timeline.setPlaying(false, speed); saveProgress(force = true)
            handler.removeCallbacks(hideRunnable) // controls stay while paused
            if (::playBtnIcon.isInitialized) playBtnIcon.setImageResource(R.drawable.ic_play)
        } else {
            requestAudioFocus()
            p.play(); timeline.setPlaying(true, speed)
            if (::playBtnIcon.isInitialized) playBtnIcon.setImageResource(R.drawable.ic_pause)
            scheduleHide()
        }
    }
    private fun previous() {
        backgroundRequested = false // explicit new video: choice does not carry over
        val p = player ?: return
        if (p.time > 3000) seekTo(0)
        else if (uris.isNotEmpty())
            loadIndex(if (currentIndex > 0) currentIndex - 1 else uris.size - 1, 0) // wrap to last
        updatePlayIcon()
    }
    private fun next() {
        backgroundRequested = false
        if (uris.isNotEmpty())
            loadIndex(if (currentIndex + 1 < uris.size) currentIndex + 1 else 0, 0) // wrap to first
        updatePlayIcon()
    }
    private fun updatePlayIcon() {
        if (::playBtnIcon.isInitialized)
            playBtnIcon.setImageResource(if (player?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun cycleLoop() {
        repeatMode = (repeatMode + 1) % 3
        toast(when (repeatMode) { 1 -> "Loop: this video"; 2 -> "Loop: all"; else -> "Loop: off" })
    }

    private fun rotate() {
        manualOrientation = true // user choice wins over auto orientation
        val currentlyLandscape = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> true
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT -> false
            else -> resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        requestedOrientation = if (currentlyLandscape)
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
    }

    // Only four, simple (Arafat): Fit is the DEFAULT — nothing applied,
    // the phone just fits the whole video inside the screen. Click the
    // Fill button to cycle one by one; press-hold to pick from the list.
    private val fillModes = listOf("Fit", "Fill", "Stretch", "16:9")

    /** Per-video Fill memory, keyed by the video's exact Uri so one
     *  video's choice can never appear on another. No saved choice =
     *  Fit (0), the default that shows the whole video. Old builds saved
     *  up to index 6 (4:3/21:9/1:1, now removed) — those fall back to Fit. */
    private fun savedFillIndex(uri: Uri): Int {
        val saved = getSharedPreferences("evp", MODE_PRIVATE).getInt("fill_$uri", 0)
        return if (saved in fillModes.indices) saved else 0
    }

    private fun saveFillIndex(i: Int) {
        val uri = uris.getOrNull(currentIndex) ?: return
        val edit = getSharedPreferences("evp", MODE_PRIVATE).edit()
        // Fit is the default: store nothing for it, so no stale choice
        // can resurface on this or any other video.
        if (i == 0) edit.remove("fill_$uri") else edit.putInt("fill_$uri", i)
        edit.apply()
    }
    /**
     * Fill scaling done with the SurfaceView rect itself, not only libVLC
     * ScaleType (SURFACE_FIT_SCREEN left pillarbox side bars on wide
     * screens and only cropped top/bottom):
     *  - Fit (DEFAULT for every video): rect fitted to the video's own
     *    aspect inside the screen, so the WHOLE video is always visible,
     *    never cropped — done with the rect itself, not left to libVLC
     *    letterboxing inside a full-screen rect (which cropped some
     *    videos when the surface buffer aspect differed).
     *  - Fill: rect enlarged past the screen at the video's aspect ratio,
     *    centred, overflow cropped by the root -> truly fills, no bars.
     *  - Stretch / fixed ratios: rect of that aspect, libVLC fills it.
     */
    private fun applyFill() {
        val p = player
        if (!::playerView.isInitialized || !::root.isInitialized) return
        val mode = fillModes[fillIndex.coerceIn(0, fillModes.size - 1)]
        fillLabelView?.text = mode
        val rw = root.width; val rh = root.height
        if (rw <= 0 || rh <= 0) { root.post { applyFill() }; return }
        updateVideoSize()
        rectW = rw; rectH = rh; rectRootW = rw; rectRootH = rh
        appliedRatio = displayRatio
        // SurfaceView is ALWAYS the full root, centred, never resized
        // per video. The old custom Fit/Fill rect + setFixedSize(native)
        // left landscape video small in the middle, square/vertical
        // pushed to the left and cropped, some videos black/off-screen,
        // and green decoder glitches. libVLC itself centres the picture
        // inside the full surface for every aspect (its own player does
        // exactly this), so Fit shows the WHOLE video as large as the
        // screen allows, Fill crops to fill, Stretch/16:9 as labelled.
        val lp = playerView.layoutParams as? FrameLayout.LayoutParams
        if (lp == null || lp.width != -1 || lp.height != -1 || lp.gravity != Gravity.CENTER ||
            lp.leftMargin != 0 || lp.topMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0) {
            playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            playerView.requestLayout()
        }
        if (p != null) {
            p.aspectRatio = null
            p.videoScale = when (mode) {
                "Fill" -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                "Stretch" -> MediaPlayer.ScaleType.SURFACE_FILL
                "16:9" -> MediaPlayer.ScaleType.SURFACE_16_9
                else -> MediaPlayer.ScaleType.SURFACE_BEST_FIT // Fit
            }
            setVoutWindowSize(rw, rh)
        }
        playerView.pivotX = rw / 2f; playerView.pivotY = rh / 2f
        if (kotlin.math.abs(zoomScale - 1f) <= 0.01f) {
            zoomTx = 0f; zoomTy = 0f
            playerView.translationX = 0f; playerView.translationY = 0f
            playerView.scaleX = 1f; playerView.scaleY = 1f
        } else applyZoom() // keep pinch zoom clamped after rotate/resize
    }
    private fun setFill(i: Int) {
        fillIndex = i.coerceIn(0, fillModes.size - 1); saveFillIndex(fillIndex)
        resetZoom(animate = false); applyFill(); toast("Fill: ${fillModes[fillIndex]}")
    }
    /** Click: next option, one by one, wrapping back to Fit. */
    private fun cycleFill() = setFill((fillIndex + 1) % fillModes.size)

    private fun fillPopup(anchor: View) {
        // Press-hold: small list, drag to highlight, release to select
        // (plainButton's onDragRaw/onReleaseRaw drive popup.highlightAt/
        // selectAt). Tap a row also works. Four options only.
        val rows = fillModes.mapIndexed { i, mode ->
            popupRow(this, null, mode, i == fillIndex, compact = true) {
                setFill(i) // remembered for THIS video only
                popup.dismiss()
            }
        } + listOf(
            popupRow(this, null, "Zoom out 75%", zoomScale in 0.7f..0.8f, compact = true) {
                zoomScale = 0.75f; zoomTx = 0f; zoomTy = 0f; applyZoom(); popup.dismiss() },
            popupRow(this, null, "Zoom out 50%", zoomScale in 0.45f..0.55f, compact = true) {
                zoomScale = 0.5f; zoomTx = 0f; zoomTy = 0f; applyZoom(); popup.dismiss() },
            popupRow(this, null, "Zoom 100%", kotlin.math.abs(zoomScale - 1f) <= 0.01f, compact = true) {
                resetZoom(); popup.dismiss() })
        popup.show(anchor, popupList("Fill", rows, compact = true), 150f)
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController
            if (fullscreen) {
                c?.hide(WindowInsets.Type.systemBars())
                c?.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                setControls(false)
            } else c?.show(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (fullscreen)
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
            if (fullscreen) setControls(false)
        }
        toast(if (fullscreen) "Fullscreen — tap to show controls" else "Exit fullscreen")
    }

    private fun backgroundPlay() {
        if (!Prefs.background(this)) { toast("Background play is off in Settings"); return }
        endHoldSpeed()
        backgroundRequested = true
        startBackgroundService() // only now: service exists for Background Play
        player?.play()
        toast("Background play on")
        moveTaskToBack(true)
    }

    private fun toggleAudioOnly() {
        audioOnly = !audioOnly
        audioOnlyView.visibility = if (audioOnly) View.VISIBLE else View.GONE
        playerView.visibility = if (audioOnly) View.INVISIBLE else View.VISIBLE
        toast(if (audioOnly) "Audio Only on" else "Audio Only off")
    }

    private fun shareCurrent() {
        val uri = uris.getOrNull(currentIndex) ?: return
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"; putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivity(Intent.createChooser(i, "Share video")) } catch (e: Exception) { toast("No app to share with") }
    }

    private fun screenshot() {
        if (audioOnly) { toast("Screenshot not available in Audio Only"); return }
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            suppressPauseOnce = true
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 4)
            toast("Allow storage, then tap Screenshot again"); return
        }
        // SurfaceView has no .bitmap; PixelCopy grabs the real surface.
        val bmp = Bitmap.createBitmap(
            playerView.width.coerceAtLeast(1), playerView.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888)
        try {
            android.view.PixelCopy.request(playerView, bmp, { result ->
                if (result == android.view.PixelCopy.SUCCESS) saveScreenshot(bmp)
                else { toast("Screenshot not available for this video")
                    try { bmp.recycle() } catch (e: Exception) {} }
            }, handler)
        } catch (e: Exception) { toast("Screenshot not available for this video") }
    }

    private fun saveScreenshot(bmp: Bitmap) {
        pool.execute {
            try {
                val name = "EVP_${System.currentTimeMillis()}.jpg"
                val values = android.content.ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EVP Media")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                uri?.let { contentResolver.openOutputStream(it)?.use { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, os) } }
                runOnUiThread { toast("Screenshot saved to Pictures/EVP Media") }
            } catch (e: Exception) { runOnUiThread { toast("Screenshot failed") } }
            finally { try { bmp.recycle() } catch (e: Exception) {} }
        }
    }

    /**
     * ONE seek path for every gesture/button (double-tap ±10s, swipe seek,
     * Previous restart, A-B repeat): move the video AND the timeline/time
     * together, immediately. Double-tap used to set only player.time, so
     * the video jumped but the timeline kept gliding from the old place
     * (and the tick then fought it) — they looked unlinked.
     * pendingSeekMs also stops the 500ms tick feeding the stale pre-seek
     * position back into the timeline, and is the base for rapid repeated
     * double-taps (libVLC reports the new time late).
     */
    private fun seekTo(targetMs: Long) {
        val p = player ?: return
        val dur = p.length.coerceAtLeast(0)
        val target = if (dur > 0) targetMs.coerceIn(0, dur) else targetMs.coerceAtLeast(0)
        pendingSeekMs = target; pendingSeekAt = System.currentTimeMillis()
        if (::timeline.isInitialized) timeline.positionMs = target
        if (::timeView.isInitialized) timeView.text = fmtTime(target) + " / " + fmtTime(player?.length?.coerceAtLeast(0) ?: 0)
        try { p.time = target } catch (e: Exception) {}
    }

    private fun onScrub(pos: Long, finished: Boolean, frac: Float) {
        timeView.text = fmtTime(pos) + " / " + fmtTime(player?.length?.coerceAtLeast(0) ?: 0)
        if (finished) {
            val p = player
            val dur = p?.length?.coerceAtLeast(0) ?: 0
            val target = if (dur > 0) pos.coerceIn(0, dur) else pos
            pendingSeekMs = target; pendingSeekAt = System.currentTimeMillis()
            timeline.positionMs = target
            if (p != null) {
                p.time = target
                // Some libVLC builds ignore absolute time before seekable; fraction seek as backup
                handler.postDelayed({
                    if (pendingSeekMs == target && dur > 0 &&
                        kotlin.math.abs(p.time.coerceAtLeast(0) - target) > 1500) {
                        try { p.position = (target.toFloat() / dur).coerceIn(0f, 1f) } catch (e: Exception) {}
                    }
                }, 350)
            }
            thumbBox.visibility = View.GONE
            saveProgress(force = true)
        } else {
            thumbBox.visibility = View.VISIBLE
            thumbTime.text = fmtTime(pos)
            // thumbnail+time follow finger exactly above scrub point
            val loc = IntArray(2); timeline.getLocationOnScreen(loc)
            val rloc = IntArray(2); root.getLocationOnScreen(rloc)
            val fingerX = loc[0] - rloc[0] + dp(8f) + frac * (timeline.width - dp(16f))
            thumbBox.post {
                val half = thumbBox.width / 2f
                thumbBox.translationX = (fingerX - root.width / 2f)
                    .coerceIn(-(root.width/2f-half-dp(8f)), root.width/2f-half-dp(8f))
            }
            loadThumb(pos)
        }
    }

    private fun loadThumb(posMs: Long) {
        if (thumbBusy) return
        val uri = uris.getOrNull(currentIndex) ?: return
        thumbBusy = true
        pool.execute {
            try {
                if (retriever == null) retriever = MediaMetadataRetriever().apply { setDataSource(this@PlayerActivity, uri) }
                val bmp = retriever?.getFrameAtTime(posMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bmp != null) runOnUiThread { thumbPreview.setImageBitmap(bmp) }
            } catch (e: Exception) { retriever = null }
            thumbBusy = false
        }
    }

    // ---------- glass popups (spring/morph) ----------
    private fun popupList(title: String, rows: List<View>, compact: Boolean = false): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(popupTitle(this@PlayerActivity, title, compact))
            val scroll = ScrollView(this@PlayerActivity)
            val col = LinearLayout(this@PlayerActivity).apply { orientation = LinearLayout.VERTICAL }
            rows.forEach { col.addView(it) }
            scroll.addView(col)
            val landscape = resources.configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE
            // Tall enough that items are not cut mid-row; the rest
            // scrolls (finger drag auto-scrolls too).
            val cap = if (compact) (if (landscape) 216f else 340f)
                else if (landscape) 238f else 368f
            val rowH = if (compact) 36f else 46f
            addView(scroll, LinearLayout.LayoutParams(-1,
                dp(cap).coerceAtMost(dp(rowH) * rows.size + dp(12f))))
        }

    private fun speedLabel(s: Float) = when (s) {
        0.5f -> "0.5x"; 1f -> "1x Normal"; 1.5f -> "1.5x"; 2f -> "2x"; else -> "${s}x"
    }
    private fun applyBoost(percent: Int) {
        boostPercent = percent.coerceIn(100, 200)
        getSharedPreferences("evp", MODE_PRIVATE).edit()
            .putInt("audioBoost", boostPercent).apply()
        try { player?.volume = boostPercent } catch (e: Exception) {}
    }
    private fun boosterPopup(anchor: View) {
        // Small like Speed. 100% normal, booster up to 200%.
        val levels = listOf(100, 125, 150, 175, 200)
        popup.show(anchor, popupList("Audio Booster", levels.map { lvl ->
            popupRow(this, null,
                if (lvl == 100) "100% Normal" else "$lvl%",
                boostPercent == lvl, compact = true) {
                applyBoost(lvl); popup.dismiss()
                if (lvl > 100) {
                    val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
                }
                toast(if (lvl == 100) "Audio Booster off (100%)"
                      else "Audio Booster $lvl%")
            }
        }, compact = true), 150f)
    }

    private fun speedPopup(anchor: View) {
        // Only four speeds, simple: 0.5x, 1x Normal, 1.5x, 2x
        val speeds = listOf(0.5f, 1f, 1.5f, 2f)
        val cur = speed
        popup.show(anchor, popupList("Speed", speeds.map { s ->
            popupRow(this, null, speedLabel(s), kotlin.math.abs(cur - s) < 0.01f, compact = true) {
                speed = s
                if (holdSpeedActive) holdPrevSpeed = s // release restores the new choice
                else { smoothSetRate(s); timeline.setPlaying(player?.isPlaying == true, s) }
                speedValueView?.text = speedLabel(s).removeSuffix(" Normal")
                popup.dismiss(); toast("Speed ${speedLabel(s)}")
            }
        }, compact = true), 128f)
    }

    private fun audioTrackPopup(anchor: View) {
        val p = player ?: return
        val tracks = (p.audioTracks ?: emptyArray()).filter { it.id != -1 }
        if (tracks.isEmpty()) { toast("No audio tracks"); return }
        val rows = tracks.map { t ->
            val label = t.name?.takeIf { it.isNotBlank() } ?: "Audio ${t.id}"
            popupRow(this, null, label, p.audioTrack == t.id, compact = true) {
                p.audioTrack = t.id
                popup.dismiss(); toast("Audio Track: $label")
                handler.postDelayed({
                    if (p.audioTrack != t.id) toast("Could not switch audio track")
                }, 400)
            }
        }
        popup.show(anchor, popupList("Audio Track", rows, compact = true), 172f)
    }

    private fun subtitlePopup(anchor: View) {
        val p = player ?: return
        val tracks = (p.spuTracks ?: emptyArray()).filter { it.id != -1 }
        val rows = mutableListOf<View>()
        rows += popupRow(this, null, "Off", p.spuTrack == -1, compact = true) {
            p.spuTrack = -1; popup.dismiss()
        }
        tracks.forEach { t ->
            val label = t.name?.takeIf { it.isNotBlank() } ?: "Subtitle ${t.id}"
            rows += popupRow(this, null, label, p.spuTrack == t.id, compact = true) {
                p.spuTrack = t.id
                popup.dismiss(); toast("Subtitle: $label")
                handler.postDelayed({
                    if (p.spuTrack != t.id) toast("Could not switch subtitle")
                }, 400)
            }
        }
        if (tracks.isEmpty()) rows.add(1, infoRow("No subtitle tracks in this video"))
        // size / colour inside subtitle popup (libVLC freetype options; applied on next video)
        val prefs = getSharedPreferences("evp", MODE_PRIVATE)
        rows += popupRow(this, null, "Size: ${prefs.getString("subSize", "Medium")}", false, compact = true) {
            val sizes = listOf("Small", "Medium", "Large")
            val next = sizes[(sizes.indexOf(prefs.getString("subSize", "Medium")) + 1) % 3]
            prefs.edit().putString("subSize", next).apply()
            toast("Subtitle size: $next (next video)"); subtitlePopup(anchor)
        }
        rows += popupRow(this, null, "Colour: ${prefs.getString("subColor", "White")}", false, compact = true) {
            val cols = listOf("White", "Yellow", "Orange")
            val next = cols[(cols.indexOf(prefs.getString("subColor", "White")) + 1) % 3]
            prefs.edit().putString("subColor", next).apply()
            toast("Subtitle colour: $next (next video)"); subtitlePopup(anchor)
        }
        popup.show(anchor, popupList("Subtitle", rows, compact = true), 196f)
    }

    private fun showResumePill(startMs: Long) {
        resumePillMs = startMs
        resumePillUntil = System.currentTimeMillis() + 4500
        handler.removeCallbacks(hideResumePill)
        handler.postDelayed(hideResumePill, 4500)
        val pill = resumePill ?: return
        resumePillText?.text = "Resumed from ${fmtTime(startMs)}"
        pill.animate().cancel()
        pill.visibility = View.VISIBLE; pill.alpha = 0f; pill.translationY = dp(10f).toFloat()
        pill.animate().alpha(1f).translationY(0f).setDuration(240)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
    }
    private fun fadeResumePill() {
        resumePillUntil = 0
        val pill = resumePill ?: return
        pill.animate().alpha(0f).translationY(dp(8f).toFloat()).setDuration(220)
            .withEndAction { pill.visibility = View.GONE }.start()
    }
    private fun hideResumePillNow() {
        resumePillUntil = 0; resumePillMs = 0
        handler.removeCallbacks(hideResumePill)
        resumePill?.animate()?.cancel()
        resumePill?.visibility = View.GONE
    }

    private fun equalizerPopup(anchor: View) {
        val p = player ?: return
        // Build the EQ object so sliders/presets can be shown and edited,
        // but do NOT apply it on open -- sound changes only when On.
        val eq = ensureEqualizer() ?: run { toast("Equalizer not available"); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Title row + On/Off switch (remembered in prefs).
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(popupTitle(this, "Equalizer"),
            LinearLayout.LayoutParams(0, -2, 1f))
        val eqSwitch = Switch(this).apply {
            isChecked = eqEnabled()
            text = if (isChecked) "On" else "Off"
            setTextColor(Color.WHITE); textSize = 13f
            setOnCheckedChangeListener { _, on ->
                getSharedPreferences("evp", MODE_PRIVATE).edit()
                    .putBoolean("eqEnabled", on).apply()
                text = if (on) "On" else "Off"
                applyEqualizerState() // On: apply now. Off: normal sound.
                toast(if (on) "Equalizer On" else "Equalizer Off")
            }
        }
        titleRow.addView(eqSwitch)
        col.addView(titleRow)
        // Preset tap updates THIS popup in place (sliders + highlight).
        // It must never call equalizerPopup() again: reopening replayed the
        // whole waterdrop popup animation on every preset tap.
        val bandBars = mutableListOf<SeekBar>()
        val presetButtons = mutableListOf<Button>()
        fun stylePresets(selected: Int) {
            presetButtons.forEachIndexed { idx, btn ->
                if (idx == selected) {
                    btn.background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = cdp(8f).toFloat()
                        setColor(Color.WHITE)
                    }
                    btn.setTextColor(Color.rgb(31, 33, 38))
                } else {
                    btn.background = glassBg(this@PlayerActivity, 18f, 110)
                    btn.setTextColor(Color.WHITE)
                }
            }
        }
        // One animator glides every Hz band bar (and its amp, so the sound
        // moves with the bars) from wherever it is now to the preset value,
        // staggered band by band. The popup itself never re-animates.
        var eqAnimator: ValueAnimator? = null
        fun applyPreset(i: Int) {
            val preset = MediaPlayer.Equalizer.createFromPreset(i) ?: return
            equalizer = preset
            getSharedPreferences("evp", MODE_PRIVATE).edit().putInt("eqPreset", i).apply()
            stylePresets(i)
            // Start from the bars' current visual position (even mid-glide
            // from a previous preset tap) so rapid taps stay smooth.
            val startAmps = bandBars.map { it.progress / 10f - 20f }
            val targetAmps = bandBars.indices.map { preset.getAmp(it) }
            eqAnimator?.cancel()
            val bandMs = 380f; val staggerMs = 45f
            val totalMs = bandMs + staggerMs * (bandBars.size - 1).coerceAtLeast(0)
            eqAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = totalMs.toLong()
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { anim ->
                    val elapsed = anim.animatedFraction * totalMs
                    bandBars.forEachIndexed { b, bar ->
                        val local = ((elapsed - b * staggerMs) / bandMs).coerceIn(0f, 1f)
                        val eased = 1f - (1f - local) * (1f - local) * (1f - local)
                        val amp = startAmps[b] + (targetAmps[b] - startAmps[b]) * eased
                        bar.progress = Math.round((amp + 20f) * 10f).coerceIn(0, 400)
                        preset.setAmp(b, amp)
                    }
                    if (eqEnabled()) p.setEqualizer(preset)
                }
                start()
            }
        }
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0 until MediaPlayer.Equalizer.getPresetCount()) {
            val name = MediaPlayer.Equalizer.getPresetName(i) ?: "Preset ${i + 1}"
            val btn = Button(this).apply {
                text = name; textSize = 11f; setTextColor(Color.WHITE)
                background = glassBg(this@PlayerActivity, 18f, 110); setPadding(dp(14f),0,dp(14f),0)
                stateListAnimator = null
                tag = { applyPreset(i) }
                rubberDrag { applyPreset(i) }
                layoutParams = LinearLayout.LayoutParams(-2, dp(36f)).apply { rightMargin = dp(6f) }
            }
            presetButtons += btn
            presetRow.addView(btn)
        }
        stylePresets(getSharedPreferences("evp", MODE_PRIVATE).getInt("eqPreset", -1))
        col.addView(HorizontalScrollView(this).apply { addView(presetRow) })
        val bandRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        for (b in 0 until MediaPlayer.Equalizer.getBandCount()) {
            val freq = MediaPlayer.Equalizer.getBandFrequency(b)
            val bandCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(dp(36f), -2)
            }
            val box = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(dp(36f), dp(150f)) }
            val bar = SeekBar(this).apply {
                progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.argb(90,255,255,255))
                // 0..400 = -20..+20 dB in 0.1 steps, fine enough for the
                // preset glide to look smooth instead of jumping 1 dB at a time.
                max = 400; progress = Math.round((eq.getAmp(b) + 20f) * 10f).coerceIn(0, 400)
                rotation = -90f
                layoutParams = FrameLayout.LayoutParams(dp(140f), dp(36f), Gravity.CENTER)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, pr: Int, fromUser: Boolean) {
                        if (fromUser) {
                            // Always edit the CURRENT equalizer (a preset may
                            // have replaced it); manual change = custom, so
                            // no preset stays highlighted. No popup reopen.
                            val cur = equalizer ?: return
                            cur.setAmp(b, pr / 10f - 20f)
                            if (eqEnabled()) p.setEqualizer(cur)
                            getSharedPreferences("evp", MODE_PRIVATE).edit()
                                .putInt("eqPreset", -1).apply()
                            stylePresets(-1)
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {
                        // Grabbing a bar mid-glide: finish the glide instantly
                        // so the animator never fights the user's finger.
                        eqAnimator?.let { if (it.isRunning) it.end() }
                    }
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            bandBars += bar
            box.addView(bar)
            bandCol.addView(box)
            bandCol.addView(TextView(this).apply {
                text = if (freq >= 1000) "${(freq / 1000).toInt()}k" else "${freq.toInt()}"
                setTextColor(Color.WHITE); textSize = 10f; gravity = Gravity.CENTER
            })
            bandRow.addView(bandCol)
        }
        col.addView(HorizontalScrollView(this).apply { addView(bandRow) })
        popup.show(anchor, col, 330f)
    }

    /** Fade the warm blue-light overlay to the saved strength. */
    private fun applyBlueLight() {
        val ov = blueLightOverlay ?: return
        val target = Prefs.blueLightAlpha(this)
        ValueAnimator.ofInt(blueAlphaCurrent, target).apply {
            duration = 420
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                blueAlphaCurrent = it.animatedValue as Int
                ov.setBackgroundColor(Color.argb(blueAlphaCurrent, 255, 154, 60))
            }
            start()
        }
    }

    private fun blueLightPopup(anchor: View) {
        val cur = Prefs.blueLight(this)
        popup.show(anchor, popupList("Blue Light Filter",
            listOf("Off", "Low", "Medium", "High").map { level ->
                popupRow(this, R.drawable.ic_eye, level, level == cur, compact = true) {
                    Prefs.p(this).edit().putString("blueLight", level).apply()
                    applyBlueLight(); popup.dismiss()
                    toast(if (level == "Off") "Blue light filter off"
                          else "Blue light filter: $level")
                }
            }, compact = true), 210f)
    }

    private fun sleepPopup(anchor: View) {
        val opts = listOf(0 to "Off", 5 to "5 minutes", 10 to "10 minutes",
            15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes",
            60 to "1 hour", 90 to "1.5 hours", -1 to "End of video")
        val title = when {
            sleepAtEnd -> "Sleep Timer · end of video"
            sleepAt > System.currentTimeMillis() ->
                "Sleep Timer · ${((sleepAt - System.currentTimeMillis()) / 60_000L) + 1} min left"
            else -> "Sleep Timer"
        }
        popup.show(anchor, popupList(title, opts.map { (m, label) ->
            popupRow(this, R.drawable.ic_moon, label, m == sleepChoice, compact = true) {
                sleepChoice = m; sleepAtEnd = m == -1
                sleepAt = if (m > 0) System.currentTimeMillis() + m * 60_000L else 0
                popup.dismiss()
                toast(when (m) { 0 -> "Sleep timer off"
                    -1 -> "Sleep at end of video"; else -> "Sleep in $label" })
            }
        }, compact = true), 238f)
    }

    /** Cast to TV via Android's system cast / screen mirroring screen. */
    private fun castToTv() {
        suppressPauseOnce = true // leaving to Cast settings must not pause the video
        toast("Choose your TV, then play — your screen will show on the TV")
        try { startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS)) }
        catch (e: Exception) {
            try { startActivity(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)) }
            catch (e2: Exception) { toast("Cast settings not found on this phone") }
        }
    }

    private fun playlistPopup(anchor: View) {
        popup.show(anchor, popupList("Playlist", titles.mapIndexed { i, t ->
            popupRow(this, R.drawable.ic_playlist, t, i == currentIndex, compact = true) {
                backgroundRequested = false; loadIndex(i, 0); popup.dismiss()
            }
        }, compact = true), 272f)
    }

    private fun threeDotPopup(anchor: View) {
        handler.removeCallbacks(hideRunnable)
        if (anchor.width == 0 || root.width == 0) { anchor.post { threeDotPopup(anchor) }; return }
        fun row(icon: Int, label: String, action: () -> Unit) =
            popupRow(this, icon, label, false, compact = true) { popup.dismiss(); action() }
        val rows = mutableListOf(
            row(R.drawable.ic_sliders_horizontal, "Equalizer") { equalizerPopup(anchor) },
            row(R.drawable.ic_speaker_high,
                "Audio Booster: $boostPercent%") { boosterPopup(anchor) },
            row(R.drawable.ic_moon, "Sleep Timer") { sleepPopup(anchor) },
            row(R.drawable.ic_screencast, "Cast to TV") { castToTv() },
            row(R.drawable.ic_shrink,
                if (zoomScale > 1.01f) "Zoom out (${(zoomScale * 100).toInt()}% → 100%)"
                else "Zoom out (100%)") {
                resetZoom(); toast("Zoom 100%") },
            row(R.drawable.ic_camera, "Save Screenshot") { screenshot() },
            row(R.drawable.ic_share, "Share") { shareCurrent() },
            row(R.drawable.ic_info, "Video Info") { videoInfo(anchor) },
            row(R.drawable.ic_repeat, "Loop") { cycleLoop() },
            row(R.drawable.ic_picture_in_picture, "Background Play") { backgroundPlay() },
            row(R.drawable.ic_music_note, "Audio Only") { toggleAudioOnly() },
            row(R.drawable.ic_playlist, "Add to Playlist") {
                val i = currentIndex
                uris.getOrNull(i)?.let { u ->
                    titles = titles + (titles.getOrNull(i) ?: "Video"); uris = uris + u
                    val prefs = getSharedPreferences("evp", MODE_PRIVATE)
                    val line = "$u\t${titles.getOrNull(i) ?: "Video"}"
                    val existing = prefs.getString("playlist", "") ?: ""
                    if (!existing.lines().contains(line))
                        prefs.edit().putString("playlist",
                            if (existing.isEmpty()) line else "$existing\n$line").apply()
                    toast("Added to playlist")
                }
            },
            row(R.drawable.ic_clock_counter_clockwise, "A-B Repeat") {
                val pos = player?.time?.coerceAtLeast(0) ?: 0
                when {
                    abA < 0 -> { abA = pos; toast("A set at ${fmtTime(pos)} — tap again for B") }
                    abB < 0 && pos > abA -> { abB = pos; toast("A-B repeat ${fmtTime(abA)} → ${fmtTime(abB)}") }
                    abB < 0 -> { abA = pos; toast("A set at ${fmtTime(pos)} — tap again for B") }
                    else -> { abA = -1; abB = -1; toast("A-B repeat off") }
                }
            },
            row(R.drawable.ic_heart, "Donate") {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.patreon.com/c/MohammadArafat"))) } catch (e: Exception) {}
            }
        )
        if (portrait) {
            // everything hidden in portrait lives here
            rows.add(0, row(R.drawable.ic_subtitles, "Subtitle") { subtitlePopup(anchor) })
            rows.add(1, row(R.drawable.ic_arrows_clockwise, "Rotate") { rotate() })
            rows.add(2, row(R.drawable.ic_playlist, "Playlist") { playlistPopup(anchor) })
            rows.add(3, row(R.drawable.ic_share, "Share") { shareCurrent() })
            // Portrait: blue light filter lives in the three-dot menu
            // (landscape has it as a top-bar button instead).
            rows.add(4, row(R.drawable.ic_eye,
                "Blue Light Filter: ${Prefs.blueLight(this)}") { blueLightPopup(anchor) })
        }
        popup.show(anchor, popupList("More", rows, compact = true), 232f)
    }

    private fun videoInfo(anchor: View) {
        val p = player ?: return
        updateVideoSize()
        val lines = mutableListOf(
            "Title: ${titles.getOrNull(currentIndex) ?: ""}",
            "Duration: ${fmtTime(p.length.coerceAtLeast(0))}",
            "Resolution: ${videoW}×${videoH}",
            "Position: ${fmtTime(p.time.coerceAtLeast(0))}",
            "Engine: VLC (libVLC)"
        )
        val media = try { p.media } catch (e: Exception) { null }
        if (media != null) {
            for (i in 0 until media.trackCount) {
                val t = media.getTrack(i) ?: continue
                val kind = when (t.type) { 1 -> "Video"; 0 -> "Audio"; 2 -> "Subtitle"; else -> "Track" }
                lines += "$kind: " + listOfNotNull(
                    t.description?.takeIf { it.isNotBlank() },
                    t.language?.takeIf { it.isNotBlank() },
                    t.codec?.takeIf { it.isNotBlank() }).joinToString(" · ")
            }
        }
        popup.show(anchor, popupList("Video Info", lines.map { infoRow(it) }, compact = true), 282f)
    }

    private fun infoRow(text: String) = TextView(this).apply {
        this.text = text; setTextColor(Prefs.fg(this@PlayerActivity)); textSize = 13.5f
        background = glassBg(this@PlayerActivity, 16f, 80)
        setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6f) }
    }

    // ---------- auto PiP ----------
    private fun pipParams(): android.app.PictureInPictureParams {
        val w = if (videoW > 0) videoW else 16
        val h = if (videoH > 0) videoH else 9
        // Android PiP aspect must stay within ~0.42..2.39
        val ratio = (w.toFloat() / h).coerceIn(0.42f, 2.39f)
        val builder = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(false) // manual only: auto+manual duplicated PiP
        return builder.build()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Leaving the app while a video plays -> floating PiP window (both orientations)
        if (!locked && Build.VERSION.SDK_INT >= 26 && player?.isPlaying == true && !audioOnly &&
            !backgroundRequested && !isInPictureInPictureMode && !enteringPip) {
            enteringPip = true // onPause must not pause/freeze PiP before mode flag flips
            hideOverlaysForPip() // no popup/HUD/controls baked into the PiP window
            try {
                if (enterPictureInPictureMode(pipParams())) PlayerHolder.pipActive = true
                else { enteringPip = false; PlayerHolder.pipActive = false; setControls(true) }
            } catch (e: Exception) { enteringPip = false; PlayerHolder.pipActive = false }
        }
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        if (isInPip) {
            enteringPip = true; PlayerHolder.pipActive = true; restoringPip = false
            hideOverlaysForPip()
            root.post { applyFill() } // video fills the small PiP rect
        } else {
            enteringPip = false; PlayerHolder.pipActive = false; restoringPip = false
            attachVideo(); applyFill(); updatePlayIcon()
            // A different video tapped while PiP was floating loads now,
            // after PiP exited, instead of underneath the stale window.
            pendingPipLoad?.let { (idx, pos) ->
                pendingPipLoad = null
                if (player != null) loadIndex(idx, pos) else waitForPlayer(idx)
            }
            player?.let { p ->
                timeline.durationMs = p.length.coerceAtLeast(0)
                timeline.positionMs = p.time.coerceAtLeast(0)
                timeView.text = fmtTime(p.time.coerceAtLeast(0)) + " / " + fmtTime(p.length.coerceAtLeast(0))
            }
            setControls(true); scheduleHide(); updateZoomPill()
        }
    }

    // ---------- resume / lifecycle ----------
    private fun resumePosition(uri: Uri?, index: Int = currentIndex): Long {
        if (uri == null || !Prefs.resume(this)) return 0
        val prefs = getSharedPreferences("evp", MODE_PRIVATE)
        var pos = prefs.getLong("pos_${uri.hashCode()}", 0)
        var dur = prefs.getLong("dur_${uri.hashCode()}", 0)
        if (pos < 2000) { // same file via SAF/MediaStore has a different Uri: title fallback
            val title = titles.getOrNull(index) ?: ""
            if (title.isNotBlank()) {
                val tPos = prefs.getLong("pos_title_${title.hashCode()}", 0)
                if (tPos > pos) { pos = tPos; dur = prefs.getLong("dur_title_${title.hashCode()}", 0) }
            }
        }
        if (dur <= 0 && prefs.getString("last_uri", null) == uri.toString())
            dur = prefs.getLong("last_dur", 0)
        if (pos < 2000) return 0
        if (dur > 0 && dur - pos < 2000) return 0
        return pos
    }

    private var lastSave = 0L
    private fun saveProgress(force: Boolean = false) {
        val p = player ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 500) return
        val uri = uris.getOrNull(currentIndex) ?: return
        val pos = if (pendingSeekMs >= 0 && now - pendingSeekAt < 2500) pendingSeekMs
            else p.time.coerceAtLeast(0)
        val dur = p.length.coerceAtLeast(0)
        if (pos <= 0) return // never erase a saved resume point with startup 0
        if (pendingResumeMs > 0 && pos < pendingResumeMs - 1500) return
        lastSave = now
        val title = titles.getOrNull(currentIndex) ?: ""
        val edit = getSharedPreferences("evp", MODE_PRIVATE).edit()
        if (dur > 0 && dur - pos < 2000) {
            // Finished: clear resume so Continue Watching drops the card.
            edit.remove("pos_${uri.hashCode()}").remove("dur_${uri.hashCode()}")
                .remove("ts_${uri.hashCode()}")
            if (title.isNotBlank()) edit.remove("pos_title_${title.hashCode()}")
                .remove("dur_title_${title.hashCode()}").remove("ts_title_${title.hashCode()}")
            if (getSharedPreferences("evp", MODE_PRIVATE).getString("last_uri", null) == uri.toString())
                edit.remove("last_uri").remove("last_title").remove("last_pos")
                    .remove("last_dur").remove("last_ts")
        } else {
            edit.putLong("pos_${uri.hashCode()}", pos)
                .putLong("ts_${uri.hashCode()}", now)
            if (dur > 0) edit.putLong("dur_${uri.hashCode()}", dur) // never erase duration with 0
            if (title.isNotBlank()) {
                edit.putLong("pos_title_${title.hashCode()}", pos)
                    .putLong("ts_title_${title.hashCode()}", now)
                if (dur > 0) edit.putLong("dur_title_${title.hashCode()}", dur)
            }
            // Last played (also for SAF/external files not in the library,
            // so their Continue Watching card can still appear).
            edit.putString("last_uri", uri.toString()).putString("last_title", title)
                .putLong("last_pos", pos).putLong("last_ts", now)
            if (dur > 0) edit.putLong("last_dur", dur)
        }
        if (force) edit.commit() else edit.apply() // no disk sync on UI thread every tick
    }

    override fun onResume() {
        super.onResume()
        suppressPauseOnce = false
        if (locked) applyFullLock(true) // bars stay hidden while locked
        if (!isInPictureInPictureMode) {
            enteringPip = false; PlayerHolder.pipActive = false
            // Back in the foreground: an earlier Background Play choice is
            // spent. Back/Home must stop/PiP unless chosen again this time.
            backgroundRequested = false
            root.post { applyFill() }; updateZoomPill()
        }
    }
    override fun onStop() {
        // PiP window closed by the user (expand goes through onResume):
        // clear PiP state and pause, so no stale floating/black window or
        // ghost playback is left over Home, and progress is saved for
        // the Continue Watching card.
        if (PlayerHolder.pipActive && !backgroundRequested && !audioOnly) {
            saveProgress(force = true)
            try { player?.pause() } catch (e: Exception) {}
        }
        if (!isInPictureInPictureMode) { PlayerHolder.pipActive = false; enteringPip = false }
        super.onStop()
    }
    override fun onPause() {
        super.onPause(); saveProgress(force = true)
        // Leaving the screen with Audio Only / Background Play chosen:
        // only then does the foreground service exist.
        if ((backgroundRequested || audioOnly) && player?.isPlaying == true &&
            !isInPictureInPictureMode) startBackgroundService()
        endHoldSpeed()
        if (!suppressPauseOnce && !backgroundRequested && !audioOnly &&
            !isInPictureInPictureMode && !enteringPip)
            player?.pause() // swipe-home PiP keeps playing; else pause
        if (isFinishing && !backgroundRequested && !audioOnly)
            try { player?.pause() } catch (e: Exception) {}
    }
    override fun onDestroy() {
        endHoldSpeed()
        PlayerHolder.pipActive = false; enteringPip = false
        saveProgress(force = true)
        handler.removeCallbacksAndMessages(null); rateRamp = null
        // Never leave background play stuck at a mid-ramp rate.
        try { player?.setRate(speed) } catch (e: Exception) {}; currentRate = speed
        cancelWatchdog()
        try { unregisterReceiver(noisyReceiver) } catch (e: Exception) {}
        try { retriever?.release() } catch (e: Exception) {}; retriever = null
        pool.shutdownNow()
        // Player stays in PlaybackService for background play; detach video only.
        // The file descriptor must stay open while background/audio playback
        // continues, so only close it on a real stop.
        if (!backgroundRequested && !audioOnly) {
            try { currentPfd?.close() } catch (e: Exception) {}
            currentPfd = null
            try {
                if (Build.VERSION.SDK_INT >= 26) audioFocusRequest?.let {
                    audioManager.abandonAudioFocusRequest(it) }
                else {
                    @Suppress("DEPRECATION")
                    audioManager.abandonAudioFocus(audioFocusListener)
                }
            } catch (e: Exception) {}
        }
        detachVideo()
        if (!backgroundRequested && !audioOnly) {
            // Playback closed for real: stop the service and STOP the
            // decoder (buffers/RAM freed, nothing processes in the
            // background). The engine itself stays preloaded so the
            // next video starts instantly instead of ~2s loading.
            stopBackgroundService()
            try { player?.stop() } catch (e: Exception) {}
            try { player?.media = null } catch (e: Exception) {}
            PlayerHolder.currentUri = null
            if (PlayerHolder.player === player) player?.setEventListener(null)
            player = null
        } else if (PlayerHolder.player === player) player?.setEventListener(null)
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
