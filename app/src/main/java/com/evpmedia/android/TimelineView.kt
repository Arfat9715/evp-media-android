package com.evpmedia.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Accent/white timeline. Thin normally; thickens while scrubbing.
 * Chapter positions drawn as subtle marks only (no rainbow colours).
 *
 * Smooth movement: the player only reports its position a few times a
 * second, so on a short video the knob used to jump frame-by-frame
 * (500 ms steps are a big slice of a 5-second clip). Here the reported
 * position is an anchor and the knob is interpolated between anchors
 * on every display frame (Choreographer), advancing at playback speed,
 * so it glides continuously at any video length.
 */
class TimelineView(ctx: Context) : View(ctx) {
    var durationMs: Long = 0
        set(v) { if (field != v) { field = v; invalidate() } else field = v }

    /** Snapping set (seek target, restore, start-over): jump straight there. */
    var positionMs: Long = 0
        set(v) {
            field = v
            anchorPosMs = v.toFloat()
            anchorAtMs = SystemClock.uptimeMillis()
            displayPosMs = v.toFloat()
            if (!scrubbing) invalidate()
            scheduleFrames()
        }
    var bufferedMs: Long = 0
    var chapters: List<Long> = emptyList()
    var compact = false
    var scrubbing = false; private set
    var onScrub: ((Long, Boolean, Float) -> Unit)? = null // position, finished, finger fraction 0..1
    var onScrubCancel: (() -> Unit)? = null // finger cancelled: hide preview, no seek
    private var scrubPos = 0L
    private var thick = 0f // 0 thin .. 1 thick, animated

    // ---- smooth interpolation state ----
    private var displayPosMs = 0f          // what is actually drawn
    private var anchorPosMs = 0f           // last position the player reported
    private var anchorAtMs = 0L            // uptimeMillis when it was reported
    private var playing = false
    private var playbackSpeed = 1f
    private var framePosted = false
    private val frameCallback = Choreographer.FrameCallback {
        framePosted = false
        if (!playing || scrubbing || !isShown) return@FrameCallback
        val now = SystemClock.uptimeMillis()
        val target = anchorPosMs + (now - anchorAtMs) * playbackSpeed
        // Glide toward the interpolated target; never run backwards and
        // never past the end of the video.
        val next = max(displayPosMs, target)
        displayPosMs = if (durationMs > 0) next.coerceAtMost(durationMs.toFloat()) else next
        invalidate()
        scheduleFrames()
    }

