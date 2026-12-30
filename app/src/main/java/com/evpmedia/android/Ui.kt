package com.evpmedia.android

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs


/** Use the phone's full refresh rate (90/120Hz where available) for smooth UI. */
fun android.app.Activity.useMaxRefreshRate() {
    try {
        val display = if (Build.VERSION.SDK_INT >= 30) display
            else @Suppress("DEPRECATION") windowManager.defaultDisplay
        // Highest rate at the CURRENT resolution only: the fastest mode on
        // some phones is a lower-resolution one, and asking for it would
        // quietly drop the picture quality.
        val current = display?.mode
        val maxRate = display?.supportedModes
            ?.filter { current == null ||
                (it.physicalWidth == current.physicalWidth &&
                 it.physicalHeight == current.physicalHeight) }
            ?.maxOfOrNull { it.refreshRate } ?: 0f
        if (maxRate > 60f) {
            val attrs = window.attributes
            attrs.preferredRefreshRate = maxRate
            window.attributes = attrs
        }
    } catch (e: Exception) {}
}

fun Context.dp(v: Float) = (v * resources.displayMetrics.density).toInt()

/** Corner radius in px honouring Appearance > Sharp / Corner / Rounded.
 *  Every hardcoded corner in the app goes through this, so the setting
 *  visibly changes cards, rows, buttons and thumbnails everywhere. */
fun Context.cdp(v: Float) = dp((v * Prefs.cornerScale(this)).coerceIn(1f, 30f))

/** Solid opaque panel (no Liquid Glass, no blur, no transparency):
 *  premium dark/light gradient with a light edge, with a small corner
 *  (squircle-like, less round) instead of pill/circle shapes. Works the
 *  same on every Android version, including Android 11. */
fun glassBg(ctx: Context, radiusDp: Float = 22f, alpha: Int = 72): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp((radiusDp * 0.45f * Prefs.cornerScale(ctx)).coerceIn(1f, 26f)).toFloat()
        // No gradient, no border, no accent tint: one neutral solid colour,
        // low opacity. Accent colour is reserved for small highlights only.
        val a = (alpha * Prefs.glassScale(ctx)).toInt().coerceIn(14, 245)
        // Panel base clearly different from the page colour, and no light-mode
        // alpha floor: Low really is see-through, High really is solid.
        setColor(if (Prefs.isDark(ctx)) Color.argb(a, 46, 46, 46)
                 else Color.argb(a, 255, 255, 255))
    }

/** Fully solid (alpha 255) panel for first-open permission popup: no gradient/border. */
fun solidBg(ctx: Context, radiusDp: Float = 14f, light: Boolean = false): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.cdp(radiusDp).toFloat()
        setColor(when {
            light && Prefs.isDark(ctx) -> Color.rgb(48, 48, 48)
            light -> Color.rgb(238, 238, 238)
            Prefs.isDark(ctx) -> Color.rgb(28, 28, 28)
            else -> Color.rgb(255, 255, 255)
        })
    }

/** Solid popup (donation + sort): fully solid (alpha 255) premium charcoal/white, no gradient,
 *  no border. Same corner shape as glassBg so the card/rows keep their shape.
 *  [row] is the slightly lighter solid tone for the popup's own buttons. */
fun solidPopupBg(ctx: Context, radiusDp: Float = 26f, row: Boolean = false): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp((radiusDp * 0.45f * Prefs.cornerScale(ctx)).coerceIn(1f, 26f)).toFloat()
        setColor(when {
            row && Prefs.isDark(ctx) -> Color.rgb(52, 52, 52)
            row -> Color.rgb(232, 232, 232)
            Prefs.isDark(ctx) -> Color.rgb(32, 32, 32)
            else -> Color.rgb(248, 248, 248)
        })
    }

fun pageBg(ctx: Context): GradientDrawable = GradientDrawable().apply {
    setColor(if (Prefs.isDark(ctx)) Color.rgb(16, 16, 16) else Color.rgb(241, 241, 241))
}

/** Soft premium shadow for home/library cards and folders. */
fun View.cardShadow(dpElevation: Float = 12f) {
    elevation = context.dp(dpElevation).toFloat()
    if (Build.VERSION.SDK_INT >= 28) {
        outlineAmbientShadowColor = Color.argb(170, 0, 0, 0)
        outlineSpotShadowColor = Color.argb(190, 0, 0, 0)
    }
}

