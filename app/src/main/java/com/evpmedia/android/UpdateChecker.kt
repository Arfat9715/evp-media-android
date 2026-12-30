package com.evpmedia.android

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app update checker (আরাফাতের নির্দেশে বসানো).
 *
 * - App-এ ঢোকার সাথে সাথে প্রতিবার auto check (throttle নেই);
 *   permission দরকার হলে তার পরপরই, donation popup-এর আগে popup।
 *   Settings → About → "Check for updates" থেকে manual check সবসময়।
 * - শুধু GitHub-এর latest release version দেখা হয়। কোনো tracking নেই,
 *   কোনো personal data পাঠানো হয় না।
 * - নতুন version থাকলে premium solid popup (no blue/gradient/border):
 *   Update / Later। Later দিলে পরের বার ঢুকলে আবার আসবে,
 *   যতক্ষণ update না করা হয়।
 * - Update চাপলে official GitHub download browser-এ খোলে। App নিজে
 *   APK download/install করে না (REQUEST_INSTALL_PACKAGES নেই) —
 *   ওই pattern থাকলে Play Protect sideload install hard-block করে।
 *   একই release key, তাই পুরনোর উপর install হয়ে settings/progress
 *   থেকে যায়।
 */
object UpdateChecker {
    private const val API_URL =
        "https://api.github.com/repos/Arfat9715/evp-media-android/releases/latest"
    private const val LATEST_URL =
        "https://github.com/Arfat9715/evp-media-android/releases/latest"
    private const val DOWNLOAD_BASE =
        "https://github.com/Arfat9715/evp-media-android/releases/download"
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var checking = false
    private var flowActive = false // update popup / download / install showing

    private data class Release(
        val version: String, val notes: String,
        val apkName: String, val apkUrl: String, val apkSize: Long
    )

    private fun currentVersion(a: Activity): String =
        try { a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "0.04.1" }
        catch (e: Exception) { "0.04.1" }

    /** Auto check the moment the app is entered, every time (no daily
     *  throttle, Later does not suppress the next entry). The popup waits
     *  only for the permission flow ([canShow] false = wait), and
     *  [onSettled] runs when no update popup is in the way any more, so
     *  the donation popup can come after the update popup, never before. */
    fun autoCheck(a: Activity, root: FrameLayout, canShow: () -> Boolean,
                  onSettled: () -> Unit) {
        if (checking || flowActive) { onSettled(); return }
        check(a, root, manual = false, canShow = canShow, onSettled = onSettled)
    }

    /** Manual check from Settings → About: always runs, always reports. */
    fun manualCheck(a: Activity, root: FrameLayout) {
        if (checking) {
            Toast.makeText(a, "Checking for updates…", Toast.LENGTH_SHORT).show(); return
        }
        Toast.makeText(a, "Checking for updates…", Toast.LENGTH_SHORT).show()
        check(a, root, manual = true, canShow = { true }, onSettled = {})
    }

    /** Kept for callers; updates now open in the browser, so there is
     *  no pending in-app install to resume. */
    fun onResume(a: Activity) {}

