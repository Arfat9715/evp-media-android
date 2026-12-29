package com.evpmedia.android

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

/** All user settings, persisted in SharedPreferences "evp". */
object Prefs {
    fun p(ctx: Context) = ctx.getSharedPreferences("evp", Context.MODE_PRIVATE)

    // Appearance. Getters return a canonical value even if a restored or
    // corrupted preference holds something else, so Settings always shows
    // exactly one selected row instead of none.
    fun themeMode(ctx: Context) =
        p(ctx).getString("themeMode", "dark")?.takeIf { it in setOf("dark", "light", "system") }
            ?: "dark"
    fun isDark(ctx: Context): Boolean = when (themeMode(ctx)) {
        "light" -> false
        "system" -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        else -> true
    }
    val accents = listOf(
        "Orange" to Color.rgb(255, 122, 26), "Charcoal" to Color.rgb(64, 64, 64),
        "Green" to Color.rgb(22, 184, 96), "Brown" to Color.rgb(150, 96, 58),
        "Pink" to Color.rgb(255, 64, 150), "Red" to Color.rgb(255, 59, 64),
        "Gray" to Color.rgb(140, 140, 140), "Gold" to Color.rgb(245, 176, 0),
        "Coral" to Color.rgb(255, 111, 97), "Olive" to Color.rgb(128, 160, 60),
        "Maroon" to Color.rgb(165, 40, 55), "Silver" to Color.rgb(195, 195, 200)
    )
    fun accentName(ctx: Context) =
        p(ctx).getString("accent", "Orange")?.takeIf { name -> accents.any { it.first == name } }
            ?: "Orange"
    fun accent(ctx: Context): Int = accents.firstOrNull { it.first == accentName(ctx) }?.second ?: accents[0].second
    fun glass(ctx: Context) =
        p(ctx).getString("glass", "Medium")?.takeIf { it in setOf("Low", "Medium", "High") }
            ?: "Medium"
    // Strong steps so Low / Medium / High are clearly different to the eye
    // (old 0.5/1/1.5 over a near-page colour looked identical: "not working").
    fun glassScale(ctx: Context) = when (glass(ctx)) { "Low" -> 0.32f; "High" -> 2.4f; else -> 1f }

    // Blue light filter (eye comfort): warm overlay over the video only.
    // Portrait: three-dot menu. Landscape: top bar. Also in Appearance.
    fun blueLight(ctx: Context) =
        p(ctx).getString("blueLight", "Off")?.takeIf { it in setOf("Off", "Low", "Medium", "High") }
            ?: "Off"
    fun blueLightAlpha(ctx: Context) = when (blueLight(ctx)) {
        "Low" -> 42; "Medium" -> 82; "High" -> 128; else -> 0
    }

    // Appearance extras (all applied live everywhere they are used)
    fun accentIcons(ctx: Context) = p(ctx).getBoolean("accentIcons", false)
    fun cornerStyle(ctx: Context) =
        p(ctx).getString("cornerStyle", "Corner")?.takeIf { it in setOf("Sharp", "Corner", "Rounded") }
            ?: "Corner"

    /** Every setting that changes how Home/Library/Settings look, in one
     *  string. MainActivity's own copy of this list omits blueLight (and the
     *  resolved dark/light state), so it should use this helper instead. */
    fun appearanceSignature(ctx: Context) = listOf(
        themeMode(ctx), isDark(ctx).toString(), accentName(ctx), glass(ctx),
        blueLight(ctx), accentIcons(ctx).toString(), cornerStyle(ctx),
        language(ctx)).joinToString("|")
    fun cornerScale(ctx: Context) = when (cornerStyle(ctx)) {
        "Sharp" -> 0.3f; "Rounded" -> 2.2f; else -> 1f
    }

    fun fg(ctx: Context) = if (isDark(ctx)) Color.WHITE else Color.rgb(24, 24, 24)
    /** Neutral icons: accent is only for small selected/highlight states,
     *  so the bucket orange does not cover the whole app. */
    fun icon(ctx: Context) = if (accentIcons(ctx)) accent(ctx)
        else if (isDark(ctx)) Color.WHITE else Color.rgb(31, 33, 38) // charcoal
    /** Inverse of fg: charcoal on dark, white on light (primary buttons/selected tab). */
    fun inverse(ctx: Context) = if (isDark(ctx)) Color.rgb(31, 33, 38) else Color.WHITE
    fun onAccent(ctx: Context): Int {
        val a = accent(ctx)
        val lum = 0.299 * Color.red(a) + 0.587 * Color.green(a) + 0.114 * Color.blue(a)
        return if (lum > 150) Color.rgb(26, 26, 26) else Color.WHITE
    }
    fun subFg(ctx: Context) = if (isDark(ctx)) Color.argb(175, 255, 255, 255) else Color.argb(170, 24, 24, 24)