/** Plain icon+label button with NO box (design-picture top/bottom options), white text shadow. */
fun plainButton(ctx: Context, iconRes: Int, label: String?, widthDp: Float = 62f,
                sub: String? = null, heightDp: Float? = null,
                onHold: (() -> Unit)? = null,
                onDragRaw: ((Float, Float) -> Unit)? = null,
                onReleaseRaw: ((Float, Float) -> Boolean)? = null,
                onClick: () -> Unit): LinearLayout {
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(ctx.dp(widthDp),
            ctx.dp(heightDp ?: if (label == null) 34f else 44f))
        setPadding(ctx.dp(2f), ctx.dp(3f), ctx.dp(2f), ctx.dp(2f))
    }
    box.addView(ImageView(ctx).apply {
        tag = "icon"; setImageResource(iconRes); setColorFilter(Prefs.icon(ctx))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(17f), ctx.dp(17f))
    })
    if (label != null) box.addView(TextView(ctx).apply {
        text = label; setTextColor(Color.WHITE); textSize = 8f; gravity = Gravity.CENTER
        maxLines = 2; includeFontPadding = false; ellipsize = null; setShadowLayer(6f, 0f, 2f, Color.argb(200, 0, 0, 0))
        setLineSpacing(0f, 0.95f)
    })
    if (sub != null) box.addView(TextView(ctx).apply {
        tag = "sub"; text = sub; setTextColor(Color.WHITE); textSize = 8.5f
        gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(6f, 0f, 2f, Color.argb(200, 0, 0, 0))
    })
    box.rubberDrag(onHold, onDragRaw, onReleaseRaw, onClick = onClick)
    return box
}

/** Blur removed by design: solid low-opacity backgrounds are used instead,
 *  so this intentionally does nothing on every Android version. */
@Suppress("UNUSED_PARAMETER")
fun applyRealBlur(view: View, radius: Float = 18f) { /* no blur */ }

/** iOS 26 Liquid Glass button feel: press GROWS in place with a soft glow,
 *  drag rubber-band stretches toward the finger (max ~10dp, never moves away),
 *  thins across the stretch, far drag cancels, release springs back. */