    private fun scheduleFrames() {
        if (playing && !scrubbing && isShown && !framePosted) {
            framePosted = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    /**
     * Called by the player a few times a second with the real position.
     * Re-anchors the interpolation without a visible jump: small drift
     * is absorbed, a stalled/buffering player freezes the knob instead
     * of snapping it backwards, and a real seek (big jump) snaps.
     */
    fun updatePlayback(posMs: Long, isPlaying: Boolean, speed: Float) {
        val now = SystemClock.uptimeMillis()
        val drift = posMs - displayPosMs
        when {
            scrubbing -> { /* finger owns the knob */ }
            abs(drift) > 1500f -> {
                // Seek / new video: snap AND re-anchor. Without re-anchoring
                // the frame glide kept interpolating from the OLD position:
                // after -10s the knob jumped straight back forward, and
                // after +10s it froze until the old anchor caught up, so
                // the timeline was not linked to the video at all.
                displayPosMs = posMs.toFloat()
                anchorPosMs = posMs.toFloat(); anchorAtMs = now
            }
            drift < -60f -> {
                // Player is behind where the knob already glided to
                // (buffering stall): hold still until it catches up.
                // Anchor on the real position with a future start time, so
                // the glide target stays at the knob until the player
                // reaches it (anchoring on the knob itself kept advancing).
                anchorPosMs = posMs.toFloat()
                anchorAtMs = now + ((displayPosMs - posMs) / playbackSpeed.coerceAtLeast(0.1f)).toLong()
                playing = isPlaying; playbackSpeed = speed
                scheduleFrames(); invalidate(); return
            }
            else -> {
                // Normal case: anchor on the real position. The knob is
                // already within a frame or two of it, so no jump shows.
                anchorPosMs = posMs.toFloat(); anchorAtMs = now
                if (!isPlaying) displayPosMs = posMs.toFloat()
            }
        }
        playing = isPlaying; playbackSpeed = speed
        invalidate(); scheduleFrames()
    }

    /** Play/pause pressed: freeze or resume the glide immediately. */
    fun setPlaying(isPlaying: Boolean, speed: Float = playbackSpeed) {
        if (isPlaying == playing && speed == playbackSpeed) { scheduleFrames(); return }
        val now = SystemClock.uptimeMillis()
        if (playing) {
            // Freeze exactly where the knob is now.
            displayPosMs = max(displayPosMs,
                anchorPosMs + (now - anchorAtMs) * playbackSpeed)
            if (durationMs > 0) displayPosMs = displayPosMs.coerceAtMost(durationMs.toFloat())
        }
        anchorPosMs = displayPosMs; anchorAtMs = now
        playing = isPlaying; playbackSpeed = speed
        invalidate(); scheduleFrames()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); scheduleFrames() }
    override fun onDetachedFromWindow() {
        thickRunnable?.let { removeCallbacks(it) }; thickRunnable = null
        if (framePosted) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            framePosted = false
        }
        super.onDetachedFromWindow()
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) scheduleFrames()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(if (compact) 26f else 38f))
    }

    private fun xFor(ms: Float): Float =
        if (durationMs <= 0) context.dp(8f).toFloat()
        else (ms / durationMs) * (width - context.dp(16f)) + context.dp(8f)

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        // Clearly visible in portrait + landscape, even on bright video:
        // thick track, dark contrast outline/shadow, bright white remaining,
        // accent played part and a big clear knob.
        val h = context.dp(if (compact) 4f else 6f) + thick * context.dp(5f)
        val pos = if (scrubbing) scrubPos.toFloat() else displayPosMs
        val x = xFor(pos)
        val left = context.dp(8f).toFloat()
        val right = width - context.dp(8f).toFloat()
        // NO black pill/bar behind timeline (user rejected it): glass shows through.
        paint.style = Paint.Style.STROKE; paint.shader = null
        // hairline soft shadow only, for visibility on bright frames
        paint.strokeWidth = h + context.dp(2f)
        paint.color = Color.argb(80, 0, 0, 0)
        c.drawLine(left, cy, right, cy, paint)
        // remaining: bright white, almost opaque
        paint.strokeWidth = h
        paint.color = Color.argb(242, 255, 255, 255)
        c.drawLine(left, cy, right, cy, paint)
        if (bufferedMs > pos) {
            paint.color = Color.argb(255, 220, 220, 220)
            c.drawLine(left, cy, xFor(bufferedMs.toFloat()), cy, paint)
        }
        // played: chosen accent
        paint.color = Prefs.accent(context)
        c.drawLine(left, cy, max(x, left), cy, paint)
        // chapter marks: dark-edged white ticks
        for (ch in chapters) {
            val cx = xFor(ch.toFloat())
            paint.color = Color.argb(190, 0, 0, 0); paint.strokeWidth = context.dp(4f).toFloat()
            c.drawLine(cx, cy - h / 2 - context.dp(2f), cx, cy + h / 2 + context.dp(2f), paint)
            paint.color = Color.WHITE; paint.strokeWidth = context.dp(2f).toFloat()
            c.drawLine(cx, cy - h / 2 - context.dp(2f), cx, cy + h / 2 + context.dp(2f), paint)
        }
        // knob: shadow, white ring, accent centre — impossible to miss
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(90, 0, 0, 0)
        c.drawCircle(x, cy + context.dp(2f), context.dp(10f) + thick * context.dp(3f), paint)
        paint.color = Color.WHITE
        c.drawCircle(x, cy, context.dp(10f) + thick * context.dp(3f), paint)
        paint.color = Prefs.accent(context)
        c.drawCircle(x, cy, context.dp(5.5f) + thick * context.dp(2f), paint)
    }

    private fun fracForX(x: Float): Float {
        val usable = width - context.dp(16f)
        if (usable <= 0) return 0f
        return ((x - context.dp(8f)) / usable).coerceIn(0f, 1f)
    }
    private fun posForX(x: Float): Long =
        if (durationMs <= 0) 0 else (fracForX(x) * durationMs).toLong()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Live/unknown duration: scrubbing would seek to 0. Consume, do nothing.
        if (durationMs <= 0) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (!scrubbing) { scrubbing = true; animateThick(1f) }
                scrubPos = posForX(e.x); invalidate()
                onScrub?.invoke(scrubPos, false, fracForX(e.x))
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                // Tap seek: position comes from the UP x itself, not a stale DOWN/MOVE value
                scrubPos = posForX(e.x)
                scrubbing = false; animateThick(0f)
                // Glide continues from the seek target, no snap-back.
                displayPosMs = scrubPos.toFloat()
                anchorPosMs = scrubPos.toFloat(); anchorAtMs = SystemClock.uptimeMillis()
                onScrub?.invoke(scrubPos, true, fracForX(e.x)); invalidate()
                scheduleFrames()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                scrubbing = false; animateThick(0f); invalidate(); scheduleFrames()
                onScrubCancel?.invoke() // preview must not stay stuck on screen
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private var thickRunnable: Runnable? = null
    private fun animateThick(target: Float) {
        thickRunnable?.let { removeCallbacks(it) }
        val start = thick; val t0 = System.currentTimeMillis()
        val r = object : Runnable {
            override fun run() {
                val f = ((System.currentTimeMillis() - t0) / 180f).coerceIn(0f, 1f)
                thick = start + (target - start) * f; invalidate()
                if (f < 1f) post(this) else thickRunnable = null
            }
        }
        thickRunnable = r; post(r)
    }
}
