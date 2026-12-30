package com.evpmedia.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import java.security.MessageDigest
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors

data class VideoItem(
    val uri: Uri, val title: String, val folder: String, val durationMs: Long,
    val id: Long, val sizeBytes: Long = 0, val width: Int = 0, val height: Int = 0,
    val dateModified: Long = 0, // MediaStore DATE_MODIFIED, seconds
    val folderKey: String = "" // full relative path; folder is display name only
)

/**
 * Home / Library / Folders exactly like the design pictures
 * (Android home design + iPhone Library): bucket header "EVP Media",
 * search pill with orange sliders button, Folders cards, Continue Watching,
 * Recent/All Videos grid, floating bottom pill Home/Library/Folders/Settings.
 * First open: iPhone-style permission dialog over the home, once.
 */
class MainActivity : Activity() {
    private lateinit var rootFrame: FrameLayout
    private lateinit var shellColumn: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var searchBox: EditText
    private var searchRow: LinearLayout? = null
    private var searchVisible = false
    private lateinit var subtitle: TextView
    private var bottomBar: LinearLayout? = null
    private var permissionOverlay: View? = null
    private var videos: List<VideoItem> = emptyList()
    private var loaded = false
    private var tab = 0                 // 0 Home, 1 Library, 2 Folders (3 = Settings activity)
    private var openFolder: String? = null // folderKey of the open folder
    private var openSeries: String? = null // series key of the open series
    private var openFolderName: String? = null
    private var gridLimit = 36
    private var gridLimitKey = ""
    private var gridTotal = 0 // lazy paging: auto-grow near scroll bottom
    private var searchDebounce: Runnable? = null
    private var internalLaunch = false // our own player/settings/picker/consent
    private var donationPending = false
    // Update popup comes first on entry: donation waits until the update
    // check has settled (no update, or Later tapped on the update popup).
    private var updateEntryActive = false
    private var updateSettled = false
    private var firstResume = true
    private var permissionRequestPending = false
    private val loadGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private var query = ""
    private var sortMode = "date_desc" // persisted as "librarySort"
    private val sortOptions = listOf(
        Triple("date_desc", "Date · Newest first", R.drawable.ic_arrows_clockwise),
        Triple("date_asc", "Date · Oldest first", R.drawable.ic_clock_counter_clockwise),
        Triple("name_asc", "Name · A to Z", R.drawable.ic_playlist),
        Triple("name_desc", "Name · Z to A", R.drawable.ic_playlist),
        Triple("size_desc", "File size · Largest first", R.drawable.ic_hard_drives),
        Triple("size_asc", "File size · Smallest first", R.drawable.ic_hard_drives),
        Triple("duration_desc", "Duration · Longest first", R.drawable.ic_film_strip),
        Triple("duration_asc", "Duration · Shortest first", R.drawable.ic_film_strip)
    )
    private var openPlaylist = false
    private var mainScroll: ScrollView? = null
    private var openPrivate = false
    private var privateUnlocked = false
    private var selecting = false
    private var selectForPrivate = false // Add-videos flow returns to Private
    private val selectedUris = mutableSetOf<String>()
    private var skeletonToken = 0
    // Pull-to-refresh (beautiful reload pill under the header)
    private var pullPill: LinearLayout? = null
    private var pullIcon: ImageView? = null
    private var pullTitle: TextView? = null
    private var pullSub: TextView? = null
    private var pullDownX = 0f
    private var pullDownY = 0f
    private var pulling = false
    private var pullReady = false
    private var pullRefreshing = false
    private var pullOffset = 0f
    private var pullSpin: android.animation.ObjectAnimator? = null
    private var resumed = false
    private var appearanceSig = ""
    private fun currentAppearanceSig() = listOf(
        Prefs.themeMode(this), Prefs.accentName(this), Prefs.glass(this),
        Prefs.accentIcons(this).toString(), Prefs.cornerStyle(this),
        Prefs.language(this)).joinToString("|")
    companion object { private var donationShownThisProcess = false }
    private val handler = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    // Thumbnail cache: every re-render used to reload every thumbnail from
    // disk, so cards popped in one by one after any change (the glitch).
    // Cached thumbs now appear in the same frame as the card.
    private val thumbCache = object : android.util.LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    /** ACTION_VIEW from a file manager: play it. Returns true if handled. */
    private fun handleViewIntent(i: Intent?): Boolean {
        val data = i?.data ?: return false
        if (i.action != Intent.ACTION_VIEW) return false
        startPlayer(listOf(data), 0, listOf(data.lastPathSegment ?: "Video"))
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        useMaxRefreshRate()
        if (handleViewIntent(intent)) { finish(); return }
        tab = (intent?.getIntExtra("tab", 0) ?: 0).coerceIn(0, 2)
        sortMode = Prefs.p(this).getString("librarySort", "date_desc") ?: "date_desc"
        if (sortOptions.none { it.first == sortMode }) sortMode = "date_desc"
        PlayerHolder.ensureEngine(this) // preload: first video starts fast
        buildShell()
        if (savedInstanceState == null) showLoadingScreen()
        appearanceSig = currentAppearanceSig()
        render()
        ensurePermission()
        beginUpdateCheck() // update check starts the moment the app is entered
    }