fun View.rubberDrag(onHold: (() -> Unit)? = null,
                    onDragRaw: ((Float, Float) -> Unit)? = null,
                    onReleaseRaw: ((Float, Float) -> Boolean)? = null,
                    unclip: Boolean = true,
                    onClick: () -> Unit) {
    // A touch listener alone is invisible to TalkBack/keyboard: register the
    // same action as the click listener. Touch UP calls performClick(), and
    // the touch listener consumes the gesture, so it can never fire twice.
    setOnClickListener { onClick() }
    val holdHandler = android.os.Handler(android.os.Looper.getMainLooper())
    var holdRunnable: Runnable? = null
    // Squish clip fix: a pressed button grows/stretches past its own box,
    // but parents (button rows, panels, cards) clipped that overflow, so
    // the squish looked cut off. Unclip the two nearest non-scroll
    // ancestors (scroll views keep clipping their viewport on purpose).
    // Buttons are usually created before being added, so also run on attach.
    fun unclipAncestors() {
        // ALL ancestors, not just two: bottom-nav tabs sit inside
        // bar -> shell column -> root frame, header buttons inside
        // header -> header block -> column -> root, and the outer
        // containers kept clipping the squish ("kata kata" cut look).
        // Only a ScrollView keeps clipping its own viewport.
        if (this is ViewGroup) { clipChildren = false; clipToPadding = false }
        var p = parent
        while (p is ViewGroup) {
            if (p is android.widget.ScrollView ||
                p is android.widget.HorizontalScrollView) break
            p.clipChildren = false; p.clipToPadding = false
            p = p.parent
        }
    }
    if (unclip) { unclipAncestors(); post { unclipAncestors() } }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (unclip) unclipAncestors() }
        override fun onViewDetachedFromWindow(v: View) {
            // Rebuilt/rotated away mid-press: the pending hold must not fire
            // on a dead view, and springs must not keep animating it.
            holdRunnable?.let { holdHandler.removeCallbacks(it) }
            holdRunnable = null
            cancelSprings(v); v.animate().cancel()
        }
    })
    var downX = 0f; var downY = 0f
    val maxPull = context.dp(10f).toFloat()
    val cancelDist = context.dp(72f).toFloat()
    val origElevation = elevation
    val origForeground = foreground
    var holdFired = false
    var scrollCancelled = false
    fun hasScrollAncestor(): Boolean {
        var p = parent
        while (p is ViewGroup) {
            if (p is android.widget.ScrollView ||
                p is android.widget.HorizontalScrollView) return true
            p = p.parent
        }
        return false
    }
    fun cancelPressVisual(v: View) {
        v.animate().cancel()
        v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f
        v.rotation = 0f; v.foreground = origForeground; v.elevation = origElevation
    }
    fun rubber(d: Float): Float {
        val a = abs(d)
        val v = maxPull * (1f - kotlin.math.exp(-a / (maxPull * 2.2f)))
        return if (d < 0) -v else v
    }
    setOnTouchListener { v, e ->
        val large = v.width > v.context.dp(180f)
        val grow = if (large) 1.012f else 1.06f
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (unclip) {
                    unclipAncestors()
                    // NEVER bringToFront inside a LinearLayout: it moves the
                    // view to the END of the child list, so layout order
                    // changes — library cards swapped places under the
                    // finger, folder rows jumped to the bottom, bottom-nav
                    // tabs reordered ("ulta-palta click"). Elevation (set
                    // below) already lifts the pressed view above siblings
                    // for drawing. Only stacking parents may reorder.
                    if (v.parent is android.widget.FrameLayout) v.bringToFront()
                }
                cancelSprings(v)
                downX = e.rawX; downY = e.rawY; holdFired = false; scrollCancelled = false
                if (onHold != null) {
                    holdRunnable = Runnable {
                        holdFired = true
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onHold.invoke()
                    }
                    holdHandler.postDelayed(holdRunnable!!, 300)
                }
                v.animate().cancel()
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                // glow: bright glass sheen over the button + lifted shadow
                v.foreground = GradientDrawable().apply {
                    cornerRadius = v.context.cdp(10f).toFloat()
                    setColor(Color.argb(42, 255, 255, 255))
                }
                v.elevation = origElevation + v.context.dp(8f)
                // press grows (iOS 26), springy
                v.animate().scaleX(grow).scaleY(grow).setDuration(170)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX; val dy = e.rawY - downY
                // Scrolling the library must not stretch/jump the card under
                // the finger (that read as the whole header glitching):
                // once the finger moves like a scroll, drop the press effect
                // and let the ScrollView own the gesture.
                if (scrollCancelled) return@setOnTouchListener true
                if (!holdFired && onHold == null && hasScrollAncestor() &&
                    kotlin.math.hypot(dx, dy) > v.context.dp(14f)) {
                    scrollCancelled = true; cancelPressVisual(v)
                    return@setOnTouchListener true
                }
                if (!holdFired && kotlin.math.hypot(dx, dy) > v.context.dp(18f))
                    holdRunnable?.let { holdHandler.removeCallbacks(it) }
                if (holdFired) onDragRaw?.invoke(e.rawX, e.rawY)
                val dist = kotlin.math.hypot(dx, dy)
                val far = dist > cancelDist
                // stay in place: only a slight rubber pull toward the finger
                v.translationX = rubber(dx)
                v.translationY = rubber(dy)
                if (far) {
                    // far drag = cancelling: shrink back toward normal, glow off
                    v.scaleX += (1f - v.scaleX) * 0.35f
                    v.scaleY += (1f - v.scaleY) * 0.35f
                    v.foreground = origForeground
                } else {
                    val stretchX = (abs(dx) / 420f).coerceAtMost(0.09f)
                    val stretchY = (abs(dy) / 420f).coerceAtMost(0.09f)
                    // stretch along drag, thin across it
                    v.scaleX = grow + stretchX - stretchY * 0.7f
                    v.scaleY = grow + stretchY - stretchX * 0.7f
                }
                v.rotation = (dx / 90f).coerceIn(-2f, 2f)
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (scrollCancelled) {
                    scrollCancelled = false; cancelPressVisual(v)
                    return@setOnTouchListener true
                }
                holdRunnable?.let { holdHandler.removeCallbacks(it) }
                v.foreground = origForeground
                v.elevation = origElevation
                springBack(v, DynamicAnimation.TRANSLATION_X)
                springBack(v, DynamicAnimation.TRANSLATION_Y)
                springBack(v, DynamicAnimation.SCALE_X)
                springBack(v, DynamicAnimation.SCALE_Y)
                springBack(v, DynamicAnimation.ROTATION)
                if (holdFired) {
                    // Release over an option selects it; elsewhere (or a
                    // system cancel) nothing is selected and the highlight
                    // must clear instead of staying stuck on a row.
                    if (e.actionMasked == MotionEvent.ACTION_UP)
                        onReleaseRaw?.invoke(e.rawX, e.rawY)
                    else onReleaseRaw?.invoke(-10000f, -10000f)
                } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                    // Release must land on THIS view: sliding onto the
                    // neighbouring card/button and letting go must not fire
                    // this one's click (the old 28dp pad reached well into
                    // the neighbour). Sliding within a wide row still counts.
                    val loc = IntArray(2); v.getLocationOnScreen(loc)
                    val pad = v.context.dp(6f)
                    if (e.rawX >= loc[0] - pad && e.rawX <= loc[0] + v.width + pad &&
                        e.rawY >= loc[1] - pad && e.rawY <= loc[1] + v.height + pad)
                        v.performClick()
                }
                true
            }
            else -> false
        }
    }
}

