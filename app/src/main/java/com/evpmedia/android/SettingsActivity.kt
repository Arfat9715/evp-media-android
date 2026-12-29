package com.evpmedia.android

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*

/** Settings: appearance modes/themes, playback, gestures, subtitles, equalizer,
 *  sleep timer, language, about/version/donate. Everything persisted + applied. */
class SettingsActivity : Activity() {
    private var scrollView: ScrollView? = null
    private var savedScrollY = 0
    private var page: String? = null // null = main list only; else separate sub-page
    private var animateNext = false
    private var smoothNext = false
    private var hostFrame: FrameLayout? = null
    private var rootColumn: LinearLayout? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val versionName: String by lazy {
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "0.04.1" }
        catch (e: Exception) { "0.04.1" }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        useMaxRefreshRate()
        // Recreate (system dark/light switch, font size, fold) must land back
        // on the same sub-page, not dump the user on the main list.
        page = savedInstanceState?.getString("page")
        savedScrollY = savedInstanceState?.getInt("scrollY") ?: 0
        // Skeleton shimmer first, then the real settings (never a dead screen)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pageBg(this@SettingsActivity) }
        val skelScroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        val skelCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(20f), dp(18f), dp(18f))
            addView(skeletonList(this@SettingsActivity, withHeaderCard = true))
        }
        skelScroll.addView(skelCol); root.addView(skelScroll)
        root.addView(bottomNav(this, 3) { index -> onBottomTab(index) })
        setContentView(root)
        // Guarded + cancelled in onDestroy: tapping a bottom tab or Back
        // during the skeleton must not rebuild a finishing activity.
        handler.postDelayed({ if (!isFinishing && !isDestroyed) build() }, 450)
    }

    override fun onResume() {
        super.onResume()
        UpdateChecker.onResume(this) // continue install after Android permission
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
        outState.putInt("scrollY", scrollView?.scrollY ?: savedScrollY)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun onBottomTab(index: Int) {
        if (index == 3) {
            // Settings tab from a sub-page returns to the main list.
            if (page != null) { page = null; savedScrollY = 0; animateNext = true; build() }
            return
        }
        startActivity(Intent(this, MainActivity::class.java)
            .putExtra("tab", index)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_left, R.anim.exit_right)
    }

    private fun rebuild() {
        savedScrollY = scrollView?.scrollY ?: 0   // don't jump to top on every toggle
        smoothNext = true // crossfade old -> new, never a sudden jump/flash
        build()
    }

    private fun build() {
        val prefs = Prefs.p(this)
        val scroll = ScrollView(this).apply { background = pageBg(this@SettingsActivity) }
        scrollView = scroll
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(20f), dp(18f), dp(18f))
        }
        scroll.addView(col)

        // Header like iPhone Settings picture: big title + EVP profile card
        col.addView(TextView(this).apply {
            text = Prefs.t(this@SettingsActivity, "settings")
            setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 34f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, dp(4f), 0, dp(16f))
        })
        val profile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@SettingsActivity, 26f, 66); elevation = dp(7f).toFloat()
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        }
        profile.addView(FrameLayout(this).apply {
            background = glassBg(this@SettingsActivity, 20f, 90)
            layoutParams = LinearLayout.LayoutParams(dp(72f), dp(72f))
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = FrameLayout.LayoutParams(dp(54f), dp(54f), Gravity.CENTER)
            })
        })
        profile.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = android.text.SpannableString("EVP Media").apply {
                    setSpan(android.text.style.ForegroundColorSpan(Prefs.accent(this@SettingsActivity)),
                        4, 9, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 22f
                typeface = android.graphics.Typeface.DEFAULT_BOLD })
            addView(TextView(this@SettingsActivity).apply {
                text = "Every Video Player Media\nby Mohammad Arafat · Version $versionName"
                setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 13f
                setPadding(0, dp(3f), 0, 0); setLineSpacing(0f, 1.25f) })
        })
        col.addView(profile)

        fun section(icon: Int, titleKey: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(24f), 0, dp(10f))
            }
            row.addView(ImageView(this).apply {
                setImageResource(icon); setColorFilter(Prefs.icon(this@SettingsActivity))
                layoutParams = LinearLayout.LayoutParams(dp(21f), dp(21f))
            })
            row.addView(TextView(this).apply {
                text = Prefs.t(this@SettingsActivity, titleKey)
                setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 17f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(9f), 0, 0, 0)
            })
            col.addView(row)
        }
        fun card(): LinearLayout {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = glassBg(this@SettingsActivity, 22f, 58)
                setPadding(dp(12f), dp(12f), dp(12f), dp(6f))
                elevation = dp(6f).toFloat()
            }
            col.addView(c); return c
        }
        fun choice(parent: LinearLayout, icon: Int?, label: String, selected: Boolean, action: () -> Unit) {
            parent.addView(popupRow(this, icon, label, selected) { action(); rebuild() })
        }
        fun toggle(parent: LinearLayout, icon: Int, label: String, key: String, def: Boolean) {
            val on = prefs.getBoolean(key, def)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = glassBg(this@SettingsActivity, 14f, if (on) 92 else 36)
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6f) }
            }
            row.addView(ImageView(this).apply {
                setImageResource(icon); setColorFilter(Prefs.icon(this@SettingsActivity))
                layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { rightMargin = dp(10f) }
            })
            row.addView(TextView(this).apply {
                text = label; setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 14.5f
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(Switch(this).apply {
                isChecked = on
                thumbTintList = android.content.res.ColorStateList.valueOf(
                    if (on) Prefs.onAccent(this@SettingsActivity) else Prefs.inverse(this@SettingsActivity))
                trackTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Prefs.accent(this@SettingsActivity), Color.argb(90, 160, 160, 170)))
                setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply(); rebuild() }
            })
            row.rubberDrag { prefs.edit().putBoolean(key, !on).apply(); rebuild() }
            parent.addView(row)
        }

        var c: LinearLayout
        // ---- Main list ONLY: tapping an option opens its own sub-page ----
        if (page == null) {
            fun menuRow(icon: Int, key: String, title: String, sub: String) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = glassBg(this@SettingsActivity, 20f, 66); elevation = dp(5f).toFloat()
                    setPadding(dp(16f), dp(15f), dp(14f), dp(15f))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) }
                    isClickable = true; isFocusable = true; contentDescription = title
                }
                row.addView(ImageView(this).apply {
                    setImageResource(icon); setColorFilter(Prefs.icon(this@SettingsActivity))
                    layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { rightMargin = dp(14f) }
                })
                row.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    addView(TextView(this@SettingsActivity).apply {
                        text = title; setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 16.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD })
                    addView(TextView(this@SettingsActivity).apply {
                        text = sub; setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 13f
                        setPadding(0, dp(2f), 0, 0) })
                })
                row.addView(TextView(this).apply {
                    text = "\u203A"; setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 26f })
                row.rubberDrag { page = key; savedScrollY = 0; animateNext = true; build() }
                col.addView(row)
            }
            val langName = Prefs.languages.firstOrNull { it.first == Prefs.language(this) }?.second
                ?: Prefs.language(this)
            menuRow(R.drawable.ic_palette, "appearance", Prefs.t(this, "appearance"),
                "${Prefs.themeMode(this).replaceFirstChar { it.uppercase() }} \u00B7 ${Prefs.accentName(this)} \u00B7 ${Prefs.glass(this)} panel" +
                if (Prefs.blueLight(this) != "Off") " \u00B7 Blue light ${Prefs.blueLight(this)}" else "")
            menuRow(R.drawable.ic_translate, "language", Prefs.t(this, "language"), langName)
            menuRow(R.drawable.ic_play, "playback", Prefs.t(this, "playback"),
                if (Prefs.sleepMinutes(this) > 0) "Sleep timer ${Prefs.sleepMinutes(this)} min" else "Resume, background play, sleep timer")
            menuRow(R.drawable.ic_hand, "gestures", Prefs.t(this, "gestures"),
                "Swipe seek, volume / brightness, double-tap")
            menuRow(R.drawable.ic_subtitles, "subtitles", Prefs.t(this, "subtitles"),
                "${prefs.getString("subSize", "Medium")} \u00B7 ${prefs.getString("subColor", "White")}")
            menuRow(R.drawable.ic_sliders_horizontal, "equalizer", Prefs.t(this, "equalizer"), "Presets")
            menuRow(R.drawable.ic_info, "about", Prefs.t(this, "about"), "Version $versionName \u00B7 Donate")
        } else {
            // Sub-page header: back returns to the main list
            val back = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(18f), 0, dp(2f)); isClickable = true; isFocusable = true
                contentDescription = "Back to Settings"
            }
            back.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_caret_left)
                setColorFilter(Prefs.icon(this@SettingsActivity))
                layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f))
            })
            back.addView(TextView(this).apply {
                text = Prefs.t(this@SettingsActivity, "settings")
                setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD })
            back.rubberDrag { page = null; savedScrollY = 0; animateNext = true; build() }
            col.addView(back)
        }

        if (page == "appearance") {
        // ---- Appearance: dark/light/system, accent colours, panel opacity ----
        section(R.drawable.ic_palette, "appearance")
        c = card()
        choice(c, R.drawable.ic_moon, Prefs.t(this, "dark"), Prefs.themeMode(this) == "dark") {
            prefs.edit().putString("themeMode", "dark").apply() }
        choice(c, R.drawable.ic_sun, Prefs.t(this, "light"), Prefs.themeMode(this) == "light") {
            prefs.edit().putString("themeMode", "light").apply() }
        choice(c, R.drawable.ic_hand, Prefs.t(this, "system"), Prefs.themeMode(this) == "system") {
            prefs.edit().putString("themeMode", "system").apply() }

        c = card()
        c.addView(TextView(this).apply {
            text = Prefs.t(this@SettingsActivity, "accentColour"); setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(4f), 0, 0, dp(10f))
        })
        // 4 x 2 named grid: every colour is easy to see and tap, and the
        // selected one is unmistakable (strong neutral cell + check + bold name).
        Prefs.accents.chunked(4).forEach { chunk ->
            val swatchRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) }
            }
            chunk.forEach { (name, color) ->
                val selected = Prefs.accentName(this) == name
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        leftMargin = dp(3f); rightMargin = dp(3f) }
                    setPadding(dp(4f), dp(8f), dp(4f), dp(7f))
                    if (selected) background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE; cornerRadius = cdp(10f).toFloat()
                        setColor(Color.argb(if (Prefs.isDark(this@SettingsActivity)) 96 else 72,
                            Color.red(color), Color.green(color), Color.blue(color)))
                    }
                    contentDescription = if (selected) "$name, selected" else name
                }
                cell.addView(FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE; cornerRadius = cdp(10f).toFloat(); setColor(color)
                    }
                    elevation = dp(if (selected) 9f else 3f).toFloat()
                    layoutParams = LinearLayout.LayoutParams(dp(44f), dp(44f))
                    if (selected) addView(ImageView(this@SettingsActivity).apply {
                        setImageResource(R.drawable.ic_check)
                        setColorFilter(if (0.299 * Color.red(color) + 0.587 * Color.green(color) +
                            0.114 * Color.blue(color) > 150) Color.rgb(26,26,26) else Color.WHITE)
                        layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER)
                    })
                })
                cell.addView(TextView(this).apply {
                    text = name; gravity = Gravity.CENTER; textSize = 11.5f
                    setTextColor(if (selected) Prefs.fg(this@SettingsActivity)
                                 else Prefs.subFg(this@SettingsActivity))
                    if (selected) typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(0, dp(5f), 0, 0)
                })
                cell.rubberDrag { prefs.edit().putString("accent", name).apply(); rebuild() }
                swatchRow.addView(cell)
            }
            c.addView(swatchRow)
        }
        c.addView(TextView(this).apply {
            text = "Selected: ${Prefs.accentName(this@SettingsActivity)}"
            setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 13.5f
            setPadding(dp(4f), 0, 0, dp(8f))
        })

        c = card()
        c.addView(TextView(this).apply {
            text = Prefs.t(this@SettingsActivity, "panelOpacity"); setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(4f), 0, 0, dp(8f))
        })
        listOf("Low", "Medium", "High").forEach { g ->
            choice(c, R.drawable.ic_waveform, "$g panel", Prefs.glass(this) == g) {
                prefs.edit().putString("glass", g).apply() }
        }
        // Live preview: this strip IS a player panel at the chosen opacity,
        // over a bright block, so Low/Medium/High difference is obvious.
        c.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = cdp(12f).toFloat(); setColor(Prefs.accent(this@SettingsActivity)) }
            layoutParams = LinearLayout.LayoutParams(-1, dp(64f)).apply {
                topMargin = dp(4f); bottomMargin = dp(8f) }
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = glassBg(this@SettingsActivity, 24f, 118)
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
                    leftMargin = dp(14f); rightMargin = dp(14f) }
                addView(ImageView(this@SettingsActivity).apply {
                    setImageResource(R.drawable.ic_play); setColorFilter(Prefs.icon(this@SettingsActivity))
                    layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { rightMargin = dp(10f) } })
                addView(TextView(this@SettingsActivity).apply {
                    text = "Panel preview · ${Prefs.glass(this@SettingsActivity)}"
                    setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 13.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD })
            })
        })

        // Blue light filter (eye comfort): warm overlay over the video.
        // Same setting as player three-dot (portrait) / top bar (landscape).
        c = card()
        c.addView(TextView(this).apply {
            text = "Blue light filter"; setTextColor(Prefs.fg(this@SettingsActivity))
            textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(4f), 0, 0, dp(2f))
        })
        c.addView(TextView(this).apply {
            text = "Warmer video for your eyes at night. Also in the player: portrait three-dot, landscape top bar."
            setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 12.5f
            setPadding(dp(4f), 0, dp(4f), dp(8f)); setLineSpacing(0f, 1.25f)
        })
        listOf("Off", "Low", "Medium", "High").forEach { level ->
            choice(c, R.drawable.ic_eye, level, Prefs.blueLight(this) == level) {
                prefs.edit().putString("blueLight", level).apply() }
        }
        // Live preview: same warm overlay the player puts over the video,
        // so the strength is visible right here, not only inside a video.
        c.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = cdp(12f).toFloat(); setColor(Color.rgb(38, 44, 52)) }
            layoutParams = LinearLayout.LayoutParams(-1, dp(84f)).apply {
                topMargin = dp(4f); bottomMargin = dp(8f) }
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = FrameLayout.LayoutParams(dp(52f), dp(52f), Gravity.CENTER) })
            addView(View(this@SettingsActivity).apply {
                setBackgroundColor(Color.argb(Prefs.blueLightAlpha(this@SettingsActivity), 255, 154, 60))
                layoutParams = FrameLayout.LayoutParams(-1, -1) })
            addView(TextView(this@SettingsActivity).apply {
                text = "Video preview · Blue light ${Prefs.blueLight(this@SettingsActivity)}"
                setTextColor(Color.WHITE); textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setShadowLayer(6f, 0f, 2f, Color.argb(200, 0, 0, 0))
                layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    .apply { bottomMargin = dp(8f) } })
        })

        // Icon colour + corner shape
        c = card()
        c.addView(TextView(this).apply {
            text = "Icons & corners"; setTextColor(Prefs.fg(this@SettingsActivity))
            textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(4f), 0, 0, dp(8f))
        })
        toggle(c, R.drawable.ic_palette, "Accent-coloured icons (off = black & white)",
            "accentIcons", false)
        listOf("Sharp", "Corner", "Rounded").forEach { style ->
            choice(c, R.drawable.ic_waveform, "$style corners",
                Prefs.cornerStyle(this) == style) {
                prefs.edit().putString("cornerStyle", style).apply() }
        }

        }
        if (page == "language") {
        // ---- Language ----
        section(R.drawable.ic_translate, "language")
        c = card()
        Prefs.languages.forEach { (code, name) ->
            choice(c, R.drawable.ic_translate, name, Prefs.language(this) == code) {
                prefs.edit().putString("language", code).apply() }
        }

        }
        if (page == "playback") {
        // ---- Playback ----
        section(R.drawable.ic_play, "playback")
        c = card()
        toggle(c, R.drawable.ic_clock_counter_clockwise, Prefs.t(this, "resume"), "resume", true)
        toggle(c, R.drawable.ic_picture_in_picture, Prefs.t(this, "backgroundPlay"), "backgroundPlay", true)
        c.addView(TextView(this).apply {
            text = Prefs.t(this@SettingsActivity, "sleepTimer"); setTextColor(Prefs.subFg(this@SettingsActivity))
            textSize = 13f; setPadding(dp(4f), dp(8f), 0, dp(8f))
        })
        listOf(0 to "Off", 5 to "5 minutes", 10 to "10 minutes", 15 to "15 minutes",
            30 to "30 minutes", 60 to "1 hour").forEach { (m, label) ->
            choice(c, R.drawable.ic_moon, label, Prefs.sleepMinutes(this) == m) {
                prefs.edit().putInt("sleepMinutes", m).apply() }
        }

        }
        if (page == "gestures") {
        // ---- Gestures ----
        section(R.drawable.ic_hand, "gestures")
        c = card()
        toggle(c, R.drawable.ic_fast_forward, Prefs.t(this, "swipeSeek"), "gestureSeek", true)
        toggle(c, R.drawable.ic_speaker_high, Prefs.t(this, "sideSwipe"), "gestureVolBright", true)
        toggle(c, R.drawable.ic_hand, Prefs.t(this, "doubleTap"), "gestureDoubleTap", true)

        }
        if (page == "subtitles") {
        // ---- Subtitles ----
        section(R.drawable.ic_subtitles, "subtitles")
        c = card()
        listOf("Small", "Medium", "Large").forEach { s ->
            choice(c, R.drawable.ic_subtitles, "Size: $s",
                prefs.getString("subSize", "Medium") == s) {
                prefs.edit().putString("subSize", s).apply() }
        }
        listOf("White", "Yellow", "Orange").forEach { s ->
            choice(c, R.drawable.ic_palette, "Colour: $s",
                prefs.getString("subColor", "White") == s) {
                prefs.edit().putString("subColor", s).apply() }
        }

        }
        if (page == "equalizer") {
        // ---- Equalizer ----
        section(R.drawable.ic_sliders_horizontal, "playback")
        // rename last section label to Equalizer (no translation key needed)
        (col.getChildAt(col.childCount - 1) as LinearLayout).getChildAt(1).let {
            (it as TextView).text = "Equalizer" }
        c = card()
        // Must be libVLC's presets, in libVLC's order: the player applies
        // eqPreset as a libVLC preset index, so listing Android's audiofx
        // presets here (different names/order) selected the wrong sound.
        val presetNames = try {
            (0 until org.videolan.libvlc.MediaPlayer.Equalizer.getPresetCount()).map { i ->
                org.videolan.libvlc.MediaPlayer.Equalizer.getPresetName(i) ?: "Preset ${i + 1}"
            }
        } catch (e: Exception) { emptyList() }
        if (presetNames.isEmpty()) c.addView(TextView(this).apply {
            text = "Equalizer presets are not available on this device."
            setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 13.5f
            setPadding(dp(4f), dp(4f), dp(4f), dp(10f))
        })
        presetNames.forEachIndexed { i, name ->
            choice(c, R.drawable.ic_waveform, name, prefs.getInt("eqPreset", -1) == i) {
                prefs.edit().putInt("eqPreset", i).apply()
                Toast.makeText(this, "Equalizer: $name", Toast.LENGTH_SHORT).show() }
        }

        }
        if (page == "about") {
        // ---- About / version / donate ----
        section(R.drawable.ic_info, "about")
        c = card()
        // Portrait logo credit: the creator's own portrait logo + name
        c.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.arafat_portrait)
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, cdp(12f).toFloat()) } }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(dp(64f), dp(64f))
            })
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(14f), 0, 0, 0)
                addView(TextView(this@SettingsActivity).apply {
                    text = "Mohammad Arafat"; setTextColor(Prefs.fg(this@SettingsActivity))
                    textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
                addView(TextView(this@SettingsActivity).apply {
                    text = "Creator of EVP Media"
                    setTextColor(Prefs.subFg(this@SettingsActivity)); textSize = 13f
                    setPadding(0, dp(2f), 0, 0) })
            })
        })
        c.addView(TextView(this).apply {
            text = "EVP Media — Every Video Player Media\nVersion $versionName\nFree and open source, created by Mohammad Arafat.\nEvery format, every phone, nobody left out.\n\nLicence: GNU General Public License v3.0 (GPL-3.0).\nYou may use, study, share and improve EVP Media freely, as long as shared versions stay free and open source under the same GPL licence. EVP Media comes with no warranty.\n\nPlayback engine: VLC (libVLC) by VideoLAN, LGPL-2.1."
            setTextColor(Prefs.fg(this@SettingsActivity)); textSize = 14f
            setPadding(0, dp(8f), 0, dp(10f)); setLineSpacing(0f, 1.25f)
        })
        c.addView(popupRow(this, R.drawable.ic_arrows_clockwise, "Check for updates", false) {
            hostFrame?.let { UpdateChecker.manualCheck(this, it) } })
        toggle(c, R.drawable.ic_heart, "Donation popup on launch", "donationPopup", true)
        c.addView(popupRow(this, R.drawable.ic_heart, "Donate on Patreon", false) {
            openUrl("https://www.patreon.com/c/MohammadArafat") })
        c.addView(popupRow(this, R.drawable.ic_heart, "Donate with Crypto", false) {
            openUrl("https://nowpayments.io/donation/evpmedia") })
        c.addView(popupRow(this, R.drawable.ic_share, "EVP Media website", false) {
            openUrl("https://evp-media.pages.dev/") })
        c.addView(popupRow(this, R.drawable.ic_info, "GPL-3.0 licence", false) {
            openUrl("https://www.gnu.org/licenses/gpl-3.0.html") })
        c.addView(popupRow(this, R.drawable.ic_share, "Source code on GitHub", false) {
            openUrl("https://github.com/Arfat9715/evp-media-android") })

        }
        // Floating bottom navigation (Home/Library/Folders/Settings), Settings active.
        // Change glitch fix: the window/root is created ONCE. A setting change
        // used to setContentView() a whole new root and restore scroll in a
        // later frame, so the page flashed and jumped ("dhum kore jhakuni").
        // Now the old page is snapshotted and crossfaded over the new one in
        // the same root, with scroll restored before the first draw.
        val nav = bottomNav(this, 3) { index -> onBottomTab(index) }
        val host = hostFrame
        if (host == null) {
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = pageBg(this@SettingsActivity) }
            rootColumn = root
            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(nav)
            val frame = FrameLayout(this).apply { addView(root, FrameLayout.LayoutParams(-1, -1)) }
            hostFrame = frame
            setContentView(frame)
        } else {
            var snapshot: ImageView? = null
            var bmp: Bitmap? = null
            if (smoothNext && host.width > 0 && host.height > 0) {
                try {
                    bmp = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
                    host.draw(Canvas(bmp))
                    snapshot = ImageView(this).apply {
                        setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
                        isClickable = false; isFocusable = false
                    }
                } catch (e: Exception) { snapshot = null; bmp = null }
            }
            smoothNext = false
            val root = rootColumn!!
            root.background = pageBg(this)
            root.removeAllViews()
            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(nav)
            if (savedScrollY > 0) scroll.scrollTo(0, savedScrollY)
            if (snapshot != null) {
                host.addView(snapshot, FrameLayout.LayoutParams(-1, -1))
                snapshot.animate().alpha(0f).setDuration(230)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction { host.removeView(snapshot); bmp?.recycle() }.start()
            }
        }
        if (animateNext) {
            animateNext = false
            col.alpha = 0f; col.translationX = dp(26f).toFloat()
            col.animate().alpha(1f).translationX(0f).setDuration(280)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        if (savedScrollY > 0) {
            scroll.scrollTo(0, savedScrollY)
            scroll.post { scroll.scrollTo(0, savedScrollY) }
        }
    }

    override fun onBackPressed() {
        if (page != null) { page = null; savedScrollY = 0; animateNext = true; build() }
        else super.onBackPressed()
    }
    private fun openUrl(u: String) =
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (e: Exception) {}
}