    /** Fetch latest release. GitHub API first (notes + size), but the
     *  unauthenticated API allows only 60 requests/hour per IP — on
     *  shared mobile IPs that is often already exhausted (403), which
     *  made v0.03 checks fail. Fallback: the releases/latest redirect,
     *  which has no API limit; the asset URL is built from the tag. */
    private fun fetchLatest(a: Activity): Release {
        try {
            val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000; readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "EVP-Media-Android/${currentVersion(a)}")
            }
            try {
                if (conn.responseCode !in 200..299)
                    throw Exception("GitHub answered ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name")
                val assets = mutableListOf<Pair<String, String>>()
                val sizes = mutableMapOf<String, Long>()
                val arr = json.optJSONArray("assets")
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name"); val url = o.optString("browser_download_url")
                    if (name.isNotEmpty() && url.startsWith("https://")) {
                        assets += name to url; sizes[name] = o.optLong("size", 0L)
                    }
                }
                val picked = UpdateLogic.pickAsset(assets, Build.SUPPORTED_ABIS.toList())
                return Release(
                    version = tag.removePrefix("v").removePrefix("V"),
                    notes = UpdateLogic.cleanNotes(json.optString("body")),
                    apkName = picked?.first ?: "",
                    apkUrl = picked?.second ?: "",
                    apkSize = picked?.let { sizes[it.first] ?: 0L } ?: 0L)
            } finally { conn.disconnect() }
        } catch (apiError: Exception) {
            // Fallback with no API rate limit: follow the redirect by hand.
            val conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000; readTimeout = 12000
                instanceFollowRedirects = false
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", "EVP-Media-Android/${currentVersion(a)}")
            }
            try {
                val loc = conn.getHeaderField("Location")
                    ?: throw Exception(apiError.message ?: "network error")
                val tag = loc.substringAfterLast("/tag/").substringBefore('?')
                if (tag.isEmpty() || tag == loc)
                    throw Exception(apiError.message ?: "network error")
                val version = tag.removePrefix("v").removePrefix("V")
                val assetName = UpdateLogic.assetNameForAbis(Build.SUPPORTED_ABIS.toList())
                return Release(version = version, notes = "",
                    apkName = assetName,
                    apkUrl = "$DOWNLOAD_BASE/$tag/$assetName",
                    apkSize = 0L)
            } finally { conn.disconnect() }
        }
    }

    private fun check(a: Activity, root: FrameLayout, manual: Boolean,
                      canShow: () -> Boolean, onSettled: () -> Unit) {
        // Manual check must never be silently swallowed by an auto flow
        // that is waiting (that looked like "check failed, nothing came").
        if (checking || (flowActive && !manual)) { onSettled(); return }
        checking = true
        var settledOnce = false
        val settle: () -> Unit = {
            if (!settledOnce) { settledOnce = true; flowActive = false; onSettled() }
        }
        io.execute {
            var release: Release? = null
            var error: String? = null
            try { release = fetchLatest(a) }
            catch (e: Exception) { error = e.message ?: "network error" }
            handler.post {
                checking = false
                if (a.isFinishing || a.isDestroyed) { settle(); return@post }
                val rel = release
                if (rel == null) {
                    if (manual) { flowActive = true; showMessage(a, root,
                        "Update check failed",
                        "The check could not finish — this does NOT mean there is no update. " +
                        "Please check your internet connection and tap Try again.\n($error)",
                        retry = { manualCheck(a, root) }, onSettled = settle) }
                    else settle()
                    return@post
                }
                if (!UpdateLogic.isNewer(rel.version, currentVersion(a))) {
                    if (manual) { flowActive = true; showMessage(a, root,
                        "EVP Media is up to date",
                        "You have version ${currentVersion(a)} and the latest version is ${rel.version}. Nothing to download.",
                        onSettled = settle) }
                    else settle()
                    return@post
                }
                if (rel.apkUrl.isEmpty()) {
                    if (manual) { flowActive = true; showMessage(a, root,
                        "Update ${rel.version} is out",
                        "The download file is not ready yet. Please try again later.",
                        onSettled = settle) }
                    else settle()
                    return@post
                }
                flowActive = true
                showWhenFree(a, root, canShow, settle) {
                    showUpdatePopup(a, root, rel, settle) }
            }
        }
    }

    /** Wait until the permission flow is done before showing. No time
     *  limit: the update popup must never jump over the permission card,
     *  however long the person takes to answer it. */
    private fun showWhenFree(a: Activity, root: FrameLayout, canShow: () -> Boolean,
                             onSettled: () -> Unit, show: () -> Unit) {
        if (a.isFinishing || a.isDestroyed) { onSettled(); return }
        if (canShow()) { show(); return }
        handler.postDelayed({ showWhenFree(a, root, canShow, onSettled, show) }, 400)
    }

    // ---------- popups (existing design: solid, no blue/gradient/border) ----------

    private fun overlay(a: Activity, root: FrameLayout, tag: String,
                        dismissOnTapOutside: Boolean = true,
                        onDismissOutside: () -> Unit = {}): Pair<FrameLayout, LinearLayout> {
        root.findViewWithTag<View>(tag)?.let { root.removeView(it) }
        val ov = FrameLayout(a).apply {
            this.tag = tag
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            if (dismissOnTapOutside) setOnClickListener {
                root.removeView(this); onDismissOutside() }
            else isClickable = true
        }
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = solidPopupBg(a, 26f)
            setPadding(a.dp(26f), a.dp(26f), a.dp(26f), a.dp(22f))
            isClickable = true; elevation = a.dp(24f).toFloat()
        }
        ov.addView(card, FrameLayout.LayoutParams(
            a.dp(364f).coerceAtMost(a.resources.displayMetrics.widthPixels - a.dp(32f)),
            -2, Gravity.CENTER))
        root.addView(ov)
        card.alpha = 0f; card.scaleX = 0.94f; card.scaleY = 0.94f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        return ov to card
    }

    private fun iconBadge(a: Activity, card: LinearLayout, iconRes: Int) {
        card.addView(FrameLayout(a).apply {
            background = solidPopupBg(a, 18f, row = true)
            layoutParams = LinearLayout.LayoutParams(a.dp(76f), a.dp(76f))
            addView(ImageView(a).apply {
                setImageResource(iconRes); setColorFilter(Prefs.accent(a))
                layoutParams = FrameLayout.LayoutParams(a.dp(48f), a.dp(48f), Gravity.CENTER)
            })
        })
    }

    private fun bodyText(a: Activity, text: String) = TextView(a).apply {
        this.text = text; setTextColor(Prefs.subFg(a)); textSize = 14.5f
        setLineSpacing(0f, 1.35f); setPadding(0, a.dp(4f), 0, a.dp(14f))
    }

    private fun showUpdatePopup(a: Activity, root: FrameLayout, rel: Release,
                                onSettled: () -> Unit) {
        val (ov, card) = overlay(a, root, "updateOverlay",
            onDismissOutside = onSettled)
        iconBadge(a, card, R.drawable.ic_download_simple)
        card.addView(popupTitle(a, "Update available — ${rel.version}"))
        val sizeText = if (rel.apkSize > 0)
            "\nDownload size: about ${Math.round(rel.apkSize / 1048576.0)} MB." else ""
        card.addView(bodyText(a,
            "A new version of EVP Media is ready. You have ${currentVersion(a)}." +
                (if (rel.notes.isNotEmpty()) "\n\n${rel.notes}" else "") + sizeText +
                "\n\nTap Update and the official download opens in your " +
                "browser. Install it over this app — your settings and " +
                "watch progress will stay."))
        card.addView(popupRow(a, R.drawable.ic_download_simple, "Update now", true) {
            root.removeView(ov); openDownload(a, root, rel, onSettled)
        })
        card.addView(popupRow(a, R.drawable.ic_x, "Later", false) {
            // Later only closes it for this entry: next time the app is
            // entered the update popup comes again until updated.
            root.removeView(ov); onSettled()
        }.apply { background = solidPopupBg(a, 14f, row = true) })
    }

    private fun showMessage(a: Activity, root: FrameLayout, title: String, text: String,
                            retry: (() -> Unit)? = null,
                            onSettled: () -> Unit = {}) {
        val (ov, card) = overlay(a, root, "updateOverlay",
            onDismissOutside = onSettled)
        iconBadge(a, card, R.drawable.ic_info)
        card.addView(popupTitle(a, title))
        card.addView(bodyText(a, text))
        if (retry != null) card.addView(popupRow(a, R.drawable.ic_arrows_clockwise, "Try again", true) {
            root.removeView(ov); retry()
        })
        card.addView(popupRow(a, R.drawable.ic_check, "OK", false) {
            root.removeView(ov); onSettled()
        }.apply { background = solidPopupBg(a, 14f, row = true) })
    }

    // ---------- open official download in browser ----------
    // Deliberately NO in-app APK download/install and no
    // REQUEST_INSTALL_PACKAGES permission: Play Protect hard-blocks
    // sideloaded apps with that dropper pattern, even on Install Anyway.
    private fun openDownload(a: Activity, root: FrameLayout, rel: Release,
                             onSettled: () -> Unit) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.apkUrl)))
            onSettled()
        } catch (e: Exception) {
            showMessage(a, root, "Could not open the download",
                "Please open this link in your browser:\n${rel.apkUrl}",
                onSettled = onSettled)
        }
    }
}