// Live springs per view, so a new press (or detach) can cancel the old
// spring-back instead of two springs fighting over scale/translation.
private val liveSprings = java.util.WeakHashMap<View, MutableList<SpringAnimation>>()
fun cancelSprings(v: View) {
    liveSprings.remove(v)?.forEach { it.cancel() }
}
fun springBack(v: View, prop: DynamicAnimation.ViewProperty) {
    val target = if (prop == DynamicAnimation.SCALE_X || prop == DynamicAnimation.SCALE_Y) 1f else 0f
    val anim = SpringAnimation(v, prop, target).apply {
        spring.stiffness = 390f
        spring.dampingRatio = 0.80f // smooth settle, no sudden jump
    }
    liveSprings.getOrPut(v) { mutableListOf() } += anim
    anim.addEndListener { _, _, _, _ -> liveSprings[v]?.remove(anim) }
    anim.start()
}

/** Small Fill-sized solid corner icon button with optional tiny label under icon. */
fun glassButton(ctx: Context, iconRes: Int, label: String? = null, sizeDp: Float = 40f, onClick: () -> Unit): LinearLayout {
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = glassBg(ctx, sizeDp / 2.6f, 64)
        layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(if (label == null) sizeDp else sizeDp + 12))
        setPadding(ctx.dp(4f), ctx.dp(4f), ctx.dp(4f), ctx.dp(2f))
    }
    box.addView(ImageView(ctx).apply {
        setImageResource(iconRes); setColorFilter(Prefs.icon(ctx))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(15f), ctx.dp(15f))
    })
    if (label != null) box.addView(TextView(ctx).apply {
        text = label; setTextColor(Prefs.fg(ctx)); textSize = 7.5f; gravity = Gravity.CENTER
        maxLines = 1
    })
    box.rubberDrag(onClick = onClick)
    return box
}

fun spacer(ctx: Context, wDp: Float) = View(ctx).apply {
    layoutParams = LinearLayout.LayoutParams(ctx.dp(wDp), 1)
}

/**
 * Solid-panel popup: morphs/springs out of the tapped button (scale+fade+rise
 * with spring overshoot), tap outside / drag down dismisses with spring back.
 */