    // Playback / gestures
    fun resume(ctx: Context) = p(ctx).getBoolean("resume", true)
    fun background(ctx: Context) = p(ctx).getBoolean("backgroundPlay", true)
    fun gestureSeek(ctx: Context) = p(ctx).getBoolean("gestureSeek", true)
    fun gestureVolBright(ctx: Context) = p(ctx).getBoolean("gestureVolBright", true)
    fun gestureDoubleTap(ctx: Context) = p(ctx).getBoolean("gestureDoubleTap", true)
    fun sleepMinutes(ctx: Context) = p(ctx).getInt("sleepMinutes", 0).coerceAtLeast(0)

    val languages = listOf("en" to "English", "bn" to "বাংলা", "hi" to "हिन्दी",
        "ar" to "العربية", "es" to "Español", "fr" to "Français")
    fun language(ctx: Context) =
        p(ctx).getString("language", "en")?.takeIf { code -> languages.any { it.first == code } }
            ?: "en"

    private val strings = mapOf(
        "settings" to mapOf("en" to "Settings", "bn" to "সেটিংস", "hi" to "सेटिंग्स", "ar" to "الإعدادات", "es" to "Ajustes", "fr" to "Paramètres"),
        "appearance" to mapOf("en" to "Appearance", "bn" to "চেহারা", "hi" to "दिखावट", "ar" to "المظهر", "es" to "Apariencia", "fr" to "Apparence"),
        "playback" to mapOf("en" to "Playback", "bn" to "প্লেব্যাক", "hi" to "प्लेबैक", "ar" to "التشغيل", "es" to "Reproducción", "fr" to "Lecture"),
        "gestures" to mapOf("en" to "Gestures", "bn" to "জেসচার", "hi" to "जेस्चर", "ar" to "الإيماءات", "es" to "Gestos", "fr" to "Gestes"),
        "subtitles" to mapOf("en" to "Subtitles", "bn" to "সাবটাইটেল", "hi" to "उपशीर्षक", "ar" to "الترجمة", "es" to "Subtítulos", "fr" to "Sous-titres"),
        "language" to mapOf("en" to "Language", "bn" to "ভাষা", "hi" to "भाषा", "ar" to "اللغة", "es" to "Idioma", "fr" to "Langue"),
        "about" to mapOf("en" to "About", "bn" to "সম্পর্কে", "hi" to "जानकारी", "ar" to "حول", "es" to "Acerca de", "fr" to "À propos"),
        "open" to mapOf("en" to "Open", "bn" to "খুলুন", "hi" to "खोलें", "ar" to "فتح", "es" to "Abrir", "fr" to "Ouvrir"),
        "donate" to mapOf("en" to "Donate", "bn" to "দান করুন", "hi" to "दान करें", "ar" to "تبرع", "es" to "Donar", "fr" to "Donner"),
        "search" to mapOf("en" to "Search videos", "bn" to "ভিডিও খুঁজুন", "hi" to "वीडियो खोजें", "ar" to "بحث الفيديو", "es" to "Buscar vídeos", "fr" to "Rechercher"),
        "allow" to mapOf("en" to "Allow", "bn" to "অনুমতি দিন", "hi" to "अनुमति दें", "ar" to "سماح", "es" to "Permitir", "fr" to "Autoriser")        ,
        "home" to mapOf("en" to "Home", "bn" to "হোম", "hi" to "होम", "ar" to "الرئيسية", "es" to "Inicio", "fr" to "Accueil"),
        "library" to mapOf("en" to "Library", "bn" to "লাইব্রেরি", "hi" to "लाइब्रेरी", "ar" to "المكتبة", "es" to "Biblioteca", "fr" to "Bibliothèque"),
        "folders" to mapOf("en" to "Folders", "bn" to "ফোল্ডার", "hi" to "फ़ोल्डर", "ar" to "المجلدات", "es" to "Carpetas", "fr" to "Dossiers"),
        "allVideos" to mapOf("en" to "All Videos", "bn" to "সব ভিডিও", "hi" to "सभी वीडियो", "ar" to "كل الفيديوهات", "es" to "Todos los vídeos", "fr" to "Toutes les vidéos"),
        "recent" to mapOf("en" to "Recent Videos", "bn" to "সাম্প্রতিক ভিডিও", "hi" to "हाल के वीडियो", "ar" to "أحدث الفيديوهات", "es" to "Vídeos recientes", "fr" to "Vidéos récentes"),
        "continue" to mapOf("en" to "Continue Watching", "bn" to "দেখা চালিয়ে যান", "hi" to "देखना जारी रखें", "ar" to "متابعة المشاهدة", "es" to "Seguir viendo", "fr" to "Continuer à regarder"),
        "subtitle" to mapOf("en" to "Your videos. Beautifully played.", "bn" to "আপনার ভিডিও, সুন্দরভাবে চলবে।", "hi" to "आपके वीडियो, सुंदर ढंग से।", "ar" to "فيديوهاتك، تُعرض بشكل جميل.", "es" to "Tus vídeos, en grande.", "fr" to "Vos vidéos, en beauté."),
        "searchHint" to mapOf("en" to "Search videos, folders...", "bn" to "ভিডিও, ফোল্ডার খুঁজুন...", "hi" to "वीडियो, फ़ोल्डर खोजें...", "ar" to "ابحث عن فيديو أو مجلد...", "es" to "Buscar vídeos, carpetas...", "fr" to "Rechercher vidéos, dossiers..."),
        "dark" to mapOf("en" to "Dark", "bn" to "ডার্ক", "hi" to "डार्क", "ar" to "داكن", "es" to "Oscuro", "fr" to "Sombre"),
        "light" to mapOf("en" to "Light", "bn" to "লাইট", "hi" to "लाइट", "ar" to "فاتح", "es" to "Claro", "fr" to "Clair"),
        "system" to mapOf("en" to "System (follow phone)", "bn" to "সিস্টেম (ফোন অনুযায়ী)", "hi" to "सिस्टम (फ़ोन अनुसार)", "ar" to "النظام (حسب الهاتف)", "es" to "Sistema (según el teléfono)", "fr" to "Système (selon le téléphone)"),
        "accentColour" to mapOf("en" to "Accent colour", "bn" to "অ্যাকসেন্ট রং", "hi" to "एक्सेंट रंग", "ar" to "لون التمييز", "es" to "Color de acento", "fr" to "Couleur d'accent"),
        "panelOpacity" to mapOf("en" to "Panel opacity", "bn" to "প্যানেলের ঘনত্ব", "hi" to "पैनल अपारदर्शिता", "ar" to "عتامة اللوحة", "es" to "Opacidad del panel", "fr" to "Opacité du panneau"),
        "resume" to mapOf("en" to "Resume where you left off", "bn" to "যেখানে থেমেছিলেন সেখান থেকে চালু", "hi" to "जहाँ छोड़ा था वहीं से शुरू", "ar" to "الاستئناف من حيث توقفت", "es" to "Continuar donde lo dejaste", "fr" to "Reprendre où vous étiez"),
        "backgroundPlay" to mapOf("en" to "Background play", "bn" to "ব্যাকগ্রাউন্ড প্লে", "hi" to "बैकग्राउंड प्ले", "ar" to "التشغيل في الخلفية", "es" to "Reproducción en segundo plano", "fr" to "Lecture en arrière-plan"),
        "sleepTimer" to mapOf("en" to "Sleep timer (applies to next video)", "bn" to "স্লিপ টাইমার (পরের ভিডিওতে)", "hi" to "स्लीप टाइमर (अगले वीडियो पर)", "ar" to "مؤقت النوم (للفيديو التالي)", "es" to "Temporizador (siguiente vídeo)", "fr" to "Minuterie (prochaine vidéo)"),
        "swipeSeek" to mapOf("en" to "Swipe to seek", "bn" to "সোয়াইপ করে এগোন/পেছান", "hi" to "स्वाइप से खोजें", "ar" to "التمرير للبحث", "es" to "Deslizar para buscar", "fr" to "Glisser pour avancer"),
        "sideSwipe" to mapOf("en" to "Side swipe volume / brightness", "bn" to "পাশে সোয়াইপ: সাউন্ড / আলো", "hi" to "किनारे स्वाइप: आवाज़ / चमक", "ar" to "تمرير جانبي: الصوت / السطوع", "es" to "Deslizar lateral: volumen / brillo", "fr" to "Glisser latéral : volume / luminosité"),
        "doubleTap" to mapOf("en" to "Double-tap ±10 seconds", "bn" to "ডাবল-ট্যাপ ±১০ সেকেন্ড", "hi" to "डबल-टैप ±10 सेकंड", "ar" to "نقر مزدوج ±10 ثوانٍ", "es" to "Doble toque ±10 segundos", "fr" to "Double toucher ±10 secondes"),
        "equalizer" to mapOf("en" to "Equalizer", "bn" to "ইকুয়ালাইজার", "hi" to "इक्वलाइज़र", "ar" to "المعادل", "es" to "Ecualizador", "fr" to "Égaliseur"),
        "openFile" to mapOf("en" to "Open video file", "bn" to "ভিডিও ফাইল খুলুন", "hi" to "वीडियो फ़ाइल खोलें", "ar" to "فتح ملف فيديو", "es" to "Abrir archivo de vídeo", "fr" to "Ouvrir un fichier vidéo"),
        "sort" to mapOf("en" to "Sort videos", "bn" to "ভিডিও সাজান", "hi" to "वीडियो क्रमबद्ध करें", "ar" to "فرز الفيديوهات", "es" to "Ordenar vídeos", "fr" to "Trier les vidéos"),
        "refresh" to mapOf("en" to "Refresh library", "bn" to "লাইব্রেরি রিফ্রেশ", "hi" to "लाइब्रेरी रीफ़्रेश", "ar" to "تحديث المكتبة", "es" to "Actualizar biblioteca", "fr" to "Actualiser la bibliothèque"),
        "play" to mapOf("en" to "Play", "bn" to "চালান", "hi" to "चलाएँ", "ar" to "تشغيل", "es" to "Reproducir", "fr" to "Lire"),
        "rename" to mapOf("en" to "Rename", "bn" to "নাম বদলান", "hi" to "नाम बदलें", "ar" to "إعادة تسمية", "es" to "Renombrar", "fr" to "Renommer"),
        "delete" to mapOf("en" to "Delete", "bn" to "মুছে ফেলুন", "hi" to "हटाएँ", "ar" to "حذف", "es" to "Eliminar", "fr" to "Supprimer"),
        "share" to mapOf("en" to "Share", "bn" to "শেয়ার", "hi" to "साझा करें", "ar" to "مشاركة", "es" to "Compartir", "fr" to "Partager"),
        "videoInfo" to mapOf("en" to "Video Info", "bn" to "ভিডিওর তথ্য", "hi" to "वीडियो जानकारी", "ar" to "معلومات الفيديو", "es" to "Información del vídeo", "fr" to "Infos vidéo"),
        "addPlaylist" to mapOf("en" to "Add to Playlist", "bn" to "প্লেলিস্টে যোগ করুন", "hi" to "प्लेलिस्ट में जोड़ें", "ar" to "إضافة إلى القائمة", "es" to "Añadir a la lista", "fr" to "Ajouter à la playlist"),
        "pullRefresh" to mapOf("en" to "Pull to refresh", "bn" to "টেনে রিফ্রেশ করুন", "hi" to "खींचकर रीफ़्रेश करें", "ar" to "اسحب للتحديث", "es" to "Tira para actualizar", "fr" to "Tirez pour actualiser"),
        "releaseRefresh" to mapOf("en" to "Release to refresh", "bn" to "ছেড়ে দিন, রিফ্রেশ হবে", "hi" to "छोड़ें, रीफ़्रेश होगा", "ar" to "اترك للتحديث", "es" to "Suelta para actualizar", "fr" to "Relâchez pour actualiser"),
        "refreshing" to mapOf("en" to "Refreshing…", "bn" to "রিফ্রেশ হচ্ছে…", "hi" to "रीफ़्रेश हो रहा है…", "ar" to "جارٍ التحديث…", "es" to "Actualizando…", "fr" to "Actualisation…"),
        "refreshSub" to mapOf("en" to "New videos will appear here", "bn" to "নতুন ভিডিও এখানে আসবে", "hi" to "नए वीडियो यहाँ आएँगे", "ar" to "ستظهر الفيديوهات الجديدة هنا", "es" to "Los vídeos nuevos aparecerán aquí", "fr" to "Les nouvelles vidéos apparaîtront ici"),
        "updated" to mapOf("en" to "Updated", "bn" to "আপডেট হয়েছে", "hi" to "अपडेट हो गया", "ar" to "تم التحديث", "es" to "Actualizado", "fr" to "À jour")

    )
    fun t(ctx: Context, key: String): String =
        strings[key]?.get(language(ctx)) ?: strings[key]?.get("en") ?: key
}