    /** Every entry into the app: check for an update right away. The popup
     *  waits only for the permission flow, and the donation popup waits
     *  for this to settle, so update always comes before donation. */
    private fun beginUpdateCheck() {
        if (updateEntryActive || !::rootFrame.isInitialized) return
        updateEntryActive = true; updateSettled = false
        UpdateChecker.autoCheck(this, rootFrame, canShow = {
            resumed && permissionOverlay == null && !permissionRequestPending
        }) {
            updateEntryActive = false; updateSettled = true
            maybeDonation()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTask: opening a video from a file manager while EVP is
        // already running arrives here, not in onCreate.
        if (handleViewIntent(intent)) return
        tab = (intent?.getIntExtra("tab", 0) ?: 0).coerceIn(0, 2)
        openFolder = null; openFolderName = null; openSeries = null
        openPrivate = false; privateUnlocked = false
        selecting = false; selectForPrivate = false; selectedUris.clear()
        if (::content.isInitialized) { refreshBottomNav(); renderAnimated() }
    }

    override fun onResume() {
        super.onResume(); resumed = true
        val internal = internalLaunch; internalLaunch = false
        // Re-entering from outside (home/launcher) checks again right away,
        // so Later only hides the update popup for that one entry. Coming
        // back from our own player/settings does not re-check.
        if (firstResume) firstResume = false
        else if (!internal) beginUpdateCheck()
        if (!internal && openPrivate && !privateUnlocked) openPrivate = false
        if (PlayerHolder.pipActive) {
            // Reopening the app while PiP floats must expand the existing
            // player, not show Home underneath a stale PiP window.
            internalLaunch = true; startActivity(Intent(this, PlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("restoreOnly", true)
            })
            return
        }
        // Appearance changed in Settings: rebuild the whole shell (header,
        // page colour, search, bottom nav), not just the content — the old
        // shell was built once in onCreate, so accent / panel opacity /
        // icons / corners / theme looked like they did nothing back here.
        if (::content.isInitialized && permissionOverlay == null &&
            appearanceSig != currentAppearanceSig()) {
            appearanceSig = currentAppearanceSig()
            val keepQuery = query; val keepSearch = searchVisible
            val snap = captureView(rootFrame) // crossfade, no sudden jump back from Settings
            buildShell()
            if (snap != null) fadeSnapshotOver(snap, 0, 0, rootFrame.width, rootFrame.height)
            query = keepQuery; searchVisible = keepSearch
            if (keepSearch) {
                searchRow?.visibility = View.VISIBLE
                if (keepQuery.isNotEmpty()) searchBox.setText(keepQuery)
            }
        }
        // Refresh Continue Watching immediately from saved progress, then
        // rescan the gallery (new downloads) like iPhone does.
        if (loaded && permissionOverlay == null) render()
        if (loaded && permissionOverlay == null && hasVideoPermission()) loadVideos()
        maybeDonation() // retry if it could not show last time (after update)
        UpdateChecker.onResume(this) // continue install after Android permission
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        pullSpin?.cancel(); pullSpin = null
        pool.shutdownNow()
        super.onDestroy()
    }

    override fun onPause() {
        closePreview()
        resumed = false
        // Private re-locks when the user leaves the app. Our own player /
        // settings / picker / share / system-consent launches set
        // internalLaunch first, so returning from those keeps the place.
        if (!internalLaunch) privateUnlocked = false
        super.onPause()
    }

    // ---------- shell: header + search fixed on top, sections scroll, bottom nav floats ----------
    private fun buildShell() {
        rootFrame = FrameLayout(this).apply { background = pageBg(this@MainActivity) }
        val column = LinearLayout(this).apply { shellColumn = this
            orientation = LinearLayout.VERTICAL
            clipChildren = true; clipToPadding = true
        }
        // Fixed header block: solid page colour + shadow, clipped, OUTSIDE
        // the ScrollView, so scrolling content can never slide over, under
        // or push the logo/header around (the reported scroll glitch).
        val headerBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pageBg(this@MainActivity); elevation = dp(10f).toFloat()
            clipChildren = true; clipToPadding = true
            setPadding(dp(18f), dp(20f), dp(18f), dp(10f))
        }
        column.addView(headerBlock)
        // Header: bucket in solid corner square, EVP (white) Media (orange), search + three-dot corner buttons
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 16f, 70); elevation = dp(6f).toFloat()
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = FrameLayout.LayoutParams(dp(42f), dp(42f), Gravity.CENTER)
            })
            layoutParams = LinearLayout.LayoutParams(dp(56f), dp(56f))
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(this@MainActivity).apply {
                text = SpannableString("EVP Media").apply {
                    setSpan(ForegroundColorSpan(Prefs.accent(this@MainActivity)), 4, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                setTextColor(Prefs.fg(this@MainActivity)); textSize = 27f; typeface = Typeface.DEFAULT_BOLD
            })
            subtitle = TextView(this@MainActivity).apply {
                text = Prefs.t(this@MainActivity, "subtitle") + " · by Mohammad Arafat"
                setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12.5f
            }
            addView(subtitle)
        })
        header.addView(circleButton(R.drawable.ic_magnifying_glass, "Search") { toggleSearch() })
        header.addView(spacer(this, 8f))
        header.addView(circleButton(R.drawable.ic_dots_three_vertical, "More") { topMenu() })
        headerBlock.addView(header)

        // Search bar (corner shape) with orange sliders button (design picture)
        val searchRow = LinearLayout(this).apply { this@MainActivity.searchRow = this
            visibility = View.GONE // search bar appears only when search is tapped
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@MainActivity, 26f, 52)
            setPadding(dp(14f), dp(4f), dp(5f), dp(4f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16f) }
        }
        searchRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_magnifying_glass); setColorFilter(Prefs.subFg(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
        })
        searchBox = EditText(this).apply {
            hint = Prefs.t(this@MainActivity, "searchHint")
            setHintTextColor(Prefs.subFg(this@MainActivity)); setTextColor(Prefs.fg(this@MainActivity))
            textSize = 14.5f; background = null; maxLines = 1
            setPadding(dp(9f), dp(9f), dp(6f), dp(9f))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(t: android.text.Editable?) {
                    // Debounce: render once after typing pauses (280ms),
                    // not on every keystroke. Clearing applies instantly.
                    val q = t?.toString()?.trim()?.lowercase() ?: ""
                    searchDebounce?.let { handler.removeCallbacks(it) }
                    if (q.isEmpty()) {
                        if (q != query) { query = q; render(keepScroll = false) }
                    } else {
                        val r = Runnable {
                            if (q != query) { query = q; render(keepScroll = false) }
                        }
                        searchDebounce = r
                        handler.postDelayed(r, 280)
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        searchRow.addView(searchBox)
        searchRow.addView(FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 16f, 120)
            layoutParams = LinearLayout.LayoutParams(dp(52f), dp(36f))
            contentDescription = "Sort"
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_sliders_horizontal); setColorFilter(Prefs.icon(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(21f), dp(21f), Gravity.CENTER)
            })
            rubberDrag { sortDialog() }
        })
        headerBlock.addView(searchRow)

        pullSpin?.cancel(); pullSpin = null; pulling = false; pullReady = false
        pullRefreshing = false; pullOffset = 0f
        val scroll = object : ScrollView(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                if (handlePullIntercept(ev)) return true
                return super.onInterceptTouchEvent(ev)
            }
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                if (pulling) { handlePullTouch(ev); return true }
                return super.onTouchEvent(ev)
            }
        }.apply {
            mainScroll = this
            setOnScrollChangeListener { v, _, scrollY, _, _ ->
                val sv = v as ScrollView
                val child = sv.getChildAt(0)
                if (child != null && gridTotal > gridLimit &&
                    scrollY + sv.height >= child.height - dp(900f)) {
                    gridLimit += 36; render()
                }
            }
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER // no stretch/bounce of the page
            clipChildren = true; clipToPadding = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = true; clipToPadding = true
            setPadding(dp(18f), dp(6f), dp(18f), dp(18f))
        }
        scroll.addView(content)
        // Pull-to-refresh frame: scrolling content + floating reload pill
        val pullFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            clipChildren = true; clipToPadding = true
        }
        pullFrame.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        pullFrame.addView(buildPullPill(), FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10f) })
        column.addView(pullFrame)
        rootFrame.addView(column, FrameLayout.LayoutParams(-1, -1))
        refreshBottomNav()
        setContentView(rootFrame)
    }

    // ---------- pull-to-refresh: beautiful reload pill ----------
    /** Floating solid pill under the header: accent circle with a rotating
     *  reload icon + two lines of text. It springs in as you pull, turns
     *  accent-tinted with a haptic tick when ready, spins while reloading,
     *  then shows a check "Updated" and springs away. No blue, no gradient,
     *  no border — same settled charcoal/white design as the rest. */
    private fun buildPullPill(): LinearLayout {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = solidPopupBg(this@MainActivity, 30f)
            elevation = dp(16f).toFloat(); cardShadow(16f)
            setPadding(dp(8f), dp(8f), dp(18f), dp(8f))
            visibility = View.INVISIBLE; alpha = 0f
            translationY = -dp(84f).toFloat()
            contentDescription = Prefs.t(this@MainActivity, "pullRefresh")
        }
        pill.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Prefs.accent(this@MainActivity)) }
            layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f))
            pullIcon = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_arrows_clockwise)
                setColorFilter(Prefs.onAccent(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER)
            }
            addView(pullIcon)
        })
        pill.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(11f), 0, 0, 0)
            pullTitle = TextView(this@MainActivity).apply {
                text = Prefs.t(this@MainActivity, "pullRefresh")
                setTextColor(Prefs.fg(this@MainActivity)); textSize = 15f
                typeface = Typeface.DEFAULT_BOLD; includeFontPadding = false
            }
            pullSub = TextView(this@MainActivity).apply {
                text = Prefs.t(this@MainActivity, "refreshSub")
                setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12f
                includeFontPadding = false; setPadding(0, dp(2f), 0, 0)
            }
            addView(pullTitle); addView(pullSub)
        })
        pullPill = pill
        return pill
    }

    private fun pullEnabled() = permissionOverlay == null && !selecting &&
        !pullRefreshing && hasVideoPermission()

    /** Steal the gesture only for a clear downward pull from the very top,
     *  so normal scrolling, horizontal folder rows and card taps are
     *  untouched. Intercepting sends CANCEL to the card under the finger,
     *  so its squish springs back and no wrong video opens. */
    private fun handlePullIntercept(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pullDownX = ev.rawX; pullDownY = ev.rawY }
            MotionEvent.ACTION_MOVE -> {
                if (!pullEnabled()) return false
                val dy = ev.rawY - pullDownY
                val dx = ev.rawX - pullDownX
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                if ((mainScroll?.scrollY ?: 0) == 0 && dy > slop * 1.6f &&
                    dy > kotlin.math.abs(dx) * 1.3f) {
                    pulling = true
                    mainScroll?.parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    private fun handlePullTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (ev.rawY - pullDownY).coerceAtLeast(0f)
                // Rubber resistance: easy at first, firmer the further you pull
                val maxPull = dp(124f).toFloat()
                pullOffset = maxPull * (1f - kotlin.math.exp(-dy / dp(150f).toFloat()))
                applyPull(pullOffset)
            }
            MotionEvent.ACTION_UP -> {
                pulling = false
                if (pullOffset >= dp(72f)) startPullRefresh() else cancelPull()
            }
            MotionEvent.ACTION_CANCEL -> { pulling = false; cancelPull() }
        }
    }

    private fun applyPull(offset: Float) {
        val pill = pullPill ?: return
        val threshold = dp(72f).toFloat()
        val progress = (offset / threshold).coerceIn(0f, 1f)
        content.translationY = offset * 0.72f
        pill.visibility = View.VISIBLE
        pill.alpha = (0.25f + progress * 0.75f).coerceAtMost(1f)
        pill.translationY = -dp(84f) * (1f - progress) +
            ((offset - threshold).coerceAtLeast(0f) * 0.18f)
        val scale = 0.82f + progress * 0.18f
        pill.scaleX = scale; pill.scaleY = scale
        pullIcon?.rotation = progress * 270f
        val ready = offset >= threshold
        if (ready != pullReady) {
            pullReady = ready
            pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            pullTitle?.text = Prefs.t(this,
                if (ready) "releaseRefresh" else "pullRefresh")
            pill.background = if (ready) GradientDrawable().apply {
                cornerRadius = dp((30f * 0.45f * Prefs.cornerScale(this@MainActivity))
                    .coerceIn(1f, 26f)).toFloat()
                val a = Prefs.accent(this@MainActivity)
                setColor(Color.argb(if (Prefs.isDark(this@MainActivity)) 120 else 84,
                    Color.red(a), Color.green(a), Color.blue(a)))
            } else solidPopupBg(this, 30f)
        }
    }

    private fun cancelPull() {
        val pill = pullPill ?: return
        pullReady = false; pullOffset = 0f
        content.animate().translationY(0f).setDuration(340)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
        pill.animate().alpha(0f).translationY(-dp(84f).toFloat())
            .scaleX(0.82f).scaleY(0.82f).setDuration(300)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                pill.visibility = View.INVISIBLE
                pullIcon?.rotation = 0f
                pullTitle?.text = Prefs.t(this, "pullRefresh")
                pill.background = solidPopupBg(this, 30f)
            }.start()
    }

    private fun startPullRefresh() {
        val pill = pullPill ?: return
        pullRefreshing = true; pullReady = false
        pill.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        pullTitle?.text = Prefs.t(this, "refreshing")
        pill.background = solidPopupBg(this, 30f)
        pill.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
        content.animate().translationY(dp(64f).toFloat()).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        val icon = pullIcon
        if (icon != null) {
            pullSpin?.cancel()
            pullSpin = android.animation.ObjectAnimator.ofFloat(
                icon, "rotation", icon.rotation, icon.rotation + 360f).apply {
                duration = 780
                interpolator = android.view.animation.LinearInterpolator()
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
        }
        val startedAt = System.currentTimeMillis()
        loadVideos {
            // Keep the spin visible briefly so it reads as a real reload
            val wait = (680 - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0)
            handler.postDelayed({ finishPullRefresh() }, wait)
        }
    }

    private fun finishPullRefresh() {
        val pill = pullPill
        pullSpin?.cancel(); pullSpin = null
        if (pill == null || isFinishing || isDestroyed) { pullRefreshing = false; return }
        pullIcon?.apply {
            rotation = 0f; setImageResource(R.drawable.ic_check) }
        pullTitle?.text = Prefs.t(this, "updated")
        pullSub?.text = "${visibleVideos().size} videos · ${visibleVideos().map { it.folderKey.ifEmpty { it.folder } }.distinct().size} folders"
        pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        handler.postDelayed({
            if (isFinishing || isDestroyed) { pullRefreshing = false; return@postDelayed }
            content.animate().translationY(0f).setDuration(400)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.05f)).start()
            pill.animate().alpha(0f).translationY(-dp(84f).toFloat())
                .scaleX(0.9f).scaleY(0.9f).setDuration(340)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction {
                    pill.visibility = View.INVISIBLE
                    pullIcon?.setImageResource(R.drawable.ic_arrows_clockwise)
                    pullTitle?.text = Prefs.t(this, "pullRefresh")
                    pullSub?.text = Prefs.t(this, "refreshSub")
                    pullRefreshing = false; pullOffset = 0f
                }.start()
        }, 620)
    }

    /** Tab change always leaves Private/selection behind (no stale state). */
    private fun switchTab(index: Int) {
        val target = index.coerceIn(0, 2)
        val dir = when { target > tab -> 1; target < tab -> -1; else -> 0 }
        tab = target; openFolder = null; openFolderName = null; openSeries = null
        openPlaylist = false; openPrivate = false; privateUnlocked = false
        selecting = false; selectForPrivate = false; selectedUris.clear()
        if (query.isNotEmpty()) { query = ""; if (::searchBox.isInitialized) searchBox.setText("") }
        refreshBottomNav(); renderAnimated(dir)
    }

    private fun refreshBottomNav() {
        // Reuse the bar and animate the selected pill in place;
        // rebuilding it every tap killed any animation.
        bottomBar?.takeIf { it.parent === shellColumn }?.let { animateBottomNav(it, tab); return }
        val bar = bottomNav(this, tab) { index ->
            if (index == 3) {
                internalLaunch = true; startActivity(Intent(this, SettingsActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_right, R.anim.exit_left)
            } else switchTab(index)
        }
        bottomBar = bar
        // Reserved space below the scrolling content: the nav pill floats
        // visually but can never overlap folder/video cards.
        shellColumn.addView(bar, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(18f); rightMargin = dp(18f); topMargin = dp(6f); bottomMargin = dp(10f)
        })
    }

    private fun toggleSearch() {
        val row = searchRow ?: return
        searchVisible = !searchVisible
        if (searchVisible) {
            row.visibility = View.VISIBLE
            row.alpha = 0f; row.translationY = -dp(18f).toFloat(); row.scaleY = 0.7f
            row.animate().alpha(1f).translationY(0f).scaleY(1f).setDuration(300)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
            searchBox.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT)
        } else {
            row.animate().alpha(0f).translationY(-dp(14f).toFloat()).scaleY(0.75f)
                .setDuration(200).withEndAction { row.visibility = View.GONE }.start()
            if (query.isNotEmpty()) { query = ""; searchBox.setText(""); render(keepScroll = false) }
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(searchBox.windowToken, 0)
        }
    }

    private fun circleButton(icon: Int, desc: String, onClick: () -> Unit) = FrameLayout(this).apply {
        background = glassBg(this@MainActivity, 24f, 64); elevation = dp(5f).toFloat()
        layoutParams = LinearLayout.LayoutParams(dp(46f), dp(46f))
        contentDescription = desc
        addView(ImageView(this@MainActivity).apply {
            setImageResource(icon); setColorFilter(Prefs.icon(this@MainActivity))
            layoutParams = FrameLayout.LayoutParams(dp(21f), dp(21f), Gravity.CENTER)
        })
        rubberDrag(onClick = onClick)
    }

    // ---------- permission: iPhone-style dialog over home, first open once ----------
    private fun permission() =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasVideoPermission(): Boolean {
        if (checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED) return true
        // Android 14 partial access ("Select photos and videos")
        if (Build.VERSION.SDK_INT >= 34 &&
            checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED) return true
        return false
    }

    /** Every runtime permission the app needs, asked ONCE upfront on
     *  first open (not scattered later): videos for the library, and
     *  notifications so Background Play / Audio Only controls can show.
     *  Deleting a gallery video still needs Android's own one-tap
     *  system confirmation per delete — Android gives no way to
     *  pre-grant that, and EVP never asks for all-files access. */
    /** Full file access (All files access): asked ONCE upfront so
     *  delete/move/copy/new-folder work with ONE confirmation instead
     *  of Android asking again per file. Special access: granted on
     *  Android's own settings screen, not a runtime dialog. */
    private fun hasAllFilesAccess(): Boolean = false // MediaStore consent path

    private fun requestAllFilesAccessUpfront() { /* removed: Play Protect */ }

    private fun neededPermissions(): Array<String> {
        val list = mutableListOf(permission())
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= 28) list += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return list.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }

    private fun permissionPermanentlyDenied(): Boolean =
        !hasVideoPermission() &&
            Prefs.p(this).getBoolean("upfrontPermissionsAsked", false) &&
            !shouldShowRequestPermissionRationale(permission())

    private fun openAppSettings() {
        try {
            internalLaunch = true; startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")))
        } catch (e: Exception) { internalLaunch = false }
    }

    private fun requestUpfrontPermissions() {
        if (permissionPermanentlyDenied()) {
            // Asking again does nothing once permanently denied; the only
            // way back is Android's app Settings.
            dismissPermissionDialog(); render()
            Toast.makeText(this, "Video access is off for EVP Media. Turn it on in Settings, then come back.",
                Toast.LENGTH_LONG).show()
            openAppSettings(); return
        }
        val needed = neededPermissions()
        if (needed.isEmpty()) { dismissPermissionDialog(); loadVideos(); return }
        Prefs.p(this).edit().putBoolean("upfrontPermissionsAsked", true).apply()
        permissionRequestPending = true
        internalLaunch = true; requestPermissions(needed, 1)
    }

    private fun ensurePermission() {
        val firstOpen = !Prefs.p(this).getBoolean("permissionCardShown", false)
        if (firstOpen) { showPermissionDialog(); return }   // permission first, always
        if (hasVideoPermission()) {
            loadVideos()
            // Existing installs: ask the remaining upfront permissions
            // (notifications) once, here at launch, not mid-playback.
            if (!Prefs.p(this).getBoolean("upfrontPermissionsAsked", false) &&
                neededPermissions().isNotEmpty()) requestUpfrontPermissions()
            else requestAllFilesAccessUpfront()
        } else render()
        maybeDonation()
    }

    private fun showPermissionDialog() {
        if (permissionOverlay != null) return
        val overlay = FrameLayout(this).apply {
            tag = "blockingOverlay"
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = solidBg(this@MainActivity, 14f); elevation = dp(28f).toFloat()
            outlineAmbientShadowColor = Color.BLACK; outlineSpotShadowColor = Color.BLACK
            setPadding(dp(24f), dp(26f), dp(24f), dp(22f))
        }
        card.addView(FrameLayout(this).apply {
            background = solidBg(this@MainActivity, 12f, light = true); elevation = dp(10f).toFloat()
            outlineAmbientShadowColor = Color.BLACK; outlineSpotShadowColor = Color.BLACK
            layoutParams = LinearLayout.LayoutParams(dp(96f), dp(96f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = FrameLayout.LayoutParams(dp(76f), dp(76f), Gravity.CENTER)
            })
        })
        card.addView(TextView(this).apply {
            text = "“EVP Media” Needs Your Permission"
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 20f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, dp(16f), 0, dp(8f))
        })
        card.addView(TextView(this).apply {
            text = "Videos — to build your library and play every format.\n" +
                "Notifications — for Background Play controls.\n" +
                "Asked once, here. Files never leave your phone."
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 14.5f; gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        })
        card.addView(Button(this).apply {
            text = Prefs.t(this@MainActivity, "allow"); setTextColor(Prefs.inverse(this@MainActivity)); textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = cdp(12f).toFloat(); setColor(Prefs.fg(this@MainActivity)) }
            layoutParams = LinearLayout.LayoutParams(-1, dp(54f)).apply { topMargin = dp(20f) }
            stateListAnimator = null
            rubberDrag {
                requestUpfrontPermissions()
            }
        })
        card.addView(Button(this).apply {
            text = "Don't Allow"; setTextColor(Prefs.fg(this@MainActivity)); textSize = 15.5f
            background = solidBg(this@MainActivity, 12f, light = true)
            layoutParams = LinearLayout.LayoutParams(-1, dp(52f)).apply { topMargin = dp(10f) }
            stateListAnimator = null
            rubberDrag {
                dismissPermissionDialog()
                if (hasVideoPermission()) loadVideos() else render()
            }
        })
        overlay.addView(card, FrameLayout.LayoutParams(dp(364f).coerceAtMost(resources.displayMetrics.widthPixels - dp(32f)), -2, Gravity.CENTER))
        permissionOverlay = overlay
        rootFrame.addView(overlay)
    }

    private fun dismissPermissionDialog() {
        Prefs.p(this).edit().putBoolean("permissionCardShown", true).apply()
        permissionOverlay?.let { rootFrame.removeView(it) }
        permissionOverlay = null
        maybeDonation() // donation popup after permission, every launch
    }
    private fun maybeDonation() {
        if (!updateSettled) return // update popup first, donation after
        // Every cold launch only: returning from player/settings/PiP or a
        // recreated MainActivity in the same process must not show it again.
        // The shown-flag is set only when the dialog actually appears, so
        // a launch where it could not show retries on the next resume.
        if (donationShownThisProcess || donationPending) return
        if (!Prefs.p(this).getBoolean("donationPopup", true)) return
        donationPending = true
        handler.postDelayed({
            donationPending = false
            if (resumed && !isFinishing && !isDestroyed && permissionOverlay == null &&
                ::rootFrame.isInitialized) {
                donationShownThisProcess = true; donateDialog()
            }
        }, 650)
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        permissionRequestPending = false
        if (hasVideoPermission()) { dismissPermissionDialog(); loadVideos()
            requestAllFilesAccessUpfront() }
        else if (permissionPermanentlyDenied()) {
            dismissPermissionDialog(); render()
            Toast.makeText(this, "Video access is off for EVP Media. Turn it on in Settings, then come back.",
                Toast.LENGTH_LONG).show()
            openAppSettings()
        } else Toast.makeText(this, "Permission denied. Tap Allow, or Don't Allow and use Open instead.",
            Toast.LENGTH_LONG).show()
    }

    // ---------- gallery ----------
    private fun rescanFilesystem(then: () -> Unit) {
        // Real rescan: ask Android media scanner to re-index common
        // video folders, then re-query MediaStore (unlimited).
        val base = android.os.Environment.getExternalStorageDirectory()
        val dirs = listOf("Download","Downloads","DCIM","Movies","Pictures","Video","Videos")
            .map { java.io.File(base,it).absolutePath }.toTypedArray()
        var left=dirs.size; try { android.media.MediaScannerConnection.scanFile(this, dirs, null) { _,_ -> if(--left<=0) runOnUiThread { then() } } }
        catch(e:Exception){ then() }
    }
    private fun loadVideos(onDone: (() -> Unit)? = null) {
        if (onDone != null) { rescanFilesystem { loadVideosReal(onDone) }; return }
        loadVideosReal(null)
    }
    private fun loadVideosReal(onDone: (() -> Unit)? = null) {
        val firstLoad = !loaded
        if (firstLoad) runOnUiThread { showSkeleton() }
        val startedAt = System.currentTimeMillis()
        val generation = loadGeneration.incrementAndGet()
        try { pool.execute {
            val out = mutableListOf<VideoItem>()
            // Columns must exist on this Android version, or the whole query
            // throws and the gallery looks empty (RELATIVE_PATH/DURATION/WIDTH
            // only exist on API 29+).
            val cols = mutableListOf(
                MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= 29) {
                // BUCKET_DISPLAY_NAME / RELATIVE_PATH / DURATION / WIDTH /
                // HEIGHT only exist on API 29+; asking for them on 26-28
                // fails the whole query and the gallery looks empty.
                cols += MediaStore.Video.Media.BUCKET_DISPLAY_NAME
                cols += MediaStore.Video.Media.DURATION
                cols += MediaStore.Video.Media.RELATIVE_PATH
                cols += MediaStore.Video.Media.WIDTH
                cols += MediaStore.Video.Media.HEIGHT
                cols += "orientation" // rotation degrees (API 29+)
            } else {
                @Suppress("DEPRECATION") cols += MediaStore.Video.Media.DATA
            }
            try {
                contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    cols.toTypedArray(), null, null,
                    MediaStore.Video.Media.DATE_MODIFIED + " DESC")?.use { c ->
                    fun idx(name: String) = c.getColumnIndex(name)
                    val iId = idx(MediaStore.Video.Media._ID)
                    val iName = idx(MediaStore.Video.Media.DISPLAY_NAME)
                    val iBucket = if (Build.VERSION.SDK_INT >= 29)
                        idx(MediaStore.Video.Media.BUCKET_DISPLAY_NAME) else -1
                    @Suppress("DEPRECATION")
                    val iData = if (Build.VERSION.SDK_INT >= 29) -1
                        else idx(MediaStore.Video.Media.DATA)
                    val iSize = idx(MediaStore.Video.Media.SIZE)
                    val iDate = idx(MediaStore.Video.Media.DATE_MODIFIED)
                    val iDur = idx(MediaStore.Video.Media.DURATION)
                    val iRel = if (Build.VERSION.SDK_INT >= 29) idx(MediaStore.Video.Media.RELATIVE_PATH) else -1
                    val iW = if (Build.VERSION.SDK_INT >= 29) idx(MediaStore.Video.Media.WIDTH) else -1
                    val iH = if (Build.VERSION.SDK_INT >= 29) idx(MediaStore.Video.Media.HEIGHT) else -1
                    val iRot = if (Build.VERSION.SDK_INT >= 29) idx("orientation") else -1
                    while (c.moveToNext()) {
                        val id = c.getLong(iId)
                        val rel = if (iRel >= 0) c.getString(iRel) else null
                        val parentPath = (if (iData >= 0) c.getString(iData) else null)
                            ?.substringBeforeLast('/', "")?.ifEmpty { null }
                        // Display name is just the last folder; the key is
                        // the full path, so DCIM/Camera and Movies/Camera
                        // stay two folders instead of merging into one.
                        val folder = (if (iBucket >= 0) c.getString(iBucket) else null)
                            ?: rel?.trim('/')?.substringAfterLast('/')?.ifEmpty { null }
                            ?: parentPath?.substringAfterLast('/')?.ifEmpty { null }
                            ?: "Videos"
                        val folderKey = rel?.trim('/')?.ifEmpty { null }
                            ?: parentPath ?: folder
                        // MediaStore width/height are the STORED (pre-rotation)
                        // size: a vertical camera video is 1920x1080 + 90deg.
                        // Swap to the DISPLAY size here, once, so preview
                        // popup / cards / player all see the real shape.
                        var vw = if (iW >= 0) c.getInt(iW) else 0
                        var vh = if (iH >= 0) c.getInt(iH) else 0
                        val vrot = if (iRot >= 0) c.getInt(iRot) else 0
                        if (vrot == 90 || vrot == 270) { val t = vw; vw = vh; vh = t }
                        out += VideoItem(
                            Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString()),
                            c.getString(iName) ?: "Video", folder,
                            if (iDur >= 0) c.getLong(iDur) else 0, id,
                            if (iSize >= 0) c.getLong(iSize) else 0,
                            vw, vh,
                            dateModified = if (iDate >= 0) c.getLong(iDate) else 0,
                            folderKey = folderKey)
                    }
                }
            } catch (e: Exception) { }
            // iPhone / other formats Android sometimes does not index as
            // "video" (MOV, HEVC, M4V, MKV, TS...): also scan Files by
            // extension so they appear in the library and play (libVLC
            // decodes MOV/HEVC; hardware first, software fallback).
            try {
                val exts = listOf("mov", "m4v", "hevc", "h265", "mkv", "webm",
                    "avi", "ts", "m2ts", "3gp", "wmv", "flv", "mpg", "mpeg",
                    "vob", "ogv", "mp4")
                // Same MediaStore row = same _ID in Video and Files.
                // Dedupe by ID only: two different videos that share a
                // title+size are both real and must both appear.
                val seenIds = out.map { it.id }.toMutableSet()
                val sel = exts.joinToString(" OR ") {
                    "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?" }
                val args = exts.map { "%.$it" }.toTypedArray()
                val fcols = mutableListOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED)
                if (Build.VERSION.SDK_INT >= 29) {
                    fcols += MediaStore.Files.FileColumns.RELATIVE_PATH
                    fcols += "duration"; fcols += "width"; fcols += "height"
                } else {
                    @Suppress("DEPRECATION") fcols += MediaStore.Files.FileColumns.DATA
                }
                contentResolver.query(
                    MediaStore.Files.getContentUri("external"),
                    fcols.toTypedArray(), sel, args,
                    MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")?.use { c ->
                    fun idx(name: String) = c.getColumnIndex(name)
                    val iId = idx(MediaStore.Files.FileColumns._ID)
                    val iName = idx(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val iSize = idx(MediaStore.Files.FileColumns.SIZE)
                    val iDate = idx(MediaStore.Files.FileColumns.DATE_MODIFIED)
                    val iRel = if (Build.VERSION.SDK_INT >= 29)
                        idx(MediaStore.Files.FileColumns.RELATIVE_PATH) else -1
                    @Suppress("DEPRECATION")
                    val iData = if (Build.VERSION.SDK_INT >= 29) -1
                        else idx(MediaStore.Files.FileColumns.DATA)
                    val iDur = idx("duration"); val iW = idx("width"); val iH = idx("height")
                    while (c.moveToNext()) {
                        val name = c.getString(iName) ?: continue
                        val size = if (iSize >= 0) c.getLong(iSize) else 0
                        val fid = c.getLong(iId)
                        if (!seenIds.add(fid)) continue
                        val rel = if (iRel >= 0) c.getString(iRel) else null
                        val parentPath = (if (iData >= 0) c.getString(iData) else null)
                            ?.substringBeforeLast('/', "")?.ifEmpty { null }
                        val folder = rel?.trim('/')?.substringAfterLast('/')
                            ?.ifEmpty { null }
                            ?: parentPath?.substringAfterLast('/')?.ifEmpty { null }
                            ?: "Videos"
                        val folderKey = rel?.trim('/')?.ifEmpty { null }
                            ?: parentPath ?: folder
                        out += VideoItem(
                            Uri.withAppendedPath(
                                MediaStore.Files.getContentUri("external"), fid.toString()),
                            name, folder,
                            if (iDur >= 0) c.getLong(iDur) else 0, -fid, size,
                            if (iW >= 0) c.getInt(iW) else 0,
                            if (iH >= 0) c.getInt(iH) else 0,
                            dateModified = if (iDate >= 0) c.getLong(iDate) else 0,
                            folderKey = folderKey)
                    }
                }
                out.sortByDescending { it.dateModified }
            } catch (e: Exception) { }
            val deduped = out.distinctBy { it.uri.toString() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (generation != loadGeneration.get()) {
                    // A newer scan superseded this one; never let the
                    // stale result overwrite it.
                    onDone?.invoke(); return@runOnUiThread
                }
                val changed = deduped.map { it.id } != videos.map { it.id }
                videos = deduped; loaded = true
                val visible = visibleVideos()
                val folders = visible.map { it.folderKey.ifEmpty { it.folder } }.distinct().size
                subtitle.text = if (visible.isEmpty()) "Your videos. Beautifully played."
                    else "${visible.size} videos · $folders folders"
                if (!firstLoad && !changed && onDone == null) {
                    // Nothing changed: do NOT rebuild the list under the
                    // user's finger (that reset scroll and made the header
                    // area jump up/down while scrolling). A manual
                    // pull-to-refresh (onDone != null) always re-renders,
                    // so Continue Watching / counts visibly reload.
                } else if (firstLoad) {
                    // keep shimmer up briefly so it reads as loading, not a flash
                    val wait = (560 - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0)
                    val token = ++skeletonToken
                    handler.postDelayed({
                        if (token == skeletonToken) render()
                        onDone?.invoke()
                    }, wait)
                } else {
                    render() // Continue Watching changes even when library ids don't
                    onDone?.invoke()
                }
            }
        } } catch (e: java.util.concurrent.RejectedExecutionException) { onDone?.invoke() }
    }

    private fun sortLabel() = when (sortMode) {
        "date_asc" -> "Oldest"
        "name_asc" -> "Name A-Z"
        "name_desc" -> "Name Z-A"
        "size_desc" -> "Largest"
        "size_asc" -> "Smallest"
        "duration_desc" -> "Longest"
        "duration_asc" -> "Shortest"
        else -> "Newest"
    }

    /** Library sort (persisted). Unknown size/duration (0) always go last. */
    private fun sorted(items: List<VideoItem>): List<VideoItem> {
        val byName = compareBy<VideoItem> { it.title.lowercase() }.thenBy { it.id }
        return when (sortMode) {
            "date_asc" -> items.sortedWith(compareBy<VideoItem> { it.dateModified }.then(byName))
            "name_asc" -> items.sortedWith(byName)
            "name_desc" -> items.sortedWith(
                compareByDescending<VideoItem> { it.title.lowercase() }.thenBy { it.id })
            "size_desc" -> items.sortedWith(
                compareByDescending<VideoItem> { it.sizeBytes }.then(byName))
            "size_asc" -> items.sortedWith(compareBy<VideoItem> {
                if (it.sizeBytes <= 0) Long.MAX_VALUE else it.sizeBytes }.then(byName))
            "duration_desc" -> items.sortedWith(
                compareByDescending<VideoItem> { it.durationMs }.then(byName))
            "duration_asc" -> items.sortedWith(compareBy<VideoItem> {
                if (it.durationMs <= 0) Long.MAX_VALUE else it.durationMs }.then(byName))
            else -> items.sortedWith(
                compareByDescending<VideoItem> { it.dateModified }.then(byName))
        }
    }

    /** Folders list follows the same choice: by folder name, or by the
     *  newest/oldest video, total size, or total duration inside it. */
    private fun sortedFolders(
        folders: List<Map.Entry<String, List<VideoItem>>>
    ): List<Map.Entry<String, List<VideoItem>>> {
        val byName = compareBy<Map.Entry<String, List<VideoItem>>> { it.key.lowercase() }
        return when (sortMode) {
            "date_asc" -> folders.sortedWith(compareBy<Map.Entry<String, List<VideoItem>>> {
                it.value.minOfOrNull { v -> v.dateModified } ?: 0 }.then(byName))
            "name_asc" -> folders.sortedWith(byName)
            "name_desc" -> folders.sortedWith(
                compareByDescending<Map.Entry<String, List<VideoItem>>> { it.key.lowercase() })
            "size_desc" -> folders.sortedWith(compareByDescending<Map.Entry<String, List<VideoItem>>> {
                it.value.sumOf { v -> v.sizeBytes } }.then(byName))
            "size_asc" -> folders.sortedWith(compareBy<Map.Entry<String, List<VideoItem>>> {
                it.value.sumOf { v -> v.sizeBytes } }.then(byName))
            "duration_desc" -> folders.sortedWith(
                compareByDescending<Map.Entry<String, List<VideoItem>>> {
                    it.value.sumOf { v -> v.durationMs } }.then(byName))
            "duration_asc" -> folders.sortedWith(compareBy<Map.Entry<String, List<VideoItem>>> {
                it.value.sumOf { v -> v.durationMs } }.then(byName))
            else -> folders.sortedWith(compareByDescending<Map.Entry<String, List<VideoItem>>> {
                it.value.maxOfOrNull { v -> v.dateModified } ?: 0 }.then(byName))
        }
    }

    // ---------- rendering ----------
    /** Grid with a Show more button instead of silently hiding past 60. */
    private fun addPagedGrid(items: List<VideoItem>, key: String) {
        // Lazy load: only the first page of cards/thumbnails is built;
        // scrolling near the bottom grows the page automatically
        // (button kept as a fallback). Fewer views = faster open.
        if (key != gridLimitKey) { gridLimitKey = key; gridLimit = 36 }
        gridTotal = items.size
        content.addView(videoGrid(items.take(gridLimit)))
        if (items.size > gridLimit) {
            content.addView(noteText("Showing $gridLimit of ${items.size} videos"))
            content.addView(openFileButton().apply {
                text = "Show more videos"
                setOnClickListener(null)
                rubberDrag { gridLimit += 36; render() } })
        }
    }

    private fun render(keepScroll: Boolean = true, animateIn: Boolean = true) {
        if (!::content.isInitialized) return
        val savedScrollY = if (keepScroll) (mainScroll?.scrollY ?: 0) else 0
        // Locked private must never render its grid, whatever set the flags.
        if (openPrivate && !privateUnlocked) openPrivate = false
        // Private folder: block screenshots / recents preview while open
        if (openPrivate) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        content.removeAllViews()
        content.animate().cancel()
        if (keepScroll) {
            content.alpha = 1f
            // While pull-refresh holds the content down, a re-render must
            // not snap it back up — finishPullRefresh springs it home.
            if (!pullRefreshing) content.translationY = 0f
        }
        else if (animateIn) {
            content.alpha = 0.35f; content.translationY = dp(10f).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(240)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        } else {
            // renderAnimated drives the one transition; starting a
            // second fade here made tab switches look like a reload.
            content.alpha = 1f; content.translationX = 0f; content.translationY = 0f
        }
        if (savedScrollY > 0) mainScroll?.post { mainScroll?.scrollTo(0, savedScrollY) }
        if (selecting) content.addView(selectionBar())
        if (!hasVideoPermission() && Prefs.p(this).getBoolean("permissionCardShown", false)) {
            content.addView(permissionBanner())
        }
        val visible = visibleVideos()
        when {
            openPrivate -> {
                val items = privateItems()
                content.addView(backHeader("Private Folder", "Lock now") {
                    privateUnlocked = false; openPrivate = false; renderAnimated() })
                content.addView(noteText(
                    "These videos are moved inside EVP Media and deleted from your " +
                    "phone gallery — other gallery apps cannot see them."))
                if (legacyPrivateCount() > 0) {
                    content.addView(noteText(
                        "${legacyPrivateCount()} older private video(s) are still in your " +
                        "phone gallery. Hide them properly:"))
                    content.addView(openFileButton().apply {
                        text = "Hide from phone gallery"
                        setOnClickListener(null)
                        rubberDrag { hideVideosToPrivate(privateItems().filter { !isVaultItem(it) }) } })
                }
                // Add / remove, clear and in one place
                val actions = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f) } }
                fun actionBtn(label: String, primary: Boolean, run: () -> Unit) =
                    TextView(this).apply {
                        text = label; gravity = Gravity.CENTER; textSize = 14.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (primary) Prefs.inverse(this@MainActivity)
                                     else Prefs.fg(this@MainActivity))
                        background = GradientDrawable().apply {
                            cornerRadius = cdp(14f).toFloat()
                            setColor(if (primary) Prefs.fg(this@MainActivity)
                                     else if (Prefs.isDark(this@MainActivity)) Color.rgb(52, 52, 52)
                                     else Color.rgb(232, 232, 232)) }
                        setPadding(dp(10f), dp(13f), dp(10f), dp(13f))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (!primary) leftMargin = dp(10f) }
                        rubberDrag { run() } }
                actions.addView(actionBtn("＋ Add videos", true) {
                    menuOverlay(listOf(
                        R.drawable.ic_check to ("Choose from library" to {
                            selectForPrivate = true; selecting = true
                            selectedUris.clear(); openPrivate = false
                            tab = 1; refreshBottomNav(); render(keepScroll = false) }),
                        R.drawable.ic_folder to ("Pick files" to { pickPrivateFiles() })
                    ), solid = true, title = "Add to Private Folder") })
                actions.addView(actionBtn("Select / Remove", false) {
                    selecting = true; selectedUris.clear(); render() })
                content.addView(actions)
                if (items.isEmpty()) content.addView(emptyCard(
                    "No private videos yet. Tap Add videos, or use a video's ⋮ menu → Hide in Private Folder."))
                else addPagedGrid(items, "private")
                content.addView(openFileButton().apply {
                    text = "Change PIN"
                    setOnClickListener(null); rubberDrag { pinDialog(change = true) } })
                content.addView(openFileButton().apply {
                    text = if (totpConfigured())
                        "Authenticator Recovery · ON" else "Authenticator Recovery (Forgot PIN)"
                    setOnClickListener(null); rubberDrag { authenticatorDialog() } })
            }
            openPlaylist -> {
                val items = savedPlaylist()
                content.addView(backHeader("Playlist", "${items.size} videos") {
                    openPlaylist = false; renderAnimated() })
                if (items.isEmpty()) {
                    content.addView(emptyCard("Playlist is empty. In the player, tap ⋮ → Add to Playlist."))
                    content.addView(openFileButton())
                } else addPagedGrid(items, "playlist")
            }
            query.isNotEmpty() -> {
                val items = sorted(visible.filter {
                    it.title.lowercase().contains(query) || it.folder.lowercase().contains(query) })
                content.addView(sectionHeader(Prefs.t(this, "allVideos"), "${items.size} found · Clear") {
                    query = ""; searchBox.setText(""); render(keepScroll = false) })
                if (items.isEmpty()) content.addView(emptyCard("No videos found for “$query”."))
                else addPagedGrid(items, "search:$query:$sortMode")
            }
            openSeries != null -> {
                val group = seriesGroups(visible).firstOrNull { it.first == openSeries }
                val items = group?.second ?: emptyList()
                content.addView(backHeader(
                    group?.third ?: "Series", "${items.size} episodes") {
                    openSeries = null; renderAnimated() })
                if (items.isEmpty()) content.addView(emptyCard("No episodes found."))
                else addPagedGrid(items, "series:$openSeries")
            }
            openFolder != null -> {
                val items = sorted(visible.filter {
                    it.folderKey.ifEmpty { it.folder } == openFolder })
                content.addView(backHeader(
                    openFolderName ?: items.firstOrNull()?.folder ?: openFolder ?: "Folder",
                    "${items.size} videos") {
                    openFolder = null; openFolderName = null; renderAnimated() })
                if (items.isEmpty()) content.addView(emptyCard("No videos in this folder."))
                else addPagedGrid(items, "folder:$openFolder:$sortMode")
            }
            tab == 1 -> {   // Library (iPhone): All Videos grid
                content.addView(sectionHeader(Prefs.t(this, "allVideos"),
                    "Sort: ${sortLabel()}") { sortDialog() })
                if (visible.isEmpty()) content.addView(emptyCard(
                    "No videos found. Tap Open to pick a file."))
                else addPagedGrid(sorted(visible), "library:$sortMode")
            }
            tab == 2 -> {   // Folders (iPhone)
                content.addView(sectionHeader(Prefs.t(this, "folders"),
                    "Sort: ${sortLabel()}") { sortDialog() })
                val series = seriesGroups(visible)
                if (series.isNotEmpty()) {
                    content.addView(sectionHeader("Series", "${series.size} series") {})
                    content.addView(folderGrid(series.map { (key, eps, name) ->
                        Triple(name, "${eps.size} episodes", eps.firstOrNull()) to
                            { openSeries = key; renderAnimated() }
                    }))
                    content.addView(sectionHeader(Prefs.t(this, "folders"), "") {})
                }
                val folders = sortedFolders(visible
                    .groupBy { it.folderKey.ifEmpty { it.folder } }.entries
                    .map { java.util.AbstractMap.SimpleEntry(
                        it.value.first().folder, it.value) })
                if (folders.isEmpty()) content.addView(emptyCard(
                    "No folders yet. Allow video access, or tap Open to pick a file."))
                else content.addView(folderGrid(folders.map { (name, vids) ->
                    Triple(name, "${vids.size} videos", vids.firstOrNull()) to
                        { openFolder = vids.firstOrNull()?.folderKey?.ifEmpty { name } ?: name
                          openFolderName = name; renderAnimated() }
                }))
            }
            else -> renderHome()
        }
    }

    private fun renderHome() {
        val visible = visibleVideos()
        // Folders cards (Android picture)
        content.addView(sectionHeader(Prefs.t(this, "folders"), "View all ›") {
            switchTab(2) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val folders = visible.groupBy { it.folderKey.ifEmpty { it.folder } }
            .entries.sortedByDescending { it.value.size }
        row.addView(folderCard(R.drawable.ic_play, Color.rgb(38, 40, 46),
            Prefs.t(this, "allVideos"), "${visible.size} items") { switchTab(1) })
        if (folders.isEmpty()) {
            row.addView(folderCard(R.drawable.ic_download_simple, Color.rgb(52, 55, 62),
                "Downloads", "0 items") { pickFile() })
            row.addView(folderCard(R.drawable.ic_film_strip, Color.rgb(66, 69, 76),
                "Movies", "0 items") { pickFile() })
        } else {
            val colours = listOf(Color.rgb(52, 55, 62), Color.rgb(66, 69, 76),
                Color.rgb(45, 47, 53), Color.rgb(58, 61, 68))
            folders.take(6).forEachIndexed { i, (key, vids) ->
                val name = vids.first().folder
                row.addView(folderCard(
                    when {
                        name.contains("download", true) -> R.drawable.ic_download_simple
                        name.contains("movie", true) -> R.drawable.ic_film_strip
                        name.contains("camera", true) || name.contains("dcim", true) -> R.drawable.ic_video_camera
                        else -> R.drawable.ic_folder
                    }, colours[i % colours.size], name, "${vids.size} items") {
                    openFolder = key; openFolderName = name; renderAnimated() })
            }
        }
        row.addView(folderCard(R.drawable.ic_playlist, Color.rgb(45, 47, 53),
            "Playlist", "${savedPlaylist().size} videos") { openPlaylist = true; renderAnimated() })
        row.addView(folderCard(R.drawable.ic_lock, Color.rgb(38, 40, 46),
            "Private", if (privateItems().isEmpty()) "PIN locked" else "${privateItems().size} hidden") {
            openPrivateFolder() })
        content.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(row)
        })

        // Continue Watching (both pictures)
        content.addView(sectionHeader(Prefs.t(this, "continue"), "See all ›") {
            switchTab(1) })
        val cont = continueWatching()
        if (cont.isEmpty()) {
            content.addView(emptyCard("Videos you pause will appear here to continue watching."))
        } else {
            val (item, fraction, leftMs) = cont.first()
            content.addView(continueCard(item, fraction, leftMs))
        }

        // Recent Videos grid (Android picture) / All Videos (iPhone)
        content.addView(sectionHeader(Prefs.t(this, "recent"),
            "Sort: ${sortLabel()}") { sortDialog() })
        if (visible.isEmpty()) {
            content.addView(emptyCard("No videos found. Tap Open to pick a file."))
            content.addView(openFileButton())
        } else {
            content.addView(videoGrid(sorted(visible).take(12)))
        }
    }

    private fun continueWatching(): List<Triple<VideoItem, Float, Long>> {
        val prefs = Prefs.p(this)
        val out = mutableListOf<Pair<Long, Triple<VideoItem, Float, Long>>>()
        fun add(item: VideoItem, pos0: Long, dur0: Long, ts: Long) {
            var pos = pos0; var dur = dur0
            if (dur <= 0) dur = item.durationMs
            if (pos < 2000 || dur <= 0 || dur - pos < 2000) return
            out += ts to Triple(item, (pos.toFloat() / dur).coerceIn(0f, 1f), dur - pos)
        }
        visibleVideos().forEach { v ->
            var pos = prefs.getLong("pos_${v.uri.hashCode()}", 0)
            var dur = prefs.getLong("dur_${v.uri.hashCode()}", 0)
            var ts = prefs.getLong("ts_${v.uri.hashCode()}", 0)
            if (pos < 2000) {
                val tPos = prefs.getLong("pos_title_${v.title.hashCode()}", 0)
                if (tPos > pos) {
                    pos = tPos; dur = prefs.getLong("dur_title_${v.title.hashCode()}", 0)
                    ts = prefs.getLong("ts_title_${v.title.hashCode()}", 0)
                }
            }
            add(v, pos, dur, ts)
        }
        // Last played file picked via SAF/external app may not be in the
        // MediaStore library at all; its card must still appear.
        val lastUri = prefs.getString("last_uri", null)
        if (!lastUri.isNullOrBlank() && lastUri !in privateUris() && videos.none { it.uri.toString() == lastUri }) {
            val uri = Uri.parse(lastUri)
            val title = prefs.getString("last_title", null)?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment ?: "Video"
            val item = VideoItem(uri, title, "Continue",
                prefs.getLong("last_dur", 0), uri.hashCode().toLong())
            add(item, prefs.getLong("last_pos", 0), prefs.getLong("last_dur", 0),
                prefs.getLong("last_ts", 0))
        }
        return out.sortedByDescending { it.first }.map { it.second }
    }

    /** Folder/series/playlist header with a REAL visible back button.
     *  Before, only the small right-side count text was tappable and the
     *  "‹ Folder" title did nothing, so there was no way back on screen. */
    private fun backHeader(title: String, action: String, onBack: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(18f), 0, dp(12f))
        }
        row.addView(FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 22f, 90); cardShadow(8f)
            layoutParams = LinearLayout.LayoutParams(dp(44f), dp(44f))
            contentDescription = "Back"
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_caret_left)
                setColorFilter(Prefs.fg(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER)
            })
            rubberDrag { onBack() }
        })
        row.addView(TextView(this).apply {
            text = title; setTextColor(Prefs.fg(this@MainActivity)); textSize = 21f
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            rubberDrag { onBack() }
        })
        row.addView(TextView(this).apply {
            text = action; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8f), dp(4f), 0, dp(4f))
        })
        return row
    }

    private fun sectionHeader(title: String, action: String, onAction: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(22f), 0, dp(12f))
        }
        row.addView(TextView(this).apply {
            text = title; setTextColor(Prefs.fg(this@MainActivity)); textSize = 21f
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(TextView(this).apply {
            text = action; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8f), dp(4f), 0, dp(4f))
            rubberDrag(onClick = onAction)
        })
        return row
    }

    private fun folderCard(icon: Int, colour: Int, name: String, count: String,
                           onClick: () -> Unit): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(this@MainActivity, 20f, 54); cardShadow(14f)
            setPadding(dp(14f), dp(14f), dp(12f), dp(14f))
            layoutParams = LinearLayout.LayoutParams(dp(138f), -2).apply { rightMargin = dp(10f) }
        }
        card.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = cdp(8f).toFloat(); setColor(colour) }
            layoutParams = LinearLayout.LayoutParams(dp(46f), dp(46f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(icon); setColorFilter(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER)
            })
        })
        card.addView(TextView(this).apply {
            text = name; setTextColor(Prefs.fg(this@MainActivity)); textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(12f), 0, dp(2f))
        })
        card.addView(TextView(this).apply {
            text = count; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12.5f
        })
        card.rubberDrag(onClick = onClick)
        return card
    }

    private fun folderRow(name: String, vids: List<VideoItem>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@MainActivity, 20f, 54); cardShadow(12f)
            setPadding(dp(10f), dp(10f), dp(12f), dp(10f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) }
        }
        // Portrait folder thumbnail: a portrait video squeezed into the wide
        // 92x58 frame was centre-cropped top/bottom and looked misaligned.
        // Portrait first-video gets a portrait frame (same row, centred);
        // landscape keeps the wide frame. Camera portrait videos often
        // report stored 1920x1080 + rotation, so metadata alone lies --
        // the loaded thumbnail's real shape also resizes the frame.
        val first = vids.firstOrNull()
        var portrait = first != null && first.width > 0 && first.height > first.width
        fun thumbW() = if (portrait) {
            val a = if (first != null && first.width > 0)
                first.width.toFloat() / first.height else 9f / 16f
            (72f * a).coerceIn(40f, 58f)
        } else 92f
        fun thumbH() = if (portrait) 72f else 58f
        val thumbFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = cdp(10f).toFloat(); setColor(Color.rgb(28, 28, 28)) }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(thumbW()), dp(thumbH()))
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        thumbFrame.addView(thumb)
        if (first != null) loadThumb(thumb, first, 320, 320) { bmp ->
            val bmpPortrait = bmp.height > bmp.width
            if (bmpPortrait != portrait) {
                portrait = bmpPortrait
                thumbFrame.layoutParams =
                    LinearLayout.LayoutParams(dp(thumbW()), dp(thumbH()))
                thumbFrame.requestLayout()
            }
        }
        row.addView(thumbFrame)
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(13f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(this@MainActivity).apply {
                text = name; setTextColor(Prefs.fg(this@MainActivity)); textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(TextView(this@MainActivity).apply {
                text = "${vids.size} videos \u00b7 ${fmtTime(vids.sumOf { it.durationMs })} total"
                setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12.5f
                setPadding(0, dp(3f), 0, 0) })
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_caret_left); setColorFilter(Prefs.subFg(this@MainActivity))
            scaleX = -1f; layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
        })
        row.rubberDrag {
            openFolder = vids.firstOrNull()?.folderKey?.ifEmpty { name } ?: name
            openFolderName = name; renderAnimated() }
        return row
    }

    private fun continueCard(item: VideoItem, fraction: Float, leftMs: Long): FrameLayout {
        // Portrait Continue Watching: a portrait video in the wide full-bleed
        // card was centre-cropped (top/bottom cut off, misaligned). Portrait
        // now gets its own aligned layout: portrait thumbnail on the left at
        // its real shape, title / time left / progress on the right.
        // Landscape keeps the full-bleed card exactly as before.
        // Camera portrait videos often report stored 1920x1080 + rotation,
        // so metadata alone lies: the loaded thumbnail's real shape can
        // switch the card to the correct layout once.
        val phoneLandscape = resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        var portrait = item.width > 0 && item.height > item.width
        var aspect = if (item.width > 0 && item.height > 0)
            item.width.toFloat() / item.height else 9f / 16f
        var switched = false
        fun cardH() = when {
            portrait -> if (phoneLandscape) 210f else 196f
            phoneLandscape -> 250f
            else -> 178f
        }
        val card = FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 22f, 60); cardShadow(16f)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(cardH()))
        }
        fun playButton(sizeDp: Float, iconDp: Float) = FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 18f, 190); elevation = dp(8f).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER)
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_play); setColorFilter(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER)
            })
        }
        fun percentPill(onImage: Boolean) = TextView(this).apply {
            text = "${(fraction * 100).toInt()}%"
            setTextColor(if (onImage) Color.WHITE else Prefs.fg(this@MainActivity))
            textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            background = glassBg(this@MainActivity, 14f, 170)
            setPadding(dp(10f), dp(3f), dp(10f), dp(3f))
        }
        fun progressBar(onImage: Boolean) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = cdp(3f).toFloat()
                setColor(if (onImage) Color.argb(110, 255, 255, 255)
                    else if (Prefs.isDark(this@MainActivity))
                        Color.argb(70, 255, 255, 255) else Color.argb(55, 24, 24, 24)) }
            layoutParams = LinearLayout.LayoutParams(-1, dp(5f))
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    cornerRadius = cdp(3f).toFloat()
                    setColor(if (onImage) Color.WHITE else Prefs.fg(this@MainActivity)) }
                layoutParams = LinearLayout.LayoutParams(0, -1, fraction.coerceIn(0.01f, 1f))
            })
            addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, -1, (1f - fraction).coerceIn(0f, 0.99f))
            })
        }
        // Forward declaration via lateinit-style holder: builders need the
        // bitmap callback, which needs to rebuild the card.
        var onBitmap: (Bitmap) -> Unit = {}
        fun portraitInner(): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            val thumbW = (cardH() * aspect).coerceIn(96f, 132f)
            val thumbFrame = FrameLayout(this).apply {
                setBackgroundColor(Color.rgb(28, 28, 28))
                layoutParams = LinearLayout.LayoutParams(dp(thumbW), -1)
            }
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            thumbFrame.addView(thumb)
            thumbFrame.addView(playButton(52f, 24f))
            loadThumb(thumb, item, 480, 720, onBitmap)
            row.addView(thumbFrame)
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
                addView(percentPill(false).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2)
                        .apply { gravity = Gravity.END }
                })
                addView(View(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) })
                addView(TextView(this@MainActivity).apply {
                    text = item.title; setTextColor(Prefs.fg(this@MainActivity))
                    textSize = 17f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                addView(TextView(this@MainActivity).apply {
                    text = "${fmtTime(leftMs)} left \u00b7 ${item.folder}"
                    setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12.5f
                    setPadding(0, dp(3f), 0, dp(9f))
                })
                addView(progressBar(false))
            })
            return row
        }
        fun landscapeInner(): View {
            val inner = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(-1, -1) }
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.rgb(28, 28, 28))
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            // Square request: a rotated portrait thumbnail must arrive at
            // its real shape so the switch below can detect it, not
            // pre-cropped to the wide card shape.
            loadThumb(thumb, item, 720, 720, onBitmap)
            inner.addView(thumb)
            inner.addView(playButton(56f, 26f))
            inner.addView(percentPill(true).apply {
                layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
                    .apply { topMargin = dp(12f); rightMargin = dp(12f) }
            })
            val bottom = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(10f), dp(16f), dp(14f))
                layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
            }
            bottom.addView(TextView(this).apply {
                text = item.title; setTextColor(Color.WHITE); textSize = 17f
                typeface = Typeface.DEFAULT_BOLD; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setShadowLayer(8f, 0f, 2f, Color.argb(220, 0, 0, 0))
            })
            bottom.addView(TextView(this).apply {
                text = "${fmtTime(leftMs)} left \u00b7 ${item.folder}"
                setTextColor(Color.argb(220, 255, 255, 255)); textSize = 12.5f
                setShadowLayer(8f, 0f, 2f, Color.argb(220, 0, 0, 0))
                setPadding(0, dp(2f), 0, dp(9f))
            })
            bottom.addView(progressBar(true))
            inner.addView(bottom)
            return inner
        }
        fun buildInner(): View = if (portrait) portraitInner() else landscapeInner()
        onBitmap = { bmp ->
            val bmpPortrait = bmp.height > bmp.width
            if (!switched && bmpPortrait != portrait) {
                switched = true
                portrait = bmpPortrait
                aspect = bmp.width.toFloat() / bmp.height
                card.layoutParams = LinearLayout.LayoutParams(-1, dp(cardH()))
                card.removeAllViews()
                card.addView(buildInner())
                card.requestLayout()
            }
        }
        card.addView(buildInner())
        card.rubberDrag {
            val visible = visibleVideos()
            val idx = visible.indexOfFirst { it.uri == item.uri }
            // Item not in the visible library (picked/streamed file):
            // play exactly it, never the first library video.
            val queue = if (idx >= 0) visible else listOf(item)
            startPlayer(queue.map { it.uri }, if (idx >= 0) idx else 0,
                queue.map { it.title }, queue.map { it.width to it.height })
        }
        return card
    }

    private fun videoGrid(items: List<VideoItem>): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Responsive: columns follow real width (phone/tablet/foldable/
        // split-screen), not just portrait vs landscape.
        val widthDp = resources.configuration.screenWidthDp
        val cols = when { widthDp >= 900 -> 5; widthDp >= 600 -> 4
            widthDp >= 480 -> 3; else -> 2 }
        items.chunked(cols).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14f) }
            }
            pair.forEachIndexed { i, item ->
                row.addView(videoCard(item, items).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (i == 0) rightMargin = dp(7f) else leftMargin = dp(7f) }
                })
            }
            repeat(cols - pair.size) { row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }) }
            grid.addView(row)
        }
        return grid
    }

    private fun videoCard(item: VideoItem, queue: List<VideoItem>): LinearLayout {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 18f, 54).apply {
                setStroke(dp(1f).coerceAtLeast(1), if (Prefs.isDark(this@MainActivity)) Color.argb(70, 255, 255, 255) else Color.argb(55, 24, 24, 24)) } // library card border allowed
            cardShadow(13f)
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(28, 28, 28))
            layoutParams = FrameLayout.LayoutParams(-1, dp(104f))
        }
        loadThumb(thumb, item, 360, 220)
        frame.addView(thumb)
        val ext = item.title.substringAfterLast('.', "").uppercase()
        if (ext.length in 2..5) frame.addView(TextView(this).apply {
            text = ext; setTextColor(Color.WHITE); textSize = 10.5f; typeface = Typeface.DEFAULT_BOLD
            background = glassBg(this@MainActivity, 10f, 190)
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
                .apply { topMargin = dp(8f); leftMargin = dp(8f) }
        })
        if (selecting) {
            val isSel = item.uri.toString() in selectedUris
            frame.addView(FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = cdp(10f).toFloat()
                    setColor(if (isSel) Color.WHITE else Color.argb(120, 0, 0, 0)) }
                layoutParams = FrameLayout.LayoutParams(dp(30f), dp(30f), Gravity.TOP or Gravity.END)
                    .apply { topMargin = dp(8f); rightMargin = dp(8f) }
                if (isSel) addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_check); setColorFilter(Color.rgb(24, 24, 24))
                    layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER) })
            })
        }
        frame.addView(TextView(this).apply {
            text = fmtTime(item.durationMs); setTextColor(Color.WHITE); textSize = 11f
            background = glassBg(this@MainActivity, 10f, 180)
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
                .apply { rightMargin = dp(7f); bottomMargin = dp(7f) }
        })
        card.addView(frame)
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(8f), 0, 0)
            // Reserve exact height: cards never jump when text/thumb lands.
            layoutParams = LinearLayout.LayoutParams(-1, dp(34f))
        }
        titleRow.addView(TextView(this).apply {
            text = item.title; setTextColor(Prefs.fg(this@MainActivity)); textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (!selecting) titleRow.addView(FrameLayout(this).apply {
            // Small, tidy three-dot: tiny icon in a neat 26dp circle,
            // still an easy touch target.
            background = glassBg(this@MainActivity, 13f, 46)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
                leftMargin = dp(6f) }
            contentDescription = "Video options"
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_dots_three_vertical)
                setColorFilter(Prefs.subFg(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(13f), dp(13f), Gravity.CENTER)
            })
            rubberDrag { videoMenu(item, queue) }
        })
        card.addView(titleRow)
        card.addView(TextView(this).apply {
            val quality = when {
                item.height >= 2160 -> "4K"; item.height >= 1080 -> "1080p"
                item.height >= 720 -> "720p"; else -> null }
            val size = if (item.sizeBytes > 0) fmtSize(item.sizeBytes) else null
            text = listOfNotNull(item.folder, quality, size).joinToString(" · ")
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 11.5f
            setPadding(dp(2f), dp(1f), 0, 0); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        card.rubberDrag(
            onHold = { if (!selecting) showPreview(item) },
            onReleaseRaw = { _, _ -> closePreview(); true }
        ) {
            if (selecting) {
                val key = item.uri.toString()
                // Optimistic UI: selection state flips instantly on tap.
                if (key in selectedUris) selectedUris.remove(key) else selectedUris.add(key)
                render()
            } else startPlayer(queue.map { it.uri },
                queue.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0),
                queue.map { it.title }, queue.map { it.width to it.height })
        }
        return card
    }

    // ---------- Instagram-style long-press preview ----------
    private var previewOverlay: View? = null
    private var previewView: VideoView? = null
    private fun showPreview(item: VideoItem) {
        closePreview(instant = true)
        val overlay = FrameLayout(this).apply {
            tag = "previewOverlay"
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            isClickable = false
        }
        val dm = resources.displayMetrics
        // Popup shape = the video's own shape: vertical video gets a
        // tall popup, 1:1 square, 4:3 / 16:9 wide. Bounded so it is
        // never fullscreen. Corrected below by thumbnail/metadata if
        // the library size was stored pre-rotation.
        fun frameSize(ratio: Float): Pair<Int, Int> {
            var w = (dm.widthPixels * 0.88f).toInt()
            var h = (w / ratio).toInt()
            val maxH = (dm.heightPixels * 0.62f).toInt()
            if (h > maxH) { h = maxH; w = (h * ratio).toInt() }
            return w.coerceAtLeast(dp(160f)) to h.coerceAtLeast(dp(120f))
        }
        var ratio = if (item.width > 0 && item.height > 0)
            item.width.toFloat() / item.height else 16f / 9f
        var (w, h) = frameSize(ratio)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = solidPopupBg(this@MainActivity, 22f); elevation = dp(24f).toFloat()
            setPadding(dp(8f), dp(8f), dp(8f), dp(10f))
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cdp(16f).toFloat())
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(w, h)
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        fun applyRatio(r: Float) {
            if (r <= 0f || kotlin.math.abs(r - ratio) <= ratio * 0.02f) return
            ratio = r
            val (nw, nh) = frameSize(r)
            val ow = frame.width; val oh = frame.height
            if (ow <= 0 || oh <= 0 || (ow == nw && oh == nh)) {
                frame.layoutParams = LinearLayout.LayoutParams(nw, nh)
                frame.requestLayout(); return
            }
            // Glide to the video's real shape instead of jumping.
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener {
                    val f = it.animatedFraction
                    frame.layoutParams = LinearLayout.LayoutParams(
                        (ow + (nw - ow) * f).toInt(), (oh + (nh - oh) * f).toInt())
                    frame.requestLayout()
                }
                start()
            }
        }
        // Thumbnail bitmap is rotation-applied: its shape is the truth.
        loadThumb(thumb, item, 720, 720) { bmp ->
            if (bmp.height > 0) applyRatio(bmp.width.toFloat() / bmp.height)
        }
        // Metadata (width/height + rotation) as second opinion for
        // formats whose thumbnail is missing/odd.
        pool.execute {
            var mw = 0; var mh = 0; var mrot = 0
            try {
                val r = android.media.MediaMetadataRetriever()
                try {
                    if (item.uri.scheme == "file") r.setDataSource(item.uri.path)
                    else r.setDataSource(this@MainActivity, item.uri)
                    mw = r.extractMetadata(android.media.MediaMetadataRetriever
                        .METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    mh = r.extractMetadata(android.media.MediaMetadataRetriever
                        .METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    mrot = r.extractMetadata(android.media.MediaMetadataRetriever
                        .METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                } finally { try { r.release() } catch (e: Exception) {} }
            } catch (e: Exception) {}
            if (mrot == 90 || mrot == 270) { val t = mw; mw = mh; mh = t }
            if (mw > 0 && mh > 0) runOnUiThread {
                if (previewOverlay != null) applyRatio(mw.toFloat() / mh)
            }
        }
        frame.addView(thumb)
        val vv = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnPreparedListener { mp ->
                mp.isLooping = true
                try { mp.setVolume(0.7f, 0.7f) } catch (e: Exception) {}
                start()
            }
            setOnErrorListener { _, _, _ -> true } // keep thumbnail, never crash
        }
        previewView = vv
        frame.addView(vv)
        card.addView(frame)
        card.addView(TextView(this).apply {
            text = item.title; setTextColor(Prefs.fg(this@MainActivity)); textSize = 14f
            typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6f), dp(10f), dp(6f), 0)
        })
        card.addView(TextView(this).apply {
            text = listOfNotNull(item.folder, fmtTime(item.durationMs))
                .joinToString(" · ")
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12f
            setPadding(dp(6f), dp(2f), dp(6f), 0); maxLines = 1
        })
        overlay.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        previewOverlay = overlay
        rootFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        overlay.alpha = 0f
        card.alpha = 0f
        card.scaleX = 0.9f; card.scaleY = 0.9f
        card.translationY = dp(18f).toFloat()
        overlay.animate().alpha(1f).setDuration(200)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
        try { vv.setVideoURI(item.uri) } catch (e: Exception) {}
    }
    private fun closePreview(instant: Boolean = false) {
        val overlay = previewOverlay ?: return
        previewOverlay = null
        val vv = previewView; previewView = null
        if (instant) {
            try { vv?.stopPlayback() } catch (e: Exception) {}
            overlay.animate().cancel(); rootFrame.removeView(overlay); return
        }
        // Pause (keeps the last frame) instead of stopPlayback (black
        // flash), shrink + fade the card out with the dim, then remove.
        try { vv?.pause() } catch (e: Exception) {}
        val card = (overlay as? android.view.ViewGroup)?.getChildAt(0)
        overlay.animate().cancel()
        card?.animate()?.cancel()
        card?.animate()?.alpha(0f)?.scaleX(0.9f)?.scaleY(0.9f)
            ?.translationY(dp(14f).toFloat())?.setDuration(180)
            ?.setInterpolator(android.view.animation.AccelerateInterpolator())?.start()
        overlay.animate().alpha(0f).setDuration(190)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                try { vv?.stopPlayback() } catch (e: Exception) {}
                rootFrame.removeView(overlay)
            }.start()
    }

    private fun loadThumb(img: ImageView, item: VideoItem, w: Int, h: Int,
                          onLoaded: ((Bitmap) -> Unit)? = null) {
        img.tag = item.id
        val cacheKey = "${item.uri}|$w|$h|${item.dateModified}"
        thumbCache.get(cacheKey)?.let { cached ->
            img.alpha = 1f; img.setImageBitmap(cached); onLoaded?.invoke(cached); return
        }
        img.alpha = 0f
        // Lazy load: off-screen thumbnails wait until the card is near
        // the viewport instead of all loading at once on open.
        fun nearViewport(): Boolean {
            if (!img.isAttachedToWindow) return false
            val r = android.graphics.Rect()
            if (!img.getGlobalVisibleRect(r)) {
                val loc = IntArray(2); img.getLocationOnScreen(loc)
                val screenH = resources.displayMetrics.heightPixels
                return loc[1] in -dp(900f)..(screenH + dp(900f))
            }
            return true
        }
        var started = false
        fun startLoad() { if (started) return; started = true; pool.execute {
            val bmp: Bitmap? = try {
                if (item.uri.scheme == "file") {
                    val r = android.media.MediaMetadataRetriever()
                    val b = try {
                        r.setDataSource(item.uri.path)
                        r.getFrameAtTime(1_000_000,
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally { try { r.release() } catch (e: Exception) {} }
                    // Aspect-preserving: scaling straight to (w,h)
                    // stretched portrait frames into the wide box.
                    if (b != null && (b.width > w || b.height > h)) {
                        val sc = minOf(w.toFloat() / b.width, h.toFloat() / b.height)
                        Bitmap.createScaledBitmap(b,
                            (b.width * sc).toInt().coerceAtLeast(1),
                            (b.height * sc).toInt().coerceAtLeast(1), true)
                    } else b
                } else if (Build.VERSION.SDK_INT >= 29)
                    contentResolver.loadThumbnail(item.uri, Size(w, h), null)
                else @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(
                    contentResolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            } catch (e: Exception) { null }
            if (bmp != null) {
                thumbCache.put(cacheKey, bmp)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && img.tag == item.id) {
                        img.setImageBitmap(bmp); onLoaded?.invoke(bmp)
                        img.animate().alpha(1f).setDuration(180).start()
                    }
                }
            }
        } }
        img.post {
            if (nearViewport()) startLoad()
            else {
                val listener = object : android.view.ViewTreeObserver.OnScrollChangedListener {
                    override fun onScrollChanged() {
                        if (nearViewport()) {
                            img.viewTreeObserver.removeOnScrollChangedListener(this)
                            startLoad()
                        }
                    }
                }
                img.viewTreeObserver.addOnScrollChangedListener(listener)
                // Failsafe: never leave a thumbnail unloaded.
                handler.postDelayed({
                    img.viewTreeObserver.removeOnScrollChangedListener(listener)
                    if (img.tag == item.id && img.drawable == null) startLoad()
                }, 4000)
            }
        }
    }

    private fun emptyCard(text: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        background = glassBg(this@MainActivity, 22f, 50); elevation = dp(4f).toFloat()
        setPadding(dp(20f), dp(22f), dp(20f), dp(22f))
        layoutParams = LinearLayout.LayoutParams(-1, -2)
        addView(ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.ic_video_camera)
            setColorFilter(Prefs.icon(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f))
        })
        addView(TextView(this@MainActivity).apply {
            this.text = text; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13.5f
            gravity = Gravity.CENTER; setPadding(0, dp(10f), 0, 0)
        })
    }

    private fun noteText(text: String) = TextView(this).apply {
        this.text = text; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 12.5f
        gravity = Gravity.CENTER; setPadding(0, dp(4f), 0, dp(8f))
    }

    private fun permissionBanner(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = glassBg(this@MainActivity, 20f, 66); elevation = dp(5f).toFloat()
            setPadding(dp(14f), dp(12f), dp(12f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16f) }
        }
        row.addView(TextView(this).apply {
            text = "Video access is off. Allow it and every gallery video appears here automatically."
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(Button(this).apply {
            text = "Allow"; setTextColor(Prefs.inverse(this@MainActivity)); typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = cdp(10f).toFloat(); setColor(Prefs.fg(this@MainActivity)) }
            layoutParams = LinearLayout.LayoutParams(dp(86f), dp(42f)).apply { leftMargin = dp(10f) }
            stateListAnimator = null
            rubberDrag { requestUpfrontPermissions() }
        })
        return row
    }

    // ---------- menus / dialogs ----------
    private fun menuOverlay(rows: List<Pair<Int, Pair<String, () -> Unit>>>, solid: Boolean = false,
                            title: String? = null, topRight: Boolean = false,
                            danger: Pair<String, () -> Unit>? = null) {
        if (!::rootFrame.isInitialized) return
        if (rootFrame.findViewWithTag<View>("menuOverlay") != null) return
        val overlay = FrameLayout(this).apply {
            tag = "menuOverlay"
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (solid) solidPopupBg(this@MainActivity, 26f)
                else glassBg(this@MainActivity, 26f, 215)
            cardShadow(22f)
            setPadding(dp(14f), dp(14f), dp(14f), dp(8f)); isClickable = true
        }
        if (title != null) card.addView(popupTitle(this, title))
        val rowsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { (icon, labelAction) ->
            rowsCol.addView(popupRow(this, icon, labelAction.first, false) {
                rootFrame.removeView(overlay); labelAction.second()
            }.apply {
                if (solid) background = solidPopupBg(this@MainActivity, 14f, row = true)
            })
        }
        // Long menus (home three-dot) scroll inside the card instead of
        // running off the bottom of the screen.
        val maxRowsH = (resources.displayMetrics.heightPixels - dp(190f))
            .coerceIn(dp(200f), dp(560f))
        card.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(rowsCol)
            layoutParams = LinearLayout.LayoutParams(-1,
                maxRowsH.coerceAtMost(dp(56f) * rows.size + dp(8f)))
        })
        // Separate big red danger button (e.g. Delete with dustbin),
        // clearly apart from the normal options.
        if (danger != null) {
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = cdp(16f).toFloat()
                    setColor(Color.rgb(214, 40, 40)) }
                setPadding(dp(16f), dp(15f), dp(16f), dp(15f))
                layoutParams = LinearLayout.LayoutParams(-1, -2)
                    .apply { topMargin = dp(12f); bottomMargin = dp(6f) }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_trash)
                    setColorFilter(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
                })
                addView(TextView(this@MainActivity).apply {
                    text = danger.first; setTextColor(Color.WHITE)
                    textSize = 16.5f; typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10f), 0, 0, 0)
                })
                rubberDrag { rootFrame.removeView(overlay); danger.second() }
            })
        }
        val lp = if (topRight) FrameLayout.LayoutParams(dp(300f), -2, Gravity.TOP or Gravity.END)
            .apply { topMargin = dp(74f); rightMargin = dp(16f) }
            else FrameLayout.LayoutParams(dp(300f), -2, Gravity.CENTER)
        overlay.addView(card, lp)
        rootFrame.addView(overlay)
        // Animated: fade + waterdrop spring from the corner, rows cascade in
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.pivotX = dp(300f).toFloat(); card.pivotY = 0f
        card.scaleX = 0.25f; card.scaleY = 0.12f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(360)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
        for (i in 0 until rowsCol.childCount) {
            val row = rowsCol.getChildAt(i)
            row.alpha = 0f; row.translationY = dp(16f).toFloat()
            row.animate().alpha(1f).translationY(0f).setStartDelay((i * 45).toLong())
                .setDuration(260).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    private fun topMenu() = menuOverlay(listOf(
        R.drawable.ic_folder to (Prefs.t(this, "openFile") to { pickFile() }),
        R.drawable.ic_globe to ("Network Stream" to { networkStreamDialog() }),
        R.drawable.ic_lock to ("Private Folder" to { openPrivateFolder() }),
        R.drawable.ic_check to ("Select videos" to {
            selecting = true; selectedUris.clear(); render(keepScroll = false) }),
        R.drawable.ic_screencast to ("Cast to TV" to { castToTv() }),
        R.drawable.ic_sliders_horizontal to (Prefs.t(this, "sort") to { sortDialog() }),
        R.drawable.ic_arrows_clockwise to (Prefs.t(this, "refresh") to { loadVideos {} }), // unlimited refresh, no cooldown
        R.drawable.ic_palette to (Prefs.t(this, "appearance") to {
            internalLaunch = true; startActivity(Intent(this, SettingsActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_right, R.anim.exit_left) }),
        R.drawable.ic_translate to (Prefs.t(this, "language") to {
            internalLaunch = true; startActivity(Intent(this, SettingsActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_right, R.anim.exit_left) }),
        R.drawable.ic_heart to (Prefs.t(this, "donate") to { donateDialog() }),
        R.drawable.ic_gear to (Prefs.t(this, "settings") to {
            internalLaunch = true; startActivity(Intent(this, SettingsActivity::class.java))
                @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_right, R.anim.exit_left) }),
        R.drawable.ic_info to ("EVP Media · Version 0.04.1" to {
            Toast.makeText(this, "EVP Media — Every Video Player Media · v0.04.1", Toast.LENGTH_LONG).show() })
    ), solid = true, title = "EVP Media", topRight = true)

    private fun videoMenu(item: VideoItem, queue: List<VideoItem>) {
        // Only the important options, simple words anyone understands.
        // Delete is separate: big red dustbin button below the list.
        val priv = isPrivate(item)
        menuOverlay(listOf(
            R.drawable.ic_check to ("Select videos" to {
                selecting = true; selectForPrivate = false
                selectedUris.clear(); selectedUris.add(item.uri.toString())
                render() }),
            R.drawable.ic_folder to ("Move to another folder" to { folderPicker(item, move = true) }),
            R.drawable.ic_share to ("Copy to another folder" to { folderPicker(item, move = false) }),
            R.drawable.ic_share to (Prefs.t(this, "share") to { shareVideo(item) }),
            R.drawable.ic_lock to ((if (priv) "Remove from Private Folder"
                else "Hide in Private Folder") to {
                if (priv) removeVideosFromPrivate(listOf(item))
                else hideVideosToPrivate(listOf(item)) }),
            R.drawable.ic_info to (Prefs.t(this, "videoInfo") to { videoInfoDialog(item) })
        ), solid = true, title = item.title,
            danger = Prefs.t(this, "delete") to { deleteDialog(item) })
    }

    private fun addToPlaylist(item: VideoItem) {
        val prefs = Prefs.p(this)
        val line = "${item.uri}\t${item.title}"
        val existing = prefs.getString("playlist", "") ?: ""
        if (!existing.lines().contains(line))
            prefs.edit().putString("playlist",
                if (existing.isEmpty()) line else "$existing\n$line").apply()
        Toast.makeText(this, "Added to playlist", Toast.LENGTH_SHORT).show()
    }

    private fun shareVideo(item: VideoItem) {
        val shareUri = if (isVaultItem(item)) try {
            androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", java.io.File(item.uri.path ?: ""))
        } catch (e: Exception) { item.uri } else item.uri
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"; putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { internalLaunch = true; startActivity(Intent.createChooser(i, "Share video")) }
        catch (e: Exception) { internalLaunch = false
            Toast.makeText(this, "No app to share with", Toast.LENGTH_SHORT).show() }
    }

    private fun videoInfoDialog(item: VideoItem) {
        val lines = listOf(
            "Name: ${item.title}", "Folder: ${item.folder}",
            "Duration: ${fmtTime(item.durationMs)}",
            if (item.width > 0) "Resolution: ${item.width}×${item.height}" else "Resolution: —",
            if (item.sizeBytes > 0) "Size: ${fmtSize(item.sizeBytes)}" else "Size: —"
        )
        menuOverlay(lines.map { R.drawable.ic_info to (it to {}) },
            solid = true, title = Prefs.t(this, "videoInfo"))
    }

    private fun renameDialog(item: VideoItem) {
        if (rootFrame.findViewWithTag<View>("renameOverlay") != null) return
        val overlay = FrameLayout(this).apply {
            tag = "renameOverlay"
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = solidPopupBg(this@MainActivity, 26f)
            cardShadow(22f); setPadding(dp(18f), dp(16f), dp(18f), dp(14f)); isClickable = true
        }
        card.addView(popupTitle(this, Prefs.t(this, "rename")))
        val base = item.title.substringBeforeLast('.', item.title)
        val ext = item.title.substringAfterLast('.', "")
        val input = EditText(this).apply {
            setText(base); setSelection(base.length)
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 15f
            background = solidPopupBg(this@MainActivity, 14f, row = true)
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f)); maxLines = 1
        }
        card.addView(input)
        card.addView(popupRow(this, R.drawable.ic_check, Prefs.t(this, "rename"), false) {
            val newName = input.text.toString().trim()
            rootFrame.removeView(overlay)
            if (newName.isNotEmpty() && newName != base) renameVideo(item,
                if (ext.isNotEmpty()) "$newName.$ext" else newName)
        }.apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        overlay.addView(card, FrameLayout.LayoutParams(dp(320f), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.7f; card.scaleY = 0.7f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
        input.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private var pendingRename: Pair<VideoItem, String>? = null
    private var pendingDelete: VideoItem? = null

    private fun renameVideo(item: VideoItem, newName: String) {
        if (isVaultItem(item)) {
            savePrivateEntries(privateEntries().map {
                if (it.uri == item.uri.toString()) it.copy(title = newName) else it })
            Toast.makeText(this, "Renamed", Toast.LENGTH_SHORT).show(); render(); return
        }
        try {
            val values = android.content.ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, newName) }
            val n = contentResolver.update(item.uri, values, null, null)
            Toast.makeText(this, if (n > 0) "Renamed" else "Rename failed", Toast.LENGTH_SHORT).show()
            if (n > 0) loadVideos()
        } catch (e: android.app.RecoverableSecurityException) {
            pendingRename = item to newName
            try { internalLaunch = true; startIntentSenderForResult(e.userAction.actionIntent.intentSender, 5, null, 0, 0, 0) }
            catch (e2: Exception) { Toast.makeText(this, "Rename needs Android permission", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) {
            Toast.makeText(this, "Rename failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteDialog(item: VideoItem) = deleteDialog(listOf(item))

    private fun deleteDialog(items: List<VideoItem>) {
        // Delete tap goes STRAIGHT to this Delete/Cancel confirmation:
        // big red Phosphor Fill trash icon, red Delete, plain Cancel.
        if (rootFrame.findViewWithTag<View>("deleteOverlay") != null) return
        val what = if (items.size == 1) items[0].title else "${items.size} videos"
        val overlay = FrameLayout(this).apply {
            tag = "deleteOverlay"
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = solidPopupBg(this@MainActivity, 28f); cardShadow(22f)
            setPadding(dp(22f), dp(24f), dp(22f), dp(18f)); isClickable = true
        }
        card.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(36, 214, 40, 40)) }
            layoutParams = LinearLayout.LayoutParams(dp(84f), dp(84f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_trash) // Phosphor Fill (filled)
                setColorFilter(Color.rgb(214, 40, 40))
                layoutParams = FrameLayout.LayoutParams(dp(46f), dp(46f), Gravity.CENTER)
            })
        })
        card.addView(TextView(this).apply {
            text = "Delete from phone?"; gravity = Gravity.CENTER
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(16f), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = "$what\nThe file is removed from your phone, not just from EVP Media."
            gravity = Gravity.CENTER; setTextColor(Prefs.subFg(this@MainActivity))
            textSize = 13.5f; setPadding(0, dp(8f), 0, dp(18f))
        })
        fun confirmBtn(label: String, red: Boolean, run: () -> Unit) = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (red) Color.WHITE else Prefs.fg(this@MainActivity))
            background = GradientDrawable().apply {
                cornerRadius = cdp(16f).toFloat()
                setColor(if (red) Color.rgb(214, 40, 40)
                    else if (Prefs.isDark(this@MainActivity)) Color.rgb(52, 52, 52)
                    else Color.rgb(232, 232, 232)) }
            setPadding(dp(16f), dp(15f), dp(16f), dp(15f))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
                .apply { if (!red) topMargin = dp(10f) }
            rubberDrag { rootFrame.removeView(overlay); run() }
        }
        card.addView(confirmBtn(Prefs.t(this, "delete"), true) { deleteVideos(items) })
        card.addView(confirmBtn("Cancel", false) {})
        overlay.addView(card, FrameLayout.LayoutParams(dp(320f), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.7f; card.scaleY = 0.7f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(340)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
    }

    private var pendingDeleteItems: List<VideoItem> = emptyList()
    private var pendingDeleteQueue: MutableList<VideoItem> = mutableListOf()
    private var pendingDeleteDone: MutableList<VideoItem> = mutableListOf()
    private var pendingDeleteTotal = 0

    /** Delete TRULY from the phone. Gallery videos go through Android's
     *  own system permission dialog (createDeleteRequest on Android
     *  11+, per-file consent on Android 10) — only after the user taps
     *  Allow there is the file really gone. Vault files delete directly. */
    private fun deleteVideos(items: List<VideoItem>) {
        if (items.isEmpty()) return
        val vault = items.filter { isVaultItem(it) }
        val gallery = items.filter { !isVaultItem(it) && it.uri.authority == "media" }
        val other = items - vault.toSet() - gallery.toSet()
        val done = mutableListOf<VideoItem>()
        vault.forEach { item ->
            if (try { java.io.File(item.uri.path ?: "").delete() }
                catch (e: Exception) { false }) done += item
        }
        if (done.isNotEmpty()) savePrivateEntries(privateEntries().filter { e ->
            done.none { it.uri.toString() == e.uri } })
        other.forEach { item ->
            val ok = try {
                android.provider.DocumentsContract.deleteDocument(contentResolver, item.uri)
            } catch (e: Exception) {
                try { contentResolver.delete(item.uri, null, null) > 0 }
                catch (e2: Exception) { false }
            }
            if (ok) done += item
        }
        if (gallery.isEmpty()) { finishDelete(done, items.size); return }
        if (hasAllFilesAccess()) {
            // All files access: delete directly, no second Android prompt.
            gallery.forEach { item ->
                val path = realPathOf(item)
                val fileGone = path != null &&
                    try { java.io.File(path).delete() } catch (e: Exception) { false }
                val rowGone = try { contentResolver.delete(item.uri, null, null) > 0 }
                    catch (e: Exception) { false }
                if (fileGone || rowGone) done += item
            }
            finishDelete(done, items.size); return
        }
        when {
            Build.VERSION.SDK_INT >= 30 -> {
                pendingDeleteItems = gallery
                pendingDeleteDone = done; pendingDeleteTotal = items.size
                try {
                    val pi = MediaStore.createDeleteRequest(
                        contentResolver, gallery.map { it.uri })
                    internalLaunch = true; startIntentSenderForResult(pi.intentSender, 9, null, 0, 0, 0)
                } catch (e: Exception) {
                    Toast.makeText(this, "Delete needs Android permission",
                        Toast.LENGTH_LONG).show(); finishDelete(done, items.size)
                }
            }
            Build.VERSION.SDK_INT == 29 -> {
                pendingDeleteItems = gallery
                pendingDeleteDone = done; pendingDeleteTotal = items.size
                pendingDeleteQueue = gallery.toMutableList()
                deleteNext29()
            }
            else -> {
                gallery.forEach { item ->
                    if (try { contentResolver.delete(item.uri, null, null) > 0 }
                        catch (e: Exception) { false }) done += item
                }
                finishDelete(done, items.size)
            }
        }
    }

    private fun deleteNext29() {
        if (pendingDeleteQueue.isEmpty()) {
            finishDelete(pendingDeleteDone, pendingDeleteTotal); return
        }
        val next = pendingDeleteQueue.removeAt(0)
        try {
            if (contentResolver.delete(next.uri, null, null) > 0) pendingDeleteDone += next
            deleteNext29()
        } catch (e: android.app.RecoverableSecurityException) {
            pendingDeleteQueue.add(0, next)
            try { internalLaunch = true; startIntentSenderForResult(
                e.userAction.actionIntent.intentSender, 10, null, 0, 0, 0) }
            catch (e2: Exception) { pendingDeleteQueue.remove(next); deleteNext29() }
        } catch (e: Exception) { deleteNext29() }
    }

    private fun finishDelete(done: List<VideoItem>, total: Int) {
        selecting = false; selectedUris.clear()
        if (done.isNotEmpty()) {
            val gone = done.map { it.uri.toString() }.toSet()
            videos = videos.filter { it.uri.toString() !in gone }
        }
        when {
            done.size >= total && total > 0 -> Toast.makeText(this,
                if (total == 1) "Deleted from phone" else "$total videos deleted from phone",
                Toast.LENGTH_LONG).show()
            done.isNotEmpty() -> Toast.makeText(this,
                "${done.size} of $total deleted from phone", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(this,
                "Not deleted — permission was not given", Toast.LENGTH_LONG).show()
        }
        loadVideos(); render()
    }


    // ---------- file management: move / copy / new folder ----------
    private var pendingMove: Pair<VideoItem, String>? = null

    /** Relative folder (DCIM/Camera) for an item, from any stored form. */
    private fun relativeFolderOf(item: VideoItem): String {
        var k = item.folderKey.trim().trim('/')
        val root = android.os.Environment.getExternalStorageDirectory().absolutePath
        if (k.startsWith(root)) k = k.removePrefix(root).trim('/')
        if (k.startsWith("/")) k = k.substringAfterLast("/0/", k.trim('/'))
        return k.ifEmpty { "Movies" }
    }

    private fun knownFolders(): List<String> {
        val fromVideos = videos.map { relativeFolderOf(it) }
        val created = (Prefs.p(this).getString("createdFolders", "") ?: "")
            .lines().filter { it.isNotBlank() }
        return (created + fromVideos).distinct()
            .sortedBy { it.lowercase() }
    }

    private fun realPathOf(item: VideoItem): String? {
        if (item.uri.scheme == "file") return item.uri.path
        try {
            contentResolver.query(item.uri,
                arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { if (it.isNotBlank()) return it }
            }
        } catch (e: Exception) {}
        val rel = relativeFolderOf(item)
        val f = java.io.File(android.os.Environment.getExternalStorageDirectory(),
            "$rel/${item.title}")
        return if (f.exists()) f.absolutePath else null
    }

    private fun folderPicker(item: VideoItem, move: Boolean) {
        val rows = mutableListOf<Pair<Int, Pair<String, () -> Unit>>>()
        rows += R.drawable.ic_plus to ("Create new folder…" to {
            newFolderDialog(item, move) })
        knownFolders().forEach { rel ->
            rows += R.drawable.ic_folder to
                ("${rel.substringAfterLast('/')}  ·  $rel" to {
                    if (move) moveVideoTo(item, rel) else copyVideoTo(item, rel) })
        }
        menuOverlay(rows, solid = true,
            title = if (move) "Move to folder" else "Copy to folder")
    }

    private fun newFolderDialog(item: VideoItem?, move: Boolean) {
        if (rootFrame.findViewWithTag<View>("newFolderOverlay") != null) return
        val overlay = FrameLayout(this).apply {
            tag = "newFolderOverlay"
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = solidPopupBg(this@MainActivity, 26f)
            cardShadow(22f); setPadding(dp(18f), dp(16f), dp(18f), dp(14f)); isClickable = true
        }
        card.addView(popupTitle(this, "Create new folder"))
        val input = EditText(this).apply {
            hint = "Folder name"; setTextColor(Prefs.fg(this@MainActivity)); textSize = 15f
            background = solidPopupBg(this@MainActivity, 14f, row = true)
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f)); maxLines = 1
        }
        card.addView(input)
        card.addView(popupRow(this, R.drawable.ic_plus, "Create folder", false) {
            val name = input.text.toString().trim()
            rootFrame.removeView(overlay)
            if (name.isNotEmpty()) {
                val rel = createFolder(name)
                if (rel != null && item != null) {
                    if (move) moveVideoTo(item, rel) else copyVideoTo(item, rel)
                }
            }
        }.apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        overlay.addView(card, FrameLayout.LayoutParams(dp(320f), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.85f; card.scaleY = 0.85f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        input.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Create Movies/<name> on the phone. Returns its relative path. */
    private fun createFolder(name: String): String? {
        val clean = name.replace(Regex("[/\\\\:*?\"<>|]"), " ").trim()
        if (clean.isEmpty()) return null
        val rel = "Movies/$clean"
        val dir = java.io.File(
            android.os.Environment.getExternalStorageDirectory(), rel)
        val ok = dir.exists() || try { dir.mkdirs() } catch (e: Exception) { false }
        if (!ok) {
            Toast.makeText(this,
                "Could not create folder. Turn on All files access for EVP Media, then try again.",
                Toast.LENGTH_LONG).show()
            Prefs.p(this).edit().putBoolean("allFilesAsked", false).apply()
            requestAllFilesAccessUpfront()
            return null
        }
        val created = (Prefs.p(this).getString("createdFolders", "") ?: "")
            .lines().filter { it.isNotBlank() }.toMutableList()
        if (rel !in created) {
            created += rel
            Prefs.p(this).edit().putString("createdFolders",
                created.joinToString("\n")).apply()
        }
        Toast.makeText(this, "Folder created: $rel", Toast.LENGTH_SHORT).show()
        return rel
    }

    private fun uniqueNameIn(rel: String, title: String): String {
        val dir = java.io.File(
            android.os.Environment.getExternalStorageDirectory(), rel)
        if (!java.io.File(dir, title).exists()) return title
        val base = title.substringBeforeLast('.', title)
        val ext = title.substringAfterLast('.', "")
        var n = 1
        while (true) {
            val cand = if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext"
            if (!java.io.File(dir, cand).exists()) return cand
            n++
        }
    }

    private fun copyVideoTo(item: VideoItem, rel: String) {
        showPrivateProgress("Copying to $rel")
        pool.execute {
            val ok = copyIntoFolder(item, rel)
            runOnUiThread {
                dismissPrivateProgress()
                Toast.makeText(this, if (ok) "Copied to $rel"
                    else "Copy failed", Toast.LENGTH_LONG).show()
                if (ok) loadVideos()
            }
        }
    }

    /** Stream-copy into a gallery folder (works without all-files). */
    private fun copyIntoFolder(item: VideoItem, rel: String): Boolean {
        val ext = item.title.substringAfterLast('.', "").lowercase()
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext) ?: "video/*"
        val name = uniqueNameIn(rel, item.title)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, mime)
                    put(MediaStore.Video.Media.RELATIVE_PATH, rel)
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                val ok = try {
                    val inp = contentResolver.openInputStream(item.uri)
                        ?: throw Exception("no input")
                    val out = contentResolver.openOutputStream(uri)
                        ?: throw Exception("no output")
                    inp.use { i -> out.use { o -> i.copyTo(o, 256 * 1024) } }
                    true
                } catch (e: Exception) { false }
                if (!ok) {
                    try { contentResolver.delete(uri, null, null) } catch (e: Exception) {}
                    return false
                }
                val done = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0) }
                contentResolver.update(uri, done, null, null) > 0
            } else {
                val dir = java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), rel)
                    .apply { mkdirs() }
                val dest = java.io.File(dir, name)
                val inp = contentResolver.openInputStream(item.uri) ?: return false
                inp.use { i -> java.io.FileOutputStream(dest).use { o ->
                    i.copyTo(o, 256 * 1024) } }
                android.media.MediaScannerConnection.scanFile(
                    this, arrayOf(dest.absolutePath), arrayOf(mime), null)
                dest.exists() && dest.length() > 0
            }
        } catch (e: Exception) { false }
    }

    private fun moveVideoTo(item: VideoItem, rel: String, retry: Boolean = false) {
        if (relativeFolderOf(item) == rel && !isVaultItem(item)) {
            Toast.makeText(this, "Already in $rel", Toast.LENGTH_SHORT).show(); return
        }
        if (isVaultItem(item)) {
            // Moving out of Private = restore into the chosen folder.
            showPrivateProgress("Moving to $rel")
            pool.execute {
                val file = java.io.File(item.uri.path ?: "")
                val ok = file.exists() && restoreToGallery(
                    item.copy(folderKey = rel), file, 0, 1, 0, item.sizeBytes)
                if (ok) {
                    file.delete()
                    savePrivateEntries(privateEntries()
                        .filter { it.uri != item.uri.toString() })
                }
                runOnUiThread {
                    dismissPrivateProgress()
                    Toast.makeText(this, if (ok) "Moved to $rel" else "Move failed",
                        Toast.LENGTH_LONG).show()
                    loadVideos(); render()
                }
            }
            return
        }
        // Fast path with All files access: real file move, no prompt.
        if (hasAllFilesAccess()) {
            val path = realPathOf(item)
            if (path != null) {
                pool.execute {
                    val src = java.io.File(path)
                    val dir = java.io.File(
                        android.os.Environment.getExternalStorageDirectory(), rel)
                        .apply { mkdirs() }
                    val dest = java.io.File(dir, uniqueNameIn(rel, item.title))
                    var ok = try { src.renameTo(dest) } catch (e: Exception) { false }
                    if (!ok && src.exists()) {
                        ok = try {
                            src.inputStream().use { i ->
                                java.io.FileOutputStream(dest).use { o ->
                                    i.copyTo(o, 256 * 1024) } }
                            dest.length() == src.length() && src.delete()
                        } catch (e: Exception) { dest.delete(); false }
                    }
                    if (ok) {
                        try { contentResolver.delete(item.uri, null, null) }
                        catch (e: Exception) {}
                        android.media.MediaScannerConnection.scanFile(this,
                            arrayOf(dest.absolutePath), null, null)
                    }
                    runOnUiThread {
                        Toast.makeText(this, if (ok) "Moved to $rel" else "Move failed",
                            Toast.LENGTH_LONG).show()
                        loadVideos()
                    }
                }
                return
            }
        }
        // MediaStore move: change RELATIVE_PATH (Android may ask once).
        try {
            val values = android.content.ContentValues().apply {
                if (Build.VERSION.SDK_INT >= 29)
                    put(MediaStore.Video.Media.RELATIVE_PATH, rel)
            }
            val n = if (Build.VERSION.SDK_INT >= 29)
                contentResolver.update(item.uri, values, null, null) else 0
            if (n > 0) {
                Toast.makeText(this, "Moved to $rel", Toast.LENGTH_SHORT).show()
                loadVideos()
            } else copyThenDelete(item, rel)
        } catch (e: android.app.RecoverableSecurityException) {
            if (retry) { copyThenDelete(item, rel); return }
            pendingMove = item to rel
            try { internalLaunch = true; startIntentSenderForResult(
                e.userAction.actionIntent.intentSender, 11, null, 0, 0, 0) }
            catch (e2: Exception) { pendingMove = null; copyThenDelete(item, rel) }
        } catch (e: Exception) { copyThenDelete(item, rel) }
    }

    private fun copyThenDelete(item: VideoItem, rel: String) {
        showPrivateProgress("Moving to $rel")
        pool.execute {
            val copied = copyIntoFolder(item, rel)
            runOnUiThread {
                dismissPrivateProgress()
                if (copied) deleteVideos(listOf(item))
                else Toast.makeText(this, "Move failed", Toast.LENGTH_LONG).show()
                loadVideos()
            }
        }
    }

    /** Small solid sort popup: no gradient, no border; choice is persisted.
     *  Animated: dim fades in, card springs up, option rows cascade in;
     *  choosing (or tapping outside) springs it back out before the
     *  re-sorted list fades/slides in via render(). */
    private fun sortDialog() {
        if (rootFrame.findViewWithTag<View>("sortOverlay") != null) return
        lateinit var overlay: FrameLayout
        lateinit var card: LinearLayout
        var closing = false
        fun close(then: () -> Unit = {}) {
            if (closing) return; closing = true
            overlay.animate().alpha(0f).setDuration(180).start()
            card.animate().alpha(0f).scaleX(0.88f).scaleY(0.88f)
                .translationY(dp(22f).toFloat()).setDuration(190)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { rootFrame.removeView(overlay); then() }.start()
        }
        overlay = FrameLayout(this).apply {
            tag = "sortOverlay"
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { close() }
        }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = solidPopupBg(this@MainActivity, 26f); elevation = dp(14f).toFloat()
            setPadding(dp(14f), dp(14f), dp(14f), dp(8f)); isClickable = true
        }
        card.addView(popupTitle(this, "Sort videos"))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sortOptions.forEachIndexed { idx, (mode, label, icon) ->
            val row = popupRow(this, icon, label, mode == sortMode) {
                sortMode = mode
                Prefs.p(this@MainActivity).edit().putString("librarySort", mode).apply()
                close { render(keepScroll = false) }
            }.apply { background = solidPopupBg(this@MainActivity, 14f, row = true) }
            // rows cascade in one after another
            row.alpha = 0f; row.translationY = dp(16f).toFloat()
            row.animate().alpha(1f).translationY(0f)
                .setStartDelay((60 + idx * 38).toLong()).setDuration(240)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            rows.addView(row)
        }
        val maxRowsH = (resources.displayMetrics.heightPixels - dp(170f))
            .coerceIn(dp(180f), dp(448f))
        card.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; addView(rows)
            layoutParams = LinearLayout.LayoutParams(-1, maxRowsH.coerceAtMost(dp(390f)))
        })
        val cardW = dp(300f).coerceAtMost(resources.displayMetrics.widthPixels - dp(32f))
        overlay.addView(card, FrameLayout.LayoutParams(cardW, -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        // entrance: dim fades in, card springs up from slightly small/low
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(200).start()
        card.alpha = 0f; card.scaleX = 0.86f; card.scaleY = 0.86f
        card.translationY = dp(28f).toFloat()
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(340)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
    }

    private fun donateDialog() {
        if (rootFrame.findViewWithTag<View>("donateOverlay") != null) return
        val overlay = FrameLayout(this).apply {
            tag = "donateOverlay"
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = solidPopupBg(this@MainActivity, 26f)
            setPadding(dp(26f), dp(26f), dp(26f), dp(22f)); isClickable = true; elevation = dp(24f).toFloat()
        }
        // Gift image for the donation card (bucket stays the app logo)
        card.addView(FrameLayout(this).apply {
            background = solidPopupBg(this@MainActivity, 18f, row = true)
            layoutParams = LinearLayout.LayoutParams(dp(76f), dp(76f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_gift)
                setColorFilter(Prefs.accent(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER) })
        })
        card.addView(popupTitle(this, "Help publish EVP Media"))
        card.addView(TextView(this).apply {
            text = "EVP Media is free for everyone. Donations help publish it on the App Store (\$99/year) and Play Store (\$25).\n\n— Mohammad Arafat, creator"
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 14.5f; setLineSpacing(0f, 1.35f)
            setPadding(0, dp(4f), 0, dp(14f))
        })
        card.addView(popupRow(this, R.drawable.ic_heart, "Donate on Patreon", false) {
            rootFrame.removeView(overlay); openUrl("https://www.patreon.com/c/MohammadArafat") }
            .apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        card.addView(popupRow(this, R.drawable.ic_heart, "Donate with Crypto", false) {
            rootFrame.removeView(overlay); openUrl("https://nowpayments.io/donation/evpmedia") }
            .apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        card.addView(popupRow(this, R.drawable.ic_x, "Later", false) {
            rootFrame.removeView(overlay) }
            .apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        overlay.addView(card, FrameLayout.LayoutParams(dp(364f).coerceAtMost(resources.displayMetrics.widthPixels - dp(32f)), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
    }

    private fun openUrl(u: String) =
        try { internalLaunch = true; startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
        catch (e: Exception) { internalLaunch = false }

    // ---------- file picker / player ----------
    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            // MOV/HEVC files often report no/odd mime type on Android:
            // accept them too, libVLC plays them.
            type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "video/*", "video/quicktime", "video/x-m4v",
                "application/octet-stream"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        internalLaunch = true; startActivityForResult(i, 2)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 12) {
            loadVideos(); render()
        }
        if (req == 11) {
            val pm = pendingMove; pendingMove = null
            if (res == RESULT_OK && pm != null) moveVideoTo(pm.first, pm.second, retry = true)
            else if (pm != null) Toast.makeText(this, "Move cancelled",
                Toast.LENGTH_SHORT).show()
        }
        if (req == 5 && res == RESULT_OK) pendingRename?.let { (item, name) ->
            pendingRename = null; renameVideo(item, name) }
        if (req == 6 && res == RESULT_OK) pendingDelete?.let { item ->
            pendingDelete = null; deleteVideos(listOf(item)) }
        if (req == 9) {
            // Android's system delete permission was answered: verify the
            // files are really gone before saying "deleted".
            val gone = if (res == RESULT_OK) pendingDeleteItems.filter { item ->
                try { contentResolver.query(item.uri, arrayOf(MediaStore.Video.Media._ID),
                    null, null, null)?.use { !it.moveToFirst() } ?: true }
                catch (e: Exception) { true }
            } else emptyList()
            val total = pendingDeleteTotal
            val done = pendingDeleteDone + gone
            pendingDeleteItems = emptyList(); pendingDeleteDone = mutableListOf()
            finishDelete(done, total)
        }
        if (req == 10) {
            if (res == RESULT_OK && pendingDeleteQueue.isNotEmpty()) {
                val next = pendingDeleteQueue.removeAt(0)
                if (try { contentResolver.delete(next.uri, null, null) > 0 }
                    catch (e: Exception) { false }) pendingDeleteDone += next
            } else if (pendingDeleteQueue.isNotEmpty()) pendingDeleteQueue.removeAt(0)
            deleteNext29()
        }
        if (req == 7) {
            val all = pendingPrivateHide
            if (Build.VERSION.SDK_INT == 29 && pendingPrivateHideCurrent != null) {
                // Per-video consent on Android 10: continue with the rest.
                val refused = pendingPrivateHideRefused
                val current = pendingPrivateHideCurrent!!
                if (res != RESULT_OK) refused += current
                pendingPrivateHideCurrent = null
                val rest = pendingPrivateHideQueue
                pendingPrivateHideQueue = mutableListOf()
                if (rest.isEmpty()) finishPrivateHide(all, pendingPrivateHideOthers, refused)
                else {
                    // Re-run the delete step for the remaining videos.
                    val others = pendingPrivateHideOthers
                    val copiedAll = all
                    val remaining = rest
                    fun step() {
                        if (remaining.isEmpty()) {
                            finishPrivateHide(copiedAll, others, refused); return }
                        val next = remaining.removeAt(0)
                        try {
                            if (contentResolver.delete(next.item.uri, null, null) <= 0)
                                refused += next
                            step()
                        } catch (e: android.app.RecoverableSecurityException) {
                            pendingPrivateHide = copiedAll
                            pendingPrivateHideQueue = remaining
                            pendingPrivateHideRefused = refused
                            pendingPrivateHideCurrent = next
                            pendingPrivateHideOthers = others
                            try { internalLaunch = true; startIntentSenderForResult(
                                e.userAction.actionIntent.intentSender, 7, null, 0, 0, 0) }
                            catch (e2: Exception) { refused += next; step() }
                        } catch (e: Exception) { refused += next; step() }
                    }
                    step()
                }
            } else if (all.isNotEmpty()) {
                val galleryOnes = all.filter { it.item.uri.authority == "media" }
                val others = all - galleryOnes.toSet()
                finishPrivateHide(all, others,
                    if (res == RESULT_OK) emptyList() else galleryOnes)
            }
        }
        if (req == 8 && res == RESULT_OK && data != null) {
            val uris = mutableListOf<Uri>()
            data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris += cd.getItemAt(i).uri }
            data.data?.let { if (uris.isEmpty()) uris += it }
            addPickedToPrivate(uris)
        }
        if (req == 2 && res == RESULT_OK && data != null) {
            val uris = mutableListOf<Uri>()
            data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris += cd.getItemAt(i).uri }
            data.data?.let { if (uris.isEmpty()) uris += it }
            uris.forEach {
                try { contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                catch (e: Exception) {} }
            if (uris.isNotEmpty()) startPlayer(uris, 0, uris.map { it.lastPathSegment ?: "Video" })
        }
    }

    private fun startPlayer(uris: List<Uri>, index: Int, titles: List<String>,
                            sizes: List<Pair<Int, Int>> = emptyList()) {
        internalLaunch = true; startActivity(Intent(this, PlayerActivity::class.java).apply {
            // REORDER_TO_FRONT expands an existing PiP player instead of
            // stacking a second player under its stale floating window.
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putStringArrayListExtra("uris", ArrayList(uris.map { it.toString() }))
            putStringArrayListExtra("titles", ArrayList(titles))
            // Display size per video (rotation applied): the player seeds
            // its aspect from this even when metadata reading fails
            // (vertical MKV/reels), so they never zoom/shrink.
            putIntegerArrayListExtra("widths", ArrayList(sizes.map { it.first }))
            putIntegerArrayListExtra("heights", ArrayList(sizes.map { it.second }))
            putExtra("index", index)
        })
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.enter_right, R.anim.exit_left)
    }


    // ---------- private folder (PIN locked, truly hidden from gallery) ----------
    /**
     * Private videos are MOVED into the app's own internal storage
     * (filesDir/private_videos), which no gallery or other app can see,
     * and the original is deleted from MediaStore — so the video truly
     * disappears from the phone gallery, not just from EVP Media.
     * Removing a video copies it back to Movies/EVP Media in the gallery.
     * Entry line: uri \t title \t vaultFile \t duration \t size \t w \t h
     * (old entries have only uri \t title and still live in the gallery
     * until they are hidden again, which moves them into the vault).
     */
    private data class PrivateEntry(
        val uri: String, val title: String, val fileName: String = "",
        val durationMs: Long = 0, val sizeBytes: Long = 0,
        val width: Int = 0, val height: Int = 0,
        val originalFolder: String = "") // where it lived before hiding

    private fun vaultDir() = java.io.File(filesDir, "private_videos").apply { mkdirs() }
    private fun isVaultItem(item: VideoItem) =
        item.uri.scheme == "file" && (item.uri.path ?: "").startsWith(vaultDir().absolutePath)

    private fun privateEntries(): List<PrivateEntry> =
        (Prefs.p(this).getString("privateVideos", "") ?: "").lines()
            .filter { it.contains('\t') }
            .map { line ->
                val p = line.split('\t')
                PrivateEntry(p[0], p.getOrElse(1) { "Video" }, p.getOrElse(2) { "" },
                    p.getOrNull(3)?.toLongOrNull() ?: 0, p.getOrNull(4)?.toLongOrNull() ?: 0,
                    p.getOrNull(5)?.toIntOrNull() ?: 0, p.getOrNull(6)?.toIntOrNull() ?: 0,
                    p.getOrElse(7) { "" })
            }
    private fun savePrivateEntries(entries: List<PrivateEntry>) {
        Prefs.p(this).edit().putString("privateVideos", entries.joinToString("\n") {
            listOf(it.uri, it.title.replace('\t', ' ').replace('\n', ' '), it.fileName,
                it.durationMs, it.sizeBytes, it.width, it.height,
                it.originalFolder.replace('\t', ' ').replace('\n', ' '))
                .joinToString("\t")
        }).apply()
    }
    private fun privateUris(): Set<String> = privateEntries().map { it.uri }.toSet()
    private fun isPrivate(item: VideoItem) = item.uri.toString() in privateUris()
    private fun visibleVideos(): List<VideoItem> {
        val priv = privateUris()
        return if (priv.isEmpty()) videos else videos.filter { it.uri.toString() !in priv }
    }
    private fun privateItems(): List<VideoItem> {
        val byUri = videos.associateBy { it.uri.toString() }
        return privateEntries().mapNotNull { e ->
            if (e.fileName.isNotEmpty()) {
                val f = java.io.File(vaultDir(), e.fileName)
                if (!f.exists()) null else VideoItem(
                    Uri.fromFile(f), e.title, "Private · hidden from gallery",
                    e.durationMs, e.fileName.hashCode().toLong(), e.sizeBytes,
                    e.width, e.height, f.lastModified() / 1000,
                    folderKey = e.originalFolder)
            } else byUri[e.uri] ?: VideoItem(
                Uri.parse(e.uri), e.title, "Private · still in phone gallery",
                e.durationMs, e.uri.hashCode().toLong(), e.sizeBytes, e.width, e.height)
        }
    }
    private fun legacyPrivateCount() = privateEntries().count { it.fileName.isEmpty() }

    // ---- progress overlay for moving big video files ----
    private var privateProgressOverlay: FrameLayout? = null
    private var privateProgressText: TextView? = null
    private var privateProgressBar: ProgressBar? = null
    private fun showPrivateProgress(title: String) {
        dismissPrivateProgress()
        val overlay = FrameLayout(this).apply {
            tag = "blockingOverlay"
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1); isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = solidPopupBg(this@MainActivity, 26f); cardShadow(22f)
            setPadding(dp(24f), dp(22f), dp(24f), dp(20f)); isClickable = true
        }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_lock); setColorFilter(Prefs.icon(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f)) })
        card.addView(TextView(this).apply {
            text = title; setTextColor(Prefs.fg(this@MainActivity)); textSize = 17f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, dp(4f)) })
        privateProgressText = TextView(this).apply {
            text = "Please wait…"; setTextColor(Prefs.subFg(this@MainActivity))
            textSize = 13f; gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        card.addView(privateProgressText)
        privateProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; isIndeterminate = false
            progressTintList = android.content.res.ColorStateList.valueOf(Prefs.accent(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(-1, dp(6f)).apply { topMargin = dp(14f) } }
        card.addView(privateProgressBar)
        overlay.addView(card, FrameLayout.LayoutParams(
            dp(330f).coerceAtMost(resources.displayMetrics.widthPixels - dp(32f)), -2, Gravity.CENTER))
        rootFrame.addView(overlay); privateProgressOverlay = overlay
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.85f; card.scaleY = 0.85f
        card.animate().scaleX(1f).scaleY(1f).setDuration(300)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
    }
    private fun updatePrivateProgress(text: String, percent: Int) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            privateProgressText?.text = text
            privateProgressBar?.progress = percent.coerceIn(0, 100)
        }
    }
    private fun dismissPrivateProgress() {
        privateProgressOverlay?.let { rootFrame.removeView(it) }
        privateProgressOverlay = null; privateProgressText = null; privateProgressBar = null
    }

    private data class CopiedPrivate(val item: VideoItem, val file: java.io.File)

    /** Copy one video into the vault. Returns the vault file, or null. */
    private fun copyToVault(item: VideoItem, index: Int, total: Int,
                            doneBytes: Long, totalBytes: Long): java.io.File? {
        val ext = item.title.substringAfterLast('.', "mp4")
            .lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "mp4" }
        val name = "${java.util.UUID.randomUUID()}.$ext"
        val tmp = java.io.File(vaultDir(), ".tmp-$name")
        val dest = java.io.File(vaultDir(), name)
        return try {
            val input = contentResolver.openInputStream(item.uri) ?: return null
            var copied = 0L; var lastPct = -1
            input.use { inp ->
                java.io.FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); copied += n
                        if (totalBytes > 0) {
                            val pct = ((doneBytes + copied) * 100 / totalBytes).toInt()
                            if (pct != lastPct) { lastPct = pct
                                updatePrivateProgress(
                                    "Video ${index + 1} of $total · ${item.title}", pct) }
                        }
                    }
                    out.flush(); try { out.fd.sync() } catch (e: Exception) {}
                }
            }
            if (copied <= 0 || (item.sizeBytes > 0 && copied != item.sizeBytes) ||
                !tmp.renameTo(dest)) { tmp.delete(); dest.delete(); null }
            else dest
        } catch (e: Exception) { tmp.delete(); dest.delete(); null }
    }

    /**
     * Hide videos for real: copy into the vault, then delete the
     * originals from the phone gallery (Android asks the user once).
     * If the user refuses the delete, the copies are rolled back and
     * nothing is hidden — we never claim a video is hidden while the
     * gallery can still see it.
     */
    private var pendingPrivateHide: List<CopiedPrivate> = emptyList()
    private fun hideVideosToPrivate(items: List<VideoItem>) {
        val targets = items.filter { !isVaultItem(it) }
        if (targets.isEmpty()) {
            Toast.makeText(this, "Already hidden from the phone gallery", Toast.LENGTH_SHORT).show()
            return
        }
        showPrivateProgress("Hiding in Private Folder")
        pool.execute {
            val totalBytes = targets.sumOf { it.sizeBytes.coerceAtLeast(0) }
            var doneBytes = 0L
            val copied = mutableListOf<CopiedPrivate>()
            var failed = 0
            targets.forEachIndexed { i, item ->
                val f = copyToVault(item, i, targets.size, doneBytes, totalBytes)
                if (f == null) failed++ else copied += CopiedPrivate(item, f)
                doneBytes += item.sizeBytes.coerceAtLeast(0)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (copied.isEmpty()) {
                    dismissPrivateProgress()
                    Toast.makeText(this, "Could not hide the video. Nothing was changed.",
                        Toast.LENGTH_LONG).show(); render(); return@runOnUiThread
                }
                if (failed > 0) Toast.makeText(this,
                    "$failed video(s) could not be copied and stay in the gallery",
                    Toast.LENGTH_LONG).show()
                deleteOriginalsFromGallery(copied)
            }
        }
    }

    private fun deleteOriginalsFromGallery(copied: List<CopiedPrivate>) {
        val galleryOnes = copied.filter { it.item.uri.authority == "media" }
        val otherOnes = copied - galleryOnes.toSet()
        if (galleryOnes.isEmpty()) { finishPrivateHide(copied, otherOnes, emptyList()); return }
        when {
            Build.VERSION.SDK_INT >= 30 -> {
                // One Android confirmation for all of them together.
                pendingPrivateHide = copied
                try {
                    val pi = MediaStore.createDeleteRequest(
                        contentResolver, galleryOnes.map { it.item.uri })
                    internalLaunch = true; startIntentSenderForResult(pi.intentSender, 7, null, 0, 0, 0)
                } catch (e: Exception) { finishPrivateHide(copied, otherOnes, galleryOnes) }
            }
            Build.VERSION.SDK_INT == 29 -> {
                // Delete one by one; Android may ask per video.
                val remaining = galleryOnes.toMutableList()
                val refused = mutableListOf<CopiedPrivate>()
                fun step() {
                    if (remaining.isEmpty()) {
                        finishPrivateHide(copied, otherOnes, refused); return
                    }
                    val next = remaining.removeAt(0)
                    try {
                        if (contentResolver.delete(next.item.uri, null, null) <= 0) refused += next
                        step()
                    } catch (e: android.app.RecoverableSecurityException) {
                        pendingPrivateHide = copied
                        pendingPrivateHideQueue = remaining
                        pendingPrivateHideRefused = refused
                        pendingPrivateHideCurrent = next
                        pendingPrivateHideOthers = otherOnes
                        try { internalLaunch = true; startIntentSenderForResult(
                            e.userAction.actionIntent.intentSender, 7, null, 0, 0, 0) }
                        catch (e2: Exception) { refused += next; step() }
                    } catch (e: Exception) { refused += next; step() }
                }
                step()
            }
            else -> {
                val refused = galleryOnes.filter {
                    try { contentResolver.delete(it.item.uri, null, null) <= 0 }
                    catch (e: Exception) { true } }
                finishPrivateHide(copied, otherOnes, refused)
            }
        }
    }
    private var pendingPrivateHideQueue: MutableList<CopiedPrivate> = mutableListOf()
    private var pendingPrivateHideRefused: MutableList<CopiedPrivate> = mutableListOf()
    private var pendingPrivateHideCurrent: CopiedPrivate? = null
    private var pendingPrivateHideOthers: List<CopiedPrivate> = emptyList()

    /** [kept] = copied but original not in gallery (picked file);
     *  [refused] = user/Android would not delete the gallery original. */
    private fun finishPrivateHide(all: List<CopiedPrivate>,
                                  kept: List<CopiedPrivate>,
                                  refused: List<CopiedPrivate>) {
        dismissPrivateProgress()
        pendingPrivateHide = emptyList()
        val entries = privateEntries().toMutableList()
        var hidden = 0
        all.forEach { c ->
            if (c in refused) {
                c.file.delete() // roll back: gallery still shows it, so not private
            } else {
                entries.removeAll { it.uri == c.item.uri.toString() }
                entries += PrivateEntry(Uri.fromFile(c.file).toString(), c.item.title,
                    c.file.name, c.item.durationMs,
                    if (c.item.sizeBytes > 0) c.item.sizeBytes else c.file.length(),
                    c.item.width, c.item.height,
                    originalFolder = relativeFolderOf(c.item))
                hidden++
            }
        }
        savePrivateEntries(entries)
        when {
            hidden > 0 && refused.isEmpty() && kept.isEmpty() -> Toast.makeText(this,
                "Hidden — gone from your phone gallery", Toast.LENGTH_LONG).show()
            hidden > 0 && kept.isNotEmpty() -> Toast.makeText(this,
                "Saved in Private Folder. The picked file itself stays where it was.",
                Toast.LENGTH_LONG).show()
            hidden > 0 -> Toast.makeText(this,
                "$hidden hidden. ${refused.size} stayed in the gallery (delete was refused).",
                Toast.LENGTH_LONG).show()
            else -> Toast.makeText(this,
                "Not hidden — Android did not allow removing it from the gallery.",
                Toast.LENGTH_LONG).show()
        }
        selecting = false; selectedUris.clear()
        loadVideos(); render()
    }

    /** Remove videos from Private: vault files go back to the gallery. */
    private fun removeVideosFromPrivate(items: List<VideoItem>) {
        if (items.isEmpty()) return
        val vaultOnes = items.filter { isVaultItem(it) }
        val legacyOnes = items - vaultOnes.toSet()
        if (vaultOnes.isEmpty()) {
            val entries = privateEntries().toMutableList()
            entries.removeAll { e -> legacyOnes.any { it.uri.toString() == e.uri } }
            savePrivateEntries(entries)
            Toast.makeText(this, "Back in your library", Toast.LENGTH_SHORT).show()
            selecting = false; selectedUris.clear(); render(); return
        }
        showPrivateProgress("Moving back to gallery")
        pool.execute {
            val totalBytes = vaultOnes.sumOf { it.sizeBytes.coerceAtLeast(0) }
            var doneBytes = 0L; var restored = 0; var failed = 0
            val entries = privateEntries().toMutableList()
            entries.removeAll { e -> legacyOnes.any { it.uri.toString() == e.uri } }
            vaultOnes.forEachIndexed { i, item ->
                val file = java.io.File(item.uri.path ?: "")
                val ok = file.exists() && restoreToGallery(item, file, i, vaultOnes.size,
                    doneBytes, totalBytes)
                if (ok) {
                    file.delete()
                    entries.removeAll { it.uri == item.uri.toString() }
                    restored++
                } else failed++
                doneBytes += item.sizeBytes.coerceAtLeast(0)
            }
            savePrivateEntries(entries)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                dismissPrivateProgress()
                Toast.makeText(this, when {
                    failed == 0 -> "Back in your phone gallery, in its original folder"
                    restored > 0 -> "$restored back in gallery, $failed could not be moved"
                    else -> "Could not move back. Video stays safely in Private Folder."
                }, Toast.LENGTH_LONG).show()
                selecting = false; selectedUris.clear()
                loadVideos(); render()
            }
        }
    }

    /** Original folder if remembered and sane, else Movies/EVP Media. */
    private fun restoreFolderOf(item: VideoItem): String {
        val k = item.folderKey.trim().trim('/')
        return if (k.isNotEmpty() && !k.startsWith("/") && !k.contains("..") &&
            k != "Private") k else "Movies/EVP Media"
    }

    private fun restoreToGallery(item: VideoItem, file: java.io.File, index: Int,
                                 total: Int, doneBytes: Long, totalBytes: Long): Boolean {
        val ext = item.title.substringAfterLast('.', "").lowercase()
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext) ?: "video/*"
        fun copyInto(out: java.io.OutputStream): Boolean {
            var copied = 0L; var lastPct = -1
            file.inputStream().use { inp ->
                out.use { o ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); copied += n
                        if (totalBytes > 0) {
                            val pct = ((doneBytes + copied) * 100 / totalBytes).toInt()
                            if (pct != lastPct) { lastPct = pct
                                updatePrivateProgress(
                                    "Video ${index + 1} of $total · ${item.title}", pct) }
                        }
                    }
                    o.flush()
                }
            }
            return copied == file.length() && copied > 0
        }
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, item.title)
                    put(MediaStore.Video.Media.MIME_TYPE, mime)
                    put(MediaStore.Video.Media.RELATIVE_PATH, restoreFolderOf(item))
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                val ok = try {
                    val out = contentResolver.openOutputStream(uri) ?: throw Exception("no stream")
                    copyInto(out)
                } catch (e: Exception) { false }
                if (!ok) { try { contentResolver.delete(uri, null, null) } catch (e: Exception) {}
                    return false }
                val done = android.content.ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0) }
                contentResolver.update(uri, done, null, null) > 0
            } else {
                @Suppress("DEPRECATION")
                val dir = java.io.File(
                    android.os.Environment.getExternalStorageDirectory(),
                    restoreFolderOf(item)).apply { mkdirs() }
                var dest = java.io.File(dir, item.title)
                var n = 1
                while (dest.exists()) {
                    val base = item.title.substringBeforeLast('.', item.title)
                    val e = item.title.substringAfterLast('.', "")
                    dest = java.io.File(dir, if (e.isEmpty()) "$base ($n)" else "$base ($n).$e")
                    n++
                }
                val ok = copyInto(java.io.FileOutputStream(dest))
                if (ok) android.media.MediaScannerConnection.scanFile(
                    this, arrayOf(dest.absolutePath), arrayOf(mime), null)
                else dest.delete()
                ok
            }
        } catch (e: Exception) { false }
    }

    /** Add picked files straight into the vault (private screen). */
    private fun pickPrivateFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            // MOV/HEVC files often report no/odd mime type on Android:
            // accept them too, libVLC plays them.
            type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "video/*", "video/quicktime", "video/x-m4v",
                "application/octet-stream"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        internalLaunch = true; startActivityForResult(i, 8)
    }
    private fun addPickedToPrivate(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val items = uris.map { uri ->
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "Video"
            var size = 0L
            try {
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (ni >= 0) c.getString(ni)?.let { name = it }
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            } catch (e: Exception) {}
            var dur = 0L; var w = 0; var h = 0
            val r = android.media.MediaMetadataRetriever()
            try {
                contentResolver.openFileDescriptor(uri, "r")?.use { r.setDataSource(it.fileDescriptor) }
                dur = r.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                w = r.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = r.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            } catch (e: Exception) {
            } finally { try { r.release() } catch (e: Exception) {} }
            VideoItem(uri, name, "Private", dur, uri.hashCode().toLong(), size, w, h)
        }
        hideVideosToPrivate(items)
    }

    private fun pinHash(pin: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("evp-private:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }
    private fun openPrivateFolder() {
        if (privateUnlocked) { openPrivate = true; renderAnimated() }
        else pinDialog(change = false)
    }

    // ---------- Google Authenticator recovery (forgot PIN) ----------
    /**
     * Optional TOTP recovery: the user adds EVP Media to Google
     * Authenticator (setup key shown once, confirmed with a code from
     * the app before anything is saved). Forgot PIN -> enter the
     * 6-digit Authenticator code -> choose a new PIN. The secret is
     * stored encrypted with an Android Keystore key, never in plain
     * text; a used code cannot be replayed, and repeated wrong codes
     * lock recovery for a minute.
     */
    private fun totpConfigured() =
        Prefs.p(this).getString("privateTotpSecret", null) != null

    private fun base32Encode(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(alphabet[(buffer shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(alphabet[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }
    private fun base32Decode(s: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = mutableListOf<Byte>()
        var buffer = 0; var bits = 0
        for (ch in s.uppercase().filter { it in alphabet }) {
            buffer = (buffer shl 5) or alphabet.indexOf(ch); bits += 5
            if (bits >= 8) { out += ((buffer shr (bits - 8)) and 0xFF).toByte(); bits -= 8 }
        }
        return out.toByteArray()
    }
    private fun totpCode(secret: ByteArray, counter: Long): String {
        val msg = ByteArray(8)
        var c = counter
        for (i in 7 downTo 0) { msg[i] = (c and 0xFF).toByte(); c = c shr 8 }
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(msg)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return "%06d".format(binary % 1_000_000)
    }
    /** Returns the matched time-step, or -1. Window ±1 step (clock drift). */
    private fun verifyTotp(secretBase32: String, code: String): Long {
        val secret = try { base32Decode(secretBase32) } catch (e: Exception) { return -1 }
        if (secret.isEmpty() || code.length != 6 || code.any { !it.isDigit() }) return -1
        val step = System.currentTimeMillis() / 30_000
        for (d in -1L..1L) {
            val expected = totpCode(secret, step + d)
            if (java.security.MessageDigest.isEqual(
                    expected.toByteArray(), code.toByteArray())) return step + d
        }
        return -1
    }
    private fun totpKey(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("evp_private_totp", null) as? java.security.KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder(
            "evp_private_totp",
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gen.generateKey()
    }
    private fun saveTotpSecret(secretBase32: String) {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, totpKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(secretBase32.toByteArray())
        val b64 = android.util.Base64.NO_WRAP
        Prefs.p(this).edit()
            .putString("privateTotpSecret",
                android.util.Base64.encodeToString(iv, b64) + ":" +
                    android.util.Base64.encodeToString(enc, b64))
            .remove("privateTotpLastStep").apply()
    }
    private fun loadTotpSecret(): String? = try {
        val stored = Prefs.p(this).getString("privateTotpSecret", null) ?: return null
        val (ivB64, encB64) = stored.split(":", limit = 2)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, totpKey(),
            javax.crypto.spec.GCMParameterSpec(
                128, android.util.Base64.decode(ivB64, android.util.Base64.NO_WRAP)))
        String(cipher.doFinal(
            android.util.Base64.decode(encB64, android.util.Base64.NO_WRAP)))
    } catch (e: Exception) { null }

    private fun authenticatorDialog() {
        if (totpConfigured()) {
            menuOverlay(listOf(
                R.drawable.ic_check to ("Authenticator is ON — Forgot PIN uses its code" to {}),
                R.drawable.ic_arrows_clockwise to ("Replace Authenticator setup" to {
                    setupAuthenticator() }),
                R.drawable.ic_x to ("Turn off Authenticator recovery" to {
                    Prefs.p(this).edit().remove("privateTotpSecret")
                        .remove("privateTotpLastStep").apply()
                    Toast.makeText(this, "Authenticator recovery turned off",
                        Toast.LENGTH_SHORT).show() })
            ), solid = true, title = "Authenticator Recovery")
        } else setupAuthenticator()
    }

    private fun setupAuthenticator() {
        if (rootFrame.findViewWithTag<View>("authOverlay") != null) return
        val secretBytes = ByteArray(20)
        java.security.SecureRandom().nextBytes(secretBytes)
        val secret = base32Encode(secretBytes)
        val grouped = secret.chunked(4).joinToString(" ")
        val uri = "otpauth://totp/EVP%20Media:Private%20Folder?secret=$secret" +
            "&issuer=EVP%20Media&algorithm=SHA1&digits=6&period=30"
        val overlay = FrameLayout(this).apply {
            tag = "authOverlay"
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = solidPopupBg(this@MainActivity, 30f); cardShadow(26f)
            setPadding(dp(24f), dp(24f), dp(24f), dp(18f)); isClickable = true
        }
        card.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (Prefs.isDark(this@MainActivity)) Color.rgb(52, 52, 52)
                         else Color.rgb(232, 232, 232)) }
            layoutParams = LinearLayout.LayoutParams(dp(68f), dp(68f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_lock)
                setColorFilter(Prefs.icon(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(32f), dp(32f), Gravity.CENTER) })
        })
        card.addView(TextView(this).apply {
            text = "Google Authenticator"
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 20f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, dp(12f), 0, dp(6f)) })
        card.addView(TextView(this).apply {
            text = "In Google Authenticator tap + → Enter a setup key.\n" +
                "Account: EVP Media · Key: the code below · Time based.\n" +
                "Then type the 6-digit code from the app here."
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13f
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(14f)) })
        card.addView(TextView(this).apply {
            text = grouped; gravity = Gravity.CENTER
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 17f
            typeface = Typeface.MONOSPACE
            background = solidPopupBg(this@MainActivity, 16f, row = true)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            layoutParams = LinearLayout.LayoutParams(-1, -2) })
        fun copyBtn(label: String, value: String) = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Prefs.fg(this@MainActivity))
            background = solidPopupBg(this@MainActivity, 13f, row = true)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                topMargin = dp(10f); if (label.startsWith("Copy link")) leftMargin = dp(10f) }
            rubberDrag {
                val cm = getSystemService(CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("EVP Media", value))
                Toast.makeText(this@MainActivity, "Copied", Toast.LENGTH_SHORT).show() }
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(copyBtn("Copy setup key", secret))
            addView(copyBtn("Copy link", uri)) })
        val input = EditText(this).apply {
            hint = "6-digit code"; gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 22f
            typeface = Typeface.MONOSPACE
            background = solidPopupBg(this@MainActivity, 16f, row = true)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f)); maxLines = 1
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f) }
        }
        card.addView(input)
        card.addView(TextView(this).apply {
            text = "Verify & Turn On"; gravity = Gravity.CENTER; textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Prefs.inverse(this@MainActivity))
            background = GradientDrawable().apply {
                cornerRadius = cdp(16f).toFloat(); setColor(Prefs.fg(this@MainActivity)) }
            setPadding(dp(24f), dp(13f), dp(24f), dp(13f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) }
            rubberDrag {
                val code = input.text.toString().trim()
                val step = verifyTotp(secret, code)
                if (step >= 0) {
                    saveTotpSecret(secret)
                    Prefs.p(this@MainActivity).edit()
                        .putLong("privateTotpLastStep", step).apply()
                    rootFrame.removeView(overlay)
                    Toast.makeText(this@MainActivity,
                        "Authenticator recovery is ON. Forgot PIN will ask for its code.",
                        Toast.LENGTH_LONG).show()
                } else Toast.makeText(this@MainActivity,
                    "Wrong code — check Google Authenticator and try again",
                    Toast.LENGTH_LONG).show() }
        })
        card.addView(TextView(this).apply {
            text = "Cancel"; gravity = Gravity.CENTER; textSize = 14f
            setTextColor(Prefs.subFg(this@MainActivity))
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
            rubberDrag { rootFrame.removeView(overlay) } })
        val scroll = ScrollView(this).apply { addView(card) }
        overlay.addView(scroll, FrameLayout.LayoutParams(
            dp(360f).coerceAtMost(resources.displayMetrics.widthPixels - dp(28f)),
            -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(200).start()
        card.translationY = dp(36f).toFloat(); card.alpha = 0f
        card.animate().translationY(0f).alpha(1f).setDuration(360)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
    }

    /**
     * Beautiful PIN pad: lock badge, filled dots, big round keys with
     * rubber press, shake on a wrong PIN. First time: choose + confirm.
     * Change PIN: current PIN first, then new + confirm. The PIN itself
     * is never stored, only its hash (and its length, for auto-unlock).
     */
    private fun pinDialog(change: Boolean) {
        if (!::rootFrame.isInitialized) return
        if (rootFrame.findViewWithTag<View>("pinOverlay") != null) return
        val prefs = Prefs.p(this)
        val hasPin = prefs.getString("privatePinHash", null) != null
        // stages: verify (unlock / change), set, confirm
        var stage = when {
            !hasPin -> "set"
            change -> "verify"
            else -> "verify"
        }
        var firstPin = ""
        var entered = ""
        var pendingSubmit: Runnable? = null
        fun cancelPending() {
            pendingSubmit?.let { handler.removeCallbacks(it) }; pendingSubmit = null
        }

        val overlay = FrameLayout(this).apply {
            tag = "pinOverlay"
            setBackgroundColor(Color.argb(165, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1); isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = solidPopupBg(this@MainActivity, 30f); cardShadow(26f)
            setPadding(dp(26f), dp(26f), dp(26f), dp(20f)); isClickable = true
        }
        // Lock badge in a soft circle
        card.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (Prefs.isDark(this@MainActivity)) Color.rgb(52, 52, 52)
                         else Color.rgb(232, 232, 232)) }
            layoutParams = LinearLayout.LayoutParams(dp(72f), dp(72f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_lock)
                setColorFilter(Prefs.icon(this@MainActivity))
                layoutParams = FrameLayout.LayoutParams(dp(34f), dp(34f), Gravity.CENTER) })
        })
        val title = TextView(this).apply {
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 21f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, dp(14f), 0, dp(4f)) }
        card.addView(title)
        val subtitle = TextView(this).apply {
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13.5f
            gravity = Gravity.CENTER; setPadding(dp(6f), 0, dp(6f), dp(18f)) }
        card.addView(subtitle)
        // PIN dots (6 slots, filled ones in accent)
        val dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(20f) } }
        val dots = (0 until 6).map {
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                    leftMargin = dp(7f); rightMargin = dp(7f) }
            }.also { dotsRow.addView(it) }
        }
        card.addView(dotsRow)
        fun refreshDots() {
            dots.forEachIndexed { i, dot ->
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (i < entered.length) setColor(Prefs.accent(this@MainActivity))
                    else setColor(if (Prefs.isDark(this@MainActivity))
                        Color.argb(70, 255, 255, 255) else Color.argb(55, 24, 24, 24))
                }
                val s = if (i < entered.length) 1.18f else 1f
                dot.animate().scaleX(s).scaleY(s).setDuration(140).start()
            }
        }
        fun refreshTexts() {
            when (stage) {
                "verify" -> {
                    title.text = if (change) "Change PIN" else "Private Folder"
                    subtitle.text = if (change) "Enter your current PIN first."
                        else "Enter your PIN. Private videos are hidden\nfrom your phone gallery."
                }
                "totp" -> {
                    title.text = "Forgot PIN"
                    subtitle.text = "Enter the 6-digit code from\nGoogle Authenticator."
                }
                "set" -> {
                    title.text = if (hasPin) "New PIN" else "Set Private PIN"
                    subtitle.text = "Choose a 4–6 digit PIN.\nYou will need it every time you open Private."
                }
                else -> {
                    title.text = "Confirm PIN"
                    subtitle.text = "Enter the same PIN once more."
                }
            }
        }
        fun shake(message: String) {
            subtitle.text = message
            subtitle.setTextColor(Color.rgb(224, 84, 84))
            card.animate().translationX(dp(12f).toFloat()).setDuration(55)
                .withEndAction { card.animate().translationX(-dp(12f).toFloat()).setDuration(55)
                    .withEndAction { card.animate().translationX(dp(7f).toFloat()).setDuration(55)
                        .withEndAction { card.animate().translationX(0f).setDuration(55)
                            .withEndAction {
                                subtitle.setTextColor(Prefs.subFg(this@MainActivity))
                                refreshTexts()
                            }.start() }.start() }.start() }.start()
            card.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
        fun closeAndOpen(message: String?) {
            cancelPending()
            rootFrame.removeView(overlay)
            privateUnlocked = true; openPrivate = true; renderAnimated()
            if (message != null)
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
        fun submit(expected: String? = null) {
            // Auto-submit captured the digits at schedule time; if the
            // user backspaced/cancelled since, this must not fire.
            if (expected != null && expected != entered) return
            if (!overlay.isAttachedToWindow) return
            cancelPending()
            when (stage) {
                "totp" -> {
                    val lockUntil = prefs.getLong("privateTotpLockUntil", 0)
                    if (System.currentTimeMillis() < lockUntil) {
                        entered = ""; refreshDots()
                        shake("Too many wrong codes — wait a minute."); return
                    }
                    val secret = loadTotpSecret()
                    val step = if (secret == null) -1 else verifyTotp(secret, entered)
                    val lastStep = prefs.getLong("privateTotpLastStep", -1)
                    if (step >= 0 && step > lastStep) {
                        prefs.edit().putLong("privateTotpLastStep", step)
                            .remove("privateTotpFails").apply()
                        stage = "set"; entered = ""; refreshDots(); refreshTexts()
                        Toast.makeText(this@MainActivity,
                            "Code accepted — choose a new PIN", Toast.LENGTH_SHORT).show()
                    } else {
                        val fails = prefs.getInt("privateTotpFails", 0) + 1
                        val edit = prefs.edit().putInt("privateTotpFails", fails)
                        if (fails >= 5) edit.putLong("privateTotpLockUntil",
                            System.currentTimeMillis() + 60_000).putInt("privateTotpFails", 0)
                        edit.apply()
                        entered = ""; refreshDots()
                        shake(if (step >= 0) "That code was already used — wait for a new one."
                              else "Wrong code — try again.")
                    }
                }
                "verify" -> {
                    val lockUntil = prefs.getLong("privatePinLockUntil", 0)
                    if (System.currentTimeMillis() < lockUntil) {
                        entered = ""; refreshDots()
                        shake("Too many wrong PINs — wait a minute.")
                    } else if (pinHash(entered) == prefs.getString("privatePinHash", null)) {
                        // Remember the length so next time it auto-unlocks.
                        prefs.edit().putInt("privatePinLength", entered.length)
                            .remove("privatePinFails").remove("privatePinLockUntil").apply()
                        if (change) { stage = "set"; entered = ""; refreshDots(); refreshTexts() }
                        else closeAndOpen(null)
                    } else {
                        val fails = prefs.getInt("privatePinFails", 0) + 1
                        val edit = prefs.edit().putInt("privatePinFails", fails)
                        if (fails >= 5) edit.putLong("privatePinLockUntil",
                            System.currentTimeMillis() + 60_000)
                            .putInt("privatePinFails", 0)
                        edit.apply()
                        entered = ""; refreshDots()
                        shake(if (fails >= 5) "Too many wrong PINs — wait a minute."
                              else "Wrong PIN — try again.")
                    }
                }
                "set" -> {
                    if (entered.length < 4) { shake("PIN must be 4–6 digits."); return }
                    firstPin = entered; entered = ""; stage = "confirm"
                    refreshDots(); refreshTexts()
                }
                else -> { // confirm
                    if (entered == firstPin) {
                        prefs.edit()
                            .putString("privatePinHash", pinHash(entered))
                            .putInt("privatePinLength", entered.length).apply()
                        closeAndOpen(if (hasPin) "Private PIN changed" else "Private PIN saved")
                    } else {
                        entered = ""; firstPin = ""; stage = "set"
                        refreshDots(); shake("PINs did not match — choose again.")
                    }
                }
            }
        }
        // Keypad: 1-9, Cancel / 0 / backspace (and Done when needed)
        val keypad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun key(label: String, action: () -> Unit): TextView = TextView(this).apply {
            text = label; gravity = Gravity.CENTER
            setTextColor(Prefs.fg(this@MainActivity))
            textSize = if (label.length == 1) 25f else 14.5f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (Prefs.isDark(this@MainActivity)) Color.rgb(52, 52, 52)
                         else Color.rgb(232, 232, 232)) }
            layoutParams = LinearLayout.LayoutParams(dp(68f), dp(68f)).apply {
                leftMargin = dp(9f); rightMargin = dp(9f)
                topMargin = dp(6f); bottomMargin = dp(6f) }
            rubberDrag { action() }
        }
        fun digit(d: String) {
            if (entered.length >= 6) return
            cancelPending()
            entered += d; refreshDots()
            val knownLength = prefs.getInt("privatePinLength", 0)
            val auto = when (stage) {
                "verify" -> knownLength in 4..6 && entered.length == knownLength
                "confirm" -> entered.length == firstPin.length
                "totp" -> entered.length == 6
                else -> false
            }
            if (auto) {
                val captured = entered
                val r = Runnable { submit(captured) }
                pendingSubmit = r
                handler.postDelayed(r, 160)
            }
        }
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
            .forEach { rowDigits ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                rowDigits.forEach { d -> row.addView(key(d) { digit(d) }) }
                keypad.addView(row)
            }
        val lastRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        lastRow.addView(key("Cancel") { cancelPending(); rootFrame.removeView(overlay) }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT) }
            setTextColor(Prefs.subFg(this@MainActivity)) })
        lastRow.addView(key("0") { digit("0") })
        lastRow.addView(key("⌫") {
            cancelPending()
            if (entered.isNotEmpty()) { entered = entered.dropLast(1); refreshDots() }
        }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT) }
            textSize = 22f })
        keypad.addView(lastRow)
        card.addView(keypad)
        // Done: for choosing a 4/5-digit PIN (unlock/confirm auto-submit)
        val doneBtn = TextView(this).apply {
            text = "Done"; gravity = Gravity.CENTER
            setTextColor(Prefs.inverse(this@MainActivity)); textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = cdp(16f).toFloat(); setColor(Prefs.fg(this@MainActivity)) }
            setPadding(dp(30f), dp(12f), dp(30f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14f) }
            rubberDrag { cancelPending(); submit() }
        }
        card.addView(doneBtn)
        if (!change && hasPin && totpConfigured()) {
            card.addView(TextView(this).apply {
                text = "Forgot PIN? Use Google Authenticator"
                gravity = Gravity.CENTER; textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Prefs.accent(this@MainActivity))
                setPadding(dp(16f), dp(14f), dp(16f), dp(2f))
                rubberDrag {
                    cancelPending()
                    stage = "totp"; entered = ""; refreshDots(); refreshTexts() } })
        }
        refreshDots(); refreshTexts()
        overlay.addView(card, FrameLayout.LayoutParams(
            dp(350f).coerceAtMost(resources.displayMetrics.widthPixels - dp(28f)), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(200).start()
        card.translationY = dp(36f).toFloat(); card.scaleX = 0.92f; card.scaleY = 0.92f; card.alpha = 0f
        card.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(380)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
    }


    // ---------- select videos ----------
    private fun selectionBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = solidPopupBg(this@MainActivity, 20f); cardShadow(14f)
            setPadding(dp(14f), dp(8f), dp(8f), dp(8f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) }
        }
        bar.addView(TextView(this).apply {
            text = "${selectedUris.size} selected"; setTextColor(Prefs.fg(this@MainActivity))
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        fun action(label: String, run: () -> Unit) {
            bar.addView(TextView(this).apply {
                text = label; setTextColor(Prefs.fg(this@MainActivity)); textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                background = solidPopupBg(this@MainActivity, 12f, row = true)
                setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6f) }
                rubberDrag {
                    if (label != "Cancel" && selectedUris.isEmpty())
                        Toast.makeText(this@MainActivity, "Select a video first", Toast.LENGTH_SHORT).show()
                    else run()
                } })
        }
        action(if (openPrivate) "Remove" else "Hide in Private") {
            val chosen = (if (openPrivate) privateItems() else visibleVideos())
                .filter { it.uri.toString() in selectedUris }
            if (chosen.isEmpty()) {
                Toast.makeText(this@MainActivity, "Select a video first", Toast.LENGTH_SHORT).show()
                return@action
            }
            if (openPrivate) removeVideosFromPrivate(chosen)
            else {
                val backToPrivate = selectForPrivate
                selectForPrivate = false
                hideVideosToPrivate(chosen)
                if (backToPrivate && privateUnlocked) openPrivate = true
            }
        }
        action("Delete") {
            val chosen = (if (openPrivate) privateItems() else visibleVideos())
                .filter { it.uri.toString() in selectedUris }
            if (chosen.isEmpty()) Toast.makeText(this@MainActivity,
                "Select a video first", Toast.LENGTH_SHORT).show()
            else deleteDialog(chosen)
        }
        if (!openPrivate) action("Playlist") {
            val chosen = visibleVideos().filter { it.uri.toString() in selectedUris }
            if (chosen.isEmpty()) {
                Toast.makeText(this@MainActivity, "Select a video first", Toast.LENGTH_SHORT).show()
                return@action
            }
            chosen.forEach { addToPlaylist(it) }
            selecting = false; selectedUris.clear(); render()
        }
        action("Cancel") {
            selecting = false; selectedUris.clear()
            if (selectForPrivate) { selectForPrivate = false
                if (privateUnlocked) openPrivate = true }
            render() }
        return bar
    }

    // ---------- network stream ----------
    private fun networkStreamDialog() {
        if (rootFrame.findViewWithTag<View>("streamOverlay") != null) return
        val overlay = FrameLayout(this).apply {
            tag = "streamOverlay"
            setBackgroundColor(Color.argb(130, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { rootFrame.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = solidPopupBg(this@MainActivity, 26f)
            cardShadow(22f); setPadding(dp(18f), dp(16f), dp(18f), dp(12f)); isClickable = true
        }
        card.addView(popupTitle(this, "Network Stream"))
        card.addView(TextView(this).apply {
            text = "Paste a video link and it plays straight from the internet, no download."
            setTextColor(Prefs.subFg(this@MainActivity)); textSize = 13.5f
            setPadding(0, 0, 0, dp(10f)) })
        val input = EditText(this).apply {
            hint = "https://…/video.mp4  or  rtsp://…"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Prefs.fg(this@MainActivity)); textSize = 14.5f
            background = solidPopupBg(this@MainActivity, 14f, row = true)
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f)); maxLines = 2
        }
        card.addView(input)
        fun playStream(raw: String) {
            val url = raw.trim()
            val parsed = Uri.parse(url)
            val scheme = parsed.scheme?.lowercase()
            if (url.any { it.isWhitespace() || it.isISOControl() } ||
                scheme !in listOf("http", "https", "rtsp", "rtmp", "mms", "ftp") ||
                parsed.host.isNullOrBlank()) {
                Toast.makeText(this, "Paste a full link starting with https:// or rtsp://",
                    Toast.LENGTH_LONG).show(); return
            }
            // Links with a password in them (user:pass@host) play, but are
            // never stored or shown in Recent.
            if (parsed.userInfo.isNullOrEmpty()) {
                val recent = (Prefs.p(this).getString("recentStreams", "") ?: "").lines()
                    .filter { it.isNotBlank() && it != url &&
                        Uri.parse(it).userInfo.isNullOrEmpty() }
                Prefs.p(this).edit().putString("recentStreams",
                    (listOf(url) + recent).take(8).joinToString("\n")).apply()
            }
            rootFrame.removeView(overlay)
            val title = parsed.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Network Stream"
            startPlayer(listOf(parsed), 0, listOf(title))
        }
        card.addView(popupRow(this, R.drawable.ic_play, "Play stream", false) {
            playStream(input.text.toString())
        }.apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
        val recent = (Prefs.p(this).getString("recentStreams", "") ?: "").lines()
            .filter { it.isNotBlank() && Uri.parse(it).userInfo.isNullOrEmpty() }
        if (recent.isNotEmpty()) {
            card.addView(popupTitle(this, "Recent", compact = true))
            recent.take(4).forEach { url ->
                card.addView(popupRow(this, R.drawable.ic_globe, url, false, compact = true) {
                    playStream(url)
                }.apply { background = solidPopupBg(this@MainActivity, 14f, row = true) })
            }
        }
        overlay.addView(card, FrameLayout.LayoutParams(
            dp(350f).coerceAtMost(resources.displayMetrics.widthPixels - dp(28f)), -2, Gravity.CENTER))
        rootFrame.addView(overlay)
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(180).start()
        card.scaleX = 0.8f; card.scaleY = 0.8f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
        input.requestFocus()
    }

    // ---------- cast to TV (Android system cast / screen mirroring) ----------
    private fun castToTv() {
        Toast.makeText(this, "Choose your TV, then play the video — your screen will show on the TV.",
            Toast.LENGTH_LONG).show()
        try { internalLaunch = true; startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) }
        catch (e: Exception) {
            try { internalLaunch = true; startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
            catch (e2: Exception) {
                Toast.makeText(this, "Cast settings not found on this phone", Toast.LENGTH_SHORT).show()
            }
        }
    }


    // ---------- series grouping ----------
    /** Downloaded series episodes used to scatter all over the library.
     *  Group by the series name parsed from S01E02 / Season 1 Episode 2 /
     *  EP02 style titles; episodes sorted season then episode. */
    private fun seriesKeyOf(title: String): Triple<String, Int, Int>? {
        val clean = title.substringBeforeLast('.')
        val patterns = listOf(
            Regex("(?i)^(.*?)[ ._-]*S(\\d{1,2})[ ._-]*E(\\d{1,3})\\b"),
            Regex("(?i)^(.*?)[ ._-]*Season[ ._-]*(\\d{1,2})[ ._-]*Episode[ ._-]*(\\d{1,3})\\b"),
            Regex("(?i)^(.*?)[ ._-]+(?:EP|Episode)[ ._-]*(\\d{1,3})\\b"))
        for ((i, re) in patterns.withIndex()) {
            val m = re.find(clean) ?: continue
            val name = m.groupValues[1].replace(Regex("[._]+"), " ")
                .replace(Regex("\\s+"), " ").trim(' ', '-', '_')
            if (name.length < 2) continue
            val season = if (i == 2) 1 else m.groupValues[2].toIntOrNull() ?: 1
            val ep = m.groupValues[if (i == 2) 2 else 3].toIntOrNull() ?: 0
            return Triple(name.lowercase(), season, ep)
        }
        return null
    }
    private fun seriesGroups(items: List<VideoItem>): List<Triple<String, List<VideoItem>, String>> {
        val byKey = mutableMapOf<String, MutableList<Pair<VideoItem, Pair<Int, Int>>>>()
        val names = mutableMapOf<String, String>()
        items.forEach { v ->
            val k = seriesKeyOf(v.title) ?: return@forEach
            byKey.getOrPut(k.first) { mutableListOf() } += v to (k.second to k.third)
            if (k.first !in names) names[k.first] =
                v.title.substringBeforeLast('.').replace(Regex("[._]+"), " ")
                    .let { t -> seriesKeyOf(v.title)?.let { t } ?: t }
                    .replace(Regex("(?i)[ ._-]*S\\d{1,2}[ ._-]*E\\d{1,3}.*$"), "")
                    .replace(Regex("(?i)[ ._-]*Season[ ._-]*\\d+.*$"), "")
                    .replace(Regex("(?i)[ ._-]+(?:EP|Episode)[ ._-]*\\d+.*$"), "")
                    .trim(' ', '-', '_').ifEmpty { k.first }
        }
        return byKey.entries.filter { it.value.size >= 2 }
            .map { (key, eps) ->
                Triple(key, eps.sortedWith(compareBy({ it.second.first }, { it.second.second }))
                    .map { it.first }, names[key] ?: key) }
            .sortedBy { it.third.lowercase() }
    }

    // ---------- folders/series grid: small tiles side by side, with names ----------
    private fun folderGrid(
        tiles: List<Pair<Triple<String, String, VideoItem?>, () -> Unit>>
    ): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cols = if (resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE) 5 else 3
        tiles.chunked(cols).forEach { chunk ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12f) }
            }
            chunk.forEachIndexed { i, (info, onClick) ->
                val (name, count, first) = info
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    background = glassBg(this@MainActivity, 18f, 54); cardShadow(10f)
                    setPadding(dp(8f), dp(12f), dp(8f), dp(10f))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (i > 0) leftMargin = dp(10f) }
                }
                val iconBox = FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(52f), dp(52f))
                }
                val thumb = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                    visibility = View.INVISIBLE
                }
                iconBox.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_folder)
                    setColorFilter(Prefs.accent(this@MainActivity))
                    layoutParams = FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.CENTER)
                })
                iconBox.addView(thumb)
                if (first != null) loadThumb(thumb, first, 200, 200) {
                    thumb.visibility = View.VISIBLE }
                tile.addView(iconBox)
                tile.addView(TextView(this).apply {
                    text = name; setTextColor(Prefs.fg(this@MainActivity)); textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD; maxLines = 2; gravity = Gravity.CENTER
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(8f), 0, dp(1f))
                })
                tile.addView(TextView(this).apply {
                    text = count; setTextColor(Prefs.subFg(this@MainActivity)); textSize = 11.5f
                    gravity = Gravity.CENTER
                })
                tile.rubberDrag { onClick() }
                row.addView(tile)
            }
            repeat(cols - chunk.size) { row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(10f) } }) }
            grid.addView(row)
        }
        return grid
    }

    // ---------- startup loading: skeleton shimmer of the Home layout
    // (no spinner, no seconds shown; engine warms up behind it) ----------
    private fun showLoadingScreen() {
        PlayerHolder.ensureEngine(this)
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pageBg(this@MainActivity)
            isClickable = true
            setPadding(dp(18f), dp(20f), dp(18f), 0)
        }
        // Real header row (logo + name) so it already feels like Home,
        // then the shimmering skeleton of folders/continue/recent.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(FrameLayout(this).apply {
            background = glassBg(this@MainActivity, 16f, 70); elevation = dp(6f).toFloat()
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.logo_bucket)
                layoutParams = FrameLayout.LayoutParams(dp(42f), dp(42f), Gravity.CENTER)
            })
            layoutParams = LinearLayout.LayoutParams(dp(56f), dp(56f))
        })
        header.addView(TextView(this).apply {
            text = "EVP Media"; setTextColor(Prefs.fg(this@MainActivity)); textSize = 27f
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(12f), 0, 0, 0)
        })
        overlay.addView(header)
        overlay.addView(skeletonHome(this))
        rootFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        handler.postDelayed({
            overlay.animate().alpha(0f).setDuration(260).withEndAction {
                rootFrame.removeView(overlay) }.start()
        }, 2000)
    }

    // ---------- skeleton loading (tab switch / library load) ----------
    private fun showSkeleton() {
        if (!::content.isInitialized) return
        content.removeAllViews()
        val skel = if (tab == 0 && openFolder == null && !openPlaylist) skeletonHome(this)
            else skeletonList(this)
        skel.alpha = 0f
        content.addView(skel)
        skel.animate().alpha(1f).setDuration(160).start()
    }

    /** Snapshot a view so a rebuild can crossfade instead of jumping. */
    private fun captureView(v: View): Bitmap? {
        if (v.width <= 0 || v.height <= 0) return null
        return try {
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp)); bmp
        } catch (e: Exception) { null }
    }
    private fun fadeSnapshotOver(bmp: Bitmap, left: Int, top: Int, w: Int, h: Int) {
        if (!::rootFrame.isInitialized || w <= 0 || h <= 0) { bmp.recycle(); return }
        val img = ImageView(this).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false; isFocusable = false; tag = "crossfadeSnapshot"
        }
        rootFrame.addView(img, FrameLayout.LayoutParams(w, h).apply {
            leftMargin = left; topMargin = top })
        img.animate().alpha(0f).setDuration(240)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction { rootFrame.removeView(img); bmp.recycle() }.start()
    }

    /** Fast screen transition: real content immediately (data is in
     *  memory), sliding/fading in from the navigation direction over
     *  the fading snapshot of the previous screen. No skeleton wait --
     *  skeleton is only for first library load and startup. */
    private fun renderAnimated(dir: Int = 0) {
        skeletonToken++ // cancel any pending skeleton render
        if (!::content.isInitialized) { render(keepScroll = false); return }
        // ONE smooth transition: new screen slides/fades in from the
        // navigation direction. The old snapshot-crossfade drew the
        // previous screen fading OVER the new one while it also slid
        // and faded -- tab switches looked like a reload/glitch.
        // Thumbnails are cached, so cards appear in the same frame.
        render(keepScroll = false, animateIn = false)
        content.animate().cancel()
        content.alpha = 0.55f
        content.translationX = if (dir != 0) dp(30f * dir).toFloat() else 0f
        content.translationY = if (dir == 0) dp(14f).toFloat() else 0f
        content.animate().alpha(1f).translationX(0f).translationY(0f)
            .setDuration(210)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()
    }

    private fun openFileButton() = Button(this).apply {
        text = Prefs.t(this@MainActivity, "openFile"); setTextColor(Prefs.inverse(this@MainActivity)); textSize = 15f
        typeface = Typeface.DEFAULT_BOLD; stateListAnimator = null
        background = GradientDrawable().apply {
            cornerRadius = cdp(12f).toFloat(); setColor(Prefs.fg(this@MainActivity)) }
        layoutParams = LinearLayout.LayoutParams(-1, dp(50f)).apply { topMargin = dp(12f) }
        rubberDrag { pickFile() }
    }

    /** Videos saved with player ⋮ → Add to Playlist (uri\ttitle per line). */
    private fun savedPlaylist(): List<VideoItem> =
        (Prefs.p(this).getString("playlist", "") ?: "").lines().filter { it.contains('\t') }
            .filter { it.substringBefore('\t') !in privateUris() }
            .map { line ->
                val uri = Uri.parse(line.substringBefore('\t'))
                VideoItem(uri, line.substringAfter('\t'), "Playlist", 0, uri.hashCode().toLong())
            }

    override fun onBackPressed() {
        if (!::rootFrame.isInitialized) { super.onBackPressed(); return }
        // Topmost overlay first: any rootFrame child above the shell.
        // Permission / progress overlays are blocking and stay.
        for (i in rootFrame.childCount - 1 downTo 0) {
            val child = rootFrame.getChildAt(i)
            if (child === shellColumn || child.tag == "crossfadeSnapshot") continue
            if (child.tag == "blockingOverlay") return
            rootFrame.removeView(child); return
        }
        when {
            selecting -> { selecting = false; selectedUris.clear()
                if (selectForPrivate) { selectForPrivate = false
                    if (privateUnlocked) openPrivate = true }
                render() }
            openPrivate -> { openPrivate = false; privateUnlocked = false; renderAnimated() }
            searchVisible -> toggleSearch()
            permissionOverlay != null -> { /* dialog must be answered */ }
            openPlaylist -> { openPlaylist = false; renderAnimated() }
            openSeries != null -> { openSeries = null; renderAnimated() }
            openFolder != null -> { openFolder = null; openFolderName = null; renderAnimated() }
            tab != 0 -> switchTab(0)
            else -> super.onBackPressed()
        }
    }
}

fun fmtTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun fmtSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}