class GlassPopup(private val root: FrameLayout) {
    private var overlay: FrameLayout? = null
    val isShowing get() = overlay != null
    var onShow: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    fun show(anchor: View, content: View, widthDp: Float = 256f, alignRight: Boolean = true) {
        dismiss(instant = true)
        val ctx = root.context
        val ov = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(86, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { dismiss() }
        }
        val card = FrameLayout(ctx).apply {
            background = glassBg(ctx, 26f, 178)
            elevation = ctx.dp(14f).toFloat()
            setPadding(ctx.dp(10f), ctx.dp(9f), ctx.dp(10f), ctx.dp(9f))
            isClickable = true
        }
        card.addView(content)
        // Position: below a top anchor (three-dot), above a bottom anchor.
        // (Old code always placed above with a huge bottom margin, pushing
        // landscape three-dot popups completely off the top of the screen.)
        val wPx = ctx.dp(widthDp).coerceAtMost((root.width - ctx.dp(20f)).coerceAtLeast(ctx.dp(200f)))
        card.measure(
            View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((root.height - ctx.dp(16f)).coerceAtLeast(ctx.dp(120f)),
                View.MeasureSpec.AT_MOST))
        val desiredH = card.measuredHeight.coerceIn(ctx.dp(80f),
            (root.height - ctx.dp(16f)).coerceAtLeast(ctx.dp(80f)))
        val loc = IntArray(2); anchor.getLocationOnScreen(loc)
        val rootLoc = IntArray(2); root.getLocationOnScreen(rootLoc)
        val anchorTop = loc[1] - rootLoc[1]
        val anchorBottom = anchorTop + anchor.height
        val anchorCentre = (loc[0] - rootLoc[0]) + anchor.width / 2
        val below = anchorTop + anchor.height / 2 < root.height / 2
        val lp = FrameLayout.LayoutParams(wPx, desiredH)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.topMargin = if (below) (anchorBottom + ctx.dp(8f))
            .coerceAtMost((root.height - desiredH - ctx.dp(8f)).coerceAtLeast(ctx.dp(8f)))
            else (anchorTop - desiredH - ctx.dp(8f)).coerceAtLeast(ctx.dp(8f))
        lp.leftMargin = (anchorCentre - wPx / 2)
            .coerceIn(ctx.dp(10f), (root.width - wPx - ctx.dp(10f)).coerceAtLeast(ctx.dp(10f)))
        card.elevation = ctx.dp(24f).toFloat()
        ov.addView(card, lp)
        root.addView(ov)
        ov.bringToFront()
        overlay = ov
        onShow?.invoke()
        // morph/spring out of the tapped button itself (iPhone-style)
        ov.alpha = 0f; ov.animate().alpha(1f).setDuration(220)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        card.pivotX = (anchorCentre - lp.leftMargin).toFloat()
        card.scaleX = 0.92f; card.scaleY = 0.92f; card.alpha = 0f
        card.translationY = (if (below) -ctx.dp(14f) else ctx.dp(14f)).toFloat()
        card.post {
            if (overlay !== ov) return@post // dismissed before first frame
            card.pivotY = if (below) 0f else card.height.toFloat()
            // Smooth fade + slide + gentle scale, options cascade below.
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                .start()
            // rows cascade in, light stagger (capped, stays fast)
            // Options fade/slide in one by one (also rows inside the
            // popup's ScrollView, which the old cascade never reached).
            selectableRows().forEachIndexed { i, row ->
                row.alpha = 0f; row.translationY = ctx.dp(6f).toFloat()
                row.animate().alpha(1f).translationY(0f)
                    .setStartDelay((i * 20).coerceAtMost(160).toLong())
                    .setDuration(240)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            }
        }
        // drag down to dismiss (rubber)
        var downY = 0f
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (dy > 0) { v.translationY = dy * 0.6f; true } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (e.actionMasked == MotionEvent.ACTION_UP &&
                        v.translationY > ctx.dp(70f)) dismiss()
                    else springBack(v, DynamicAnimation.TRANSLATION_Y)
                    true
                }
                else -> false
            }
        }
    }

    private fun selectableRows(): List<View> {
        val out = mutableListOf<View>()
        fun walk(v: View) {
            if (v.tag is Function0<*>) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        overlay?.let { walk(it) }
        return out
    }
    private fun rowAt(rawX: Float, rawY: Float): View? = selectableRows().firstOrNull { row ->
        if (!row.isShown) false else {
            val rect = android.graphics.Rect()
            row.getGlobalVisibleRect(rect) &&
                rawX >= rect.left && rawX <= rect.right &&
                rawY >= rect.top && rawY <= rect.bottom
        }
    }
    private fun clearHighlight() {
        selectableRows().forEach { row ->
            row.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
            row.foreground = null
        }
    }
    private var lastAutoScrollAt = 0L
    /** Press-hold drag: highlight the option under the finger, and
     *  auto-scroll the list when the finger nears/passes its top or
     *  bottom edge, so every item is reachable without lifting. */
    fun highlightAt(rawX: Float, rawY: Float) {
        val now = System.currentTimeMillis()
        if (now - lastAutoScrollAt > 16) {
            lastAutoScrollAt = now
            var scroll: android.widget.ScrollView? = null
            fun find(v: View) {
                if (v is android.widget.ScrollView) scroll = v
                if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
            }
            overlay?.let { find(it) }
            scroll?.let { sv ->
                val rect = android.graphics.Rect()
                if (sv.getGlobalVisibleRect(rect)) {
                    val edge = sv.context.dp(54f)
                    val step = sv.context.dp(9f)
                    when {
                        rawY > rect.bottom - edge ->
                            sv.smoothScrollBy(0, step + ((rawY - (rect.bottom - edge)) / 6f).toInt())
                        rawY < rect.top + edge ->
                            sv.smoothScrollBy(0, -step - (((rect.top + edge) - rawY) / 6f).toInt())
                    }
                }
            }
        }
        val hit = rowAt(rawX, rawY)
        selectableRows().forEach { row ->
            val on = row === hit
            row.animate().scaleX(if (on) 1.015f else 1f).scaleY(if (on) 1.015f else 1f)
                .setDuration(110).start()
            row.foreground = if (on) GradientDrawable().apply {
                cornerRadius = row.context.cdp(8f).toFloat()
                setColor(Color.argb(52, 255, 255, 255))
            } else null
        }
    }
    /** Release over an option selects it. Returns true if something was selected. */
    fun selectAt(rawX: Float, rawY: Float): Boolean {
        val hit = rowAt(rawX, rawY)
        clearHighlight()
        if (hit == null) return false
        @Suppress("UNCHECKED_CAST")
        (hit.tag as? () -> Unit)?.invoke() ?: return false
        return true
    }

    fun dismiss(instant: Boolean = false) {
        val ov = overlay ?: return
        overlay = null
        if (instant) {
            ov.animate().cancel()
            ov.getChildAt(0)?.let { it.animate().cancel(); cancelSprings(it) }
            root.removeView(ov); return
        }
        onDismiss?.invoke()
        val card = ov.getChildAt(0)
        ov.animate().alpha(0f).setDuration(190).start()
        // shrink back into a droplet (comment must not sit mid-chain: it
        // used to comment out the alpha/translation/duration after it)
        card?.animate()?.scaleX(0.94f)?.scaleY(0.94f)?.alpha(0f)
            ?.translationY(root.context.dp(12f).toFloat())?.setDuration(200)
            ?.setInterpolator(android.view.animation.AccelerateInterpolator())
            ?.withEndAction { root.removeView(ov) }?.start() ?: root.removeView(ov)
    }
}

