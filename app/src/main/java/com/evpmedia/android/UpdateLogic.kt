package com.evpmedia.android

/** Pure update-check logic (no Android imports, unit-testable on the JVM).
 *  Only a version number is ever compared — no tracking, no personal data. */
object UpdateLogic {

    /** "v0.04" / "0.04" / "v1.2.3-beta" -> [0,4] / [1,2,3]. Non-numeric
     *  suffixes are ignored; a tag with no numbers gives an empty list. */
    fun parseVersion(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        val core = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').substringBefore('+').trim()
        if (core.isEmpty()) return emptyList()
        return core.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    /** >0 if [latest] is newer than [current], 0 if equal, <0 if older.
     *  "0.03" and "0.3" are the same version; missing parts count as 0. */
    fun compareVersions(latest: String?, current: String?): Int {
        val a = parseVersion(latest); val b = parseVersion(current)
        if (a.isEmpty()) return -1
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }

    fun isNewer(latest: String?, current: String?) = compareVersions(latest, current) > 0

    /** Pick the APK asset for THIS phone: 64-bit phones get the smaller
     *  64-bit APK, 32-bit-only phones the 32-bit APK, otherwise the
     *  universal main asset (works on both). Never a random other file. */
    fun pickAsset(assets: List<Pair<String, String>>,
                  abis: List<String> = emptyList()): Pair<String, String>? {
        val preferred = when {
            abis.any { it == "arm64-v8a" } -> "EVP-Media-64bit.apk"
            abis.any { it.startsWith("armeabi") } -> "EVP-Media-32bit.apk"
            else -> null
        }
        if (preferred != null)
            assets.firstOrNull { it.first.equals(preferred, ignoreCase = true) }
                ?.let { return it }
        assets.firstOrNull { it.first.equals("EVP-Media-Android.apk", ignoreCase = true) }
            ?.let { return it }
        assets.firstOrNull {
            it.first.endsWith(".apk", ignoreCase = true) &&
                it.first.contains("universal", ignoreCase = true)
        }?.let { return it }
        return null
    }

    /** Asset file name for this phone, for the no-API fallback URL. */
    fun assetNameForAbis(abis: List<String>): String = when {
        abis.any { it == "arm64-v8a" } -> "EVP-Media-64bit.apk"
        abis.any { it.startsWith("armeabi") } -> "EVP-Media-32bit.apk"
        else -> "EVP-Media-Android.apk"
    }

    /** Short, clean release note for the popup: markdown marks removed,
     *  blank lines collapsed, cut to a readable length. */
    fun cleanNotes(body: String?, maxChars: Int = 320): String {
        if (body.isNullOrBlank()) return ""
        val lines = body.lines().map { line ->
            line.trim().trimStart('#', '-', '*', '>', ' ')
                .replace("**", "").replace("__", "").replace("`", "")
                .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
                .trim()
        }.filter { it.isNotEmpty() }
        var text = lines.joinToString("\n")
        if (text.length > maxChars) {
            text = text.take(maxChars).substringBeforeLast(' ', text.take(maxChars)).trim() + "…"
        }
        return text
    }
}