fun popupTitle(ctx: Context, text: String, compact: Boolean = false) = TextView(ctx).apply {
    this.text = text; setTextColor(Prefs.fg(ctx)); textSize = if (compact) 13.5f else 16f
    typeface = android.graphics.Typeface.DEFAULT_BOLD
    setPadding(0, 0, 0, ctx.dp(if (compact) 5f else 8f))
}

fun popupRow(ctx: Context, iconRes: Int?, text: String, selected: Boolean,
             compact: Boolean = false, onClick: () -> Unit): LinearLayout {
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        if (compact) setPadding(ctx.dp(8f), ctx.dp(6f), ctx.dp(8f), ctx.dp(6f))
        else setPadding(ctx.dp(9f), ctx.dp(8f), ctx.dp(9f), ctx.dp(8f))
        background = if (selected) GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = ctx.cdp(9f).toFloat()
            // Selected = accent colour clearly showing (Appearance accent
            // must be visible here, in Settings and in player popups alike)
            val a = Prefs.accent(ctx)
            setColor(Color.argb(if (Prefs.isDark(ctx)) 96 else 72,
                Color.red(a), Color.green(a), Color.blue(a)))
        } else glassBg(ctx, 14f, 36)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = ctx.dp(if (compact) 3f else 4f) }
    }
    if (iconRes != null) row.addView(ImageView(ctx).apply {
        setImageResource(iconRes)
        setColorFilter(if (selected) Prefs.accent(ctx) else Prefs.icon(ctx))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(18f), ctx.dp(18f)).apply { rightMargin = ctx.dp(9f) }
    })
    row.addView(TextView(ctx).apply {
        this.text = text; setTextColor(Prefs.fg(ctx)); textSize = if (compact) 12.5f else 13.5f
        if (selected) typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    if (selected) row.addView(ImageView(ctx).apply {
        setImageResource(R.drawable.ic_check); setColorFilter(Prefs.accent(ctx))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(if (compact) 17f else 20f),
            ctx.dp(if (compact) 17f else 20f))
    })
    row.tag = onClick // press-hold drag-select target
    row.rubberDrag(onClick = onClick)
    return row
}

/** Floating bottom navigation bar (corner shape), exactly like the design pictures:
 *  Home / Library / Folders / Settings, active tab = white/charcoal corner block behind icon. */
fun bottomNav(ctx: Context, active: Int, onTab: (Int) -> Unit): LinearLayout {
    val tabs = listOf(
        Triple(R.drawable.ic_house, Prefs.t(ctx, "home"), 0),
        Triple(R.drawable.ic_video_camera, Prefs.t(ctx, "library"), 1),
        Triple(R.drawable.ic_folder, Prefs.t(ctx, "folders"), 2),
        Triple(R.drawable.ic_gear, Prefs.t(ctx, "settings"), 3)
    )
    val bar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = glassBg(ctx, 34f, 150); elevation = ctx.dp(12f).toFloat()
        clipChildren = false; clipToPadding = false
        setPadding(ctx.dp(6f), ctx.dp(6f), ctx.dp(6f), ctx.dp(6f))
        // Callers place this in a vertical layout below scrolling content,
        // so it can never overlap cards/rows.
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = ctx.dp(16f); rightMargin = ctx.dp(16f)
            topMargin = ctx.dp(6f); bottomMargin = ctx.dp(10f)
        }
    }
    tabs.forEach { (icon, label, index) ->
        val selected = index == active
        val tab = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setPadding(0, ctx.dp(2f), 0, ctx.dp(2f))
            contentDescription = label
        }
        tab.addView(FrameLayout(ctx).apply {
            if (selected) background = GradientDrawable().apply {
                cornerRadius = ctx.cdp(10f).toFloat(); setColor(Prefs.accent(ctx)) }
            layoutParams = LinearLayout.LayoutParams(ctx.dp(58f), ctx.dp(34f))
            addView(ImageView(ctx).apply {
                setImageResource(icon)
                setColorFilter(if (selected) Prefs.onAccent(ctx) else Prefs.icon(ctx))
                layoutParams = FrameLayout.LayoutParams(ctx.dp(23f), ctx.dp(23f), Gravity.CENTER)
            })
        })
        tab.addView(TextView(ctx).apply {
            text = label; textSize = 11f; gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (selected) Prefs.fg(ctx) else Prefs.subFg(ctx))
            setPadding(0, ctx.dp(2f), 0, 0)
        })
        tab.tag = index
        tab.rubberDrag { onTab(index) }
        bar.addView(tab)
    }
    return bar
}


/** Skeleton loading block: soft rounded placeholder with a light shimmer
 *  sweeping across, so waiting never feels boring/dead. */
class SkeletonBlock(ctx: Context, private val radiusDp: Float = 16f) : View(ctx) {
    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1150; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { animator?.cancel(); animator = null; super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val dark = Prefs.isDark(context)
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = context.dp((radiusDp * 0.45f * Prefs.cornerScale(context)).coerceIn(1f, 26f)).toFloat()
        paint.shader = null
        paint.color = if (dark) Color.argb(46, 255, 255, 255) else Color.argb(38, 24, 24, 24)
        c.drawRoundRect(rect, r, r, paint)
        // sweeping highlight
        val w = width.toFloat().coerceAtLeast(1f)
        val cx = -w * 0.6f + phase * w * 2.2f
        val hi = if (dark) Color.argb(52, 255, 255, 255) else Color.argb(90, 255, 255, 255)
        paint.shader = LinearGradient(cx - w * 0.45f, 0f, cx + w * 0.45f, height.toFloat(),
            intArrayOf(Color.TRANSPARENT, hi, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, paint)
        paint.shader = null
    }
}

fun skeletonBlock(ctx: Context, wDp: Float, hDp: Float, radiusDp: Float = 14f) =
    SkeletonBlock(ctx, radiusDp).apply {
        layoutParams = if (wDp < 0) LinearLayout.LayoutParams(-1, ctx.dp(hDp))
            else LinearLayout.LayoutParams(ctx.dp(wDp), ctx.dp(hDp))
    }

private fun skelTitle(ctx: Context) = skeletonBlock(ctx, 150f, 22f, 8f).apply {
    (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ctx.dp(22f); bottomMargin = ctx.dp(12f) }
}
private fun skelLine(ctx: Context, w: Float) = skeletonBlock(ctx, w, 13f, 7f).apply {
    (layoutParams as LinearLayout.LayoutParams).topMargin = ctx.dp(8f)
}

/** Skeleton of the Home screen: folder cards, continue card, recent grid. */
fun skeletonHome(ctx: Context): LinearLayout {
    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    col.addView(skelTitle(ctx))
    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    repeat(3) {
        row.addView(skeletonBlock(ctx, 138f, 112f, 20f).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = ctx.dp(10f) })
    }
    col.addView(row)
    col.addView(skelTitle(ctx))
    col.addView(skeletonBlock(ctx, -1f, 178f, 22f))
    col.addView(skelTitle(ctx))
    repeat(2) {
        val gridRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(14f) }
        }
        repeat(2) { i ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i == 0) rightMargin = ctx.dp(7f) else leftMargin = ctx.dp(7f) }
            }
            card.addView(skeletonBlock(ctx, -1f, 104f, 18f))
            card.addView(skelLine(ctx, 120f)); card.addView(skelLine(ctx, 80f))
            gridRow.addView(card)
        }
        col.addView(gridRow)
    }
    return col
}

/** Skeleton of Library/Folders/Settings lists: title + glass rows. */
fun skeletonList(ctx: Context, withHeaderCard: Boolean = false): LinearLayout {
    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    if (withHeaderCard) {
        col.addView(skeletonBlock(ctx, 170f, 36f, 10f).apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ctx.dp(4f); bottomMargin = ctx.dp(16f) } })
        col.addView(skeletonBlock(ctx, -1f, 104f, 26f))
    }
    col.addView(skelTitle(ctx))
    repeat(6) {
        col.addView(skeletonBlock(ctx, -1f, 64f, 18f).apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = ctx.dp(10f) })
    }
    return col
}

/** Animate an existing bottom bar to a new active tab in place (no
 *  rebuild): selected pill springs in with a small icon bounce,
 *  others settle back. Fast: 220ms, transform-only. */
fun animateBottomNav(bar: LinearLayout, active: Int) {
    val ctx = bar.context
    for (i in 0 until bar.childCount) {
        val tab = bar.getChildAt(i) as? LinearLayout ?: continue
        val index = tab.tag as? Int ?: i
        val selected = index == active
        val pill = tab.getChildAt(0) as? FrameLayout ?: continue
        val icon = pill.getChildAt(0) as? ImageView
        val label = tab.getChildAt(1) as? TextView
        pill.background = if (selected) GradientDrawable().apply {
            cornerRadius = ctx.cdp(10f).toFloat(); setColor(Prefs.accent(ctx)) } else null
        icon?.setColorFilter(if (selected) Prefs.onAccent(ctx) else Prefs.icon(ctx))
        label?.setTextColor(if (selected) Prefs.fg(ctx) else Prefs.subFg(ctx))
        pill.animate().cancel(); icon?.animate()?.cancel(); label?.animate()?.cancel()
        if (selected) {
            pill.scaleX = 0.72f; pill.scaleY = 0.72f
            pill.animate().scaleX(1f).scaleY(1f).setDuration(240)
                .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
            icon?.translationY = ctx.dp(5f).toFloat()
            icon?.animate()?.translationY(0f)?.setDuration(240)
                ?.setInterpolator(android.view.animation.OvershootInterpolator(2.6f))?.start()
            label?.alpha = 0.4f
            label?.animate()?.alpha(1f)?.setDuration(180)?.start()
        } else {
            pill.animate().scaleX(0.94f).scaleY(0.94f).setDuration(160).start()
            icon?.animate()?.translationY(0f)?.setDuration(160)?.start()
            label?.animate()?.alpha(0.85f)?.setDuration(160)?.start()
        }
    }
}
