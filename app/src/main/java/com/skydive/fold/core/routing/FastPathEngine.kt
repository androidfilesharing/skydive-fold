package com.skydive.fold.core.routing

import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.device.QuickUtilityEngine
import com.skydive.fold.core.perception.UiNode
import java.net.URLEncoder
import java.util.Locale

enum class ActionRiskLevel {
    NONE,
    MEDIUM_COUNTDOWN,
    HIGH_HARD_CONFIRM
}

data class FastPathMatch(
    val action: AgentAction,
    val shouldContinueToCloudAfter: Boolean = false,
    val confidence: Float = 1.0f
)

/**
 * LAYER 0: Instant Local Fast-Path (Rp 0, <0.25s) inspired by @redp314.
 * Handles deterministic Android device/hardware controls (volume, media, torch, alarm, timer,
 * screenshot, lock, split-screen, brightness, status), system navigation, app launches, deep
 * search intents, and direct Accessibility Tree taps/typing without touching any LLM.
 */
object FastPathEngine {

    private val sensitiveKeywords = listOf(
        "bayar", "pay", "checkout", "transfer", "kirim uang", "send money",
        "konfirmasi pembayaran", "confirm payment", "hapus", "delete", "remove",
        "lanjut bayar", "pesan sekarang",
        "buat pesanan", "place order", "reset", "factory", "uninstall", "copot pemasangan",
        "tarik tunai", "top up", "hapus akun", "delete account", "logout", "keluar akun",
        "blokir", "block user", "batalkan pesanan", "cancel order", "unfollow"
    )

    private val sensitiveViewIds = setOf(
        "btn_pay", "pay_button", "button_pay", "btn_checkout", "checkout_button",
        "btn_transfer", "btn_delete", "delete_button", "btn_remove_account"
    )

    private val mediumCountdownKeywords = listOf(
        "kirim", "send", "kirim pesan", "send message", "kirim komentar",
        "posting", "post", "tweet", "publikasikan", "publish",
        "unggah", "upload", "cerita anda", "your story"
    )

    private val mediumCountdownViewIds = setOf(
        "send", "btn_send", "send_button", "send_btn", "post_button", "btn_post",
        "publish_button", "button_tweet", "composer_post_button", "share_story_button"
    )

    private val nonTransactionalReadOnlyRegex = Regex(
        "\\b(my\\s+orders?|order\\s+history|track\\s+order|sort\\s+order|pre[-\\s]?order|" +
            "bayar\\s+di\\s+tempat|cara\\s+bayar|metode\\s+bayar|cod|" +
            "hapus\\s+filter|remove\\s+filter|hapus\\s+riwayat|clear\\s+history|" +
            "delete\\s+draft|hapus\\s+draf|remove\\s+from\\s+cart|hapus\\s+dari\\s+keranjang|" +
            "daftar\\s+pesanan|pesanan\\s+saya|riwayat\\s+pesanan)\\b"
    )

    private val nonOutboundMediumRegex = Regex(
        "\\b(postingan|posts|terkirim|sent\\s+items|kotak\\s+keluar|riwayat|history|" +
            "daftar\\s+pesanan|pesanan\\s+saya|jasa\\s+kirim|ongkos\\s+kirim|ongkir|" +
            "kirim\\s+ke\\s+alamat|kirim\\s+dari|kirim\\s+cepat|gratis\\s+kirim|" +
            "buat\\s+post\\w*|create\\s+post|tulis\\s+post\\w*|upload\\s+foto|unggah\\s+foto|" +
            "tambahkan\\s+ke\\s+cerita|add\\s+to\\s+story)\\b"
    )

    private val homeStoryTrayViewIdRegex = Regex("(tray|avatar|reel_tray|story_ring|stories_tray)")

    val knownApps: Map<String, Pair<String, String>> = linkedMapOf(
        "whatsapp" to ("com.whatsapp" to "WhatsApp"),
        "wa" to ("com.whatsapp" to "WhatsApp"),
        "maps" to ("com.google.android.apps.maps" to "Google Maps"),
        "google maps" to ("com.google.android.apps.maps" to "Google Maps"),
        "peta" to ("com.google.android.apps.maps" to "Google Maps"),
        "youtube" to ("com.google.android.youtube" to "YouTube"),
        "yt" to ("com.google.android.youtube" to "YouTube"),
        "youtube music" to ("com.google.android.apps.youtube.music" to "YouTube Music"),
        "yt music" to ("com.google.android.apps.youtube.music" to "YouTube Music"),
        "chrome" to ("com.android.chrome" to "Chrome"),
        "browser" to ("com.android.chrome" to "Chrome"),
        "google" to ("com.google.android.googlequicksearchbox" to "Google"),
        "settings" to ("com.android.settings" to "Settings"),
        "pengaturan" to ("com.android.settings" to "Settings"),
        "setelan" to ("com.android.settings" to "Settings"),
        "clock" to ("com.sec.android.app.clockpackage" to "Jam"),
        "jam" to ("com.sec.android.app.clockpackage" to "Jam"),
        "world clock" to ("com.sec.android.app.clockpackage" to "Jam"),
        "alarm" to ("com.sec.android.app.clockpackage" to "Jam"),
        "notes" to ("com.samsung.android.app.notes" to "Samsung Notes"),
        "catatan" to ("com.samsung.android.app.notes" to "Samsung Notes"),
        "samsung notes" to ("com.samsung.android.app.notes" to "Samsung Notes"),
        "calendar" to ("com.samsung.android.calendar" to "Kalender"),
        "kalender" to ("com.samsung.android.calendar" to "Kalender"),
        "gallery" to ("com.sec.android.gallery3d" to "Galeri"),
        "galeri" to ("com.sec.android.gallery3d" to "Galeri"),
        "camera" to ("com.sec.android.app.camera" to "Kamera"),
        "kamera" to ("com.sec.android.app.camera" to "Kamera"),
        "gmail" to ("com.google.android.gm" to "Gmail"),
        "email" to ("com.google.android.gm" to "Gmail"),
        "spotify" to ("com.spotify.music" to "Spotify"),
        "instagram" to ("com.instagram.android" to "Instagram"),
        "ig" to ("com.instagram.android" to "Instagram"),
        "tiktok" to ("com.ss.android.ugc.trill" to "TikTok"),
        "tt" to ("com.ss.android.ugc.trill" to "TikTok"),
        "twitter" to ("com.twitter.android" to "X"),
        "x" to ("com.twitter.android" to "X"),
        "facebook" to ("com.facebook.katana" to "Facebook"),
        "fb" to ("com.facebook.katana" to "Facebook"),
        "telegram" to ("org.telegram.messenger" to "Telegram"),
        "tokopedia" to ("com.tokopedia.tkpd" to "Tokopedia"),
        "tokped" to ("com.tokopedia.tkpd" to "Tokopedia"),
        "shopee" to ("com.shopee.id" to "Shopee"),
        "gojek" to ("com.gojek.app" to "Gojek"),
        "grab" to ("com.grabtaxi.passenger" to "Grab"),
        "traveloka" to ("com.traveloka.android" to "Traveloka"),
        "netflix" to ("com.netflix.mediaclient" to "Netflix"),
        "play store" to ("com.android.vending" to "Play Store"),
        "playstore" to ("com.android.vending" to "Play Store"),
        "calculator" to ("com.sec.android.app.popupcalculator" to "Kalkulator"),
        "kalkulator" to ("com.sec.android.app.popupcalculator" to "Kalkulator"),
        "phone" to ("com.samsung.android.dialer" to "Telepon"),
        "telepon" to ("com.samsung.android.dialer" to "Telepon"),
        "contacts" to ("com.samsung.android.app.contacts" to "Kontak"),
        "kontak" to ("com.samsung.android.app.contacts" to "Kontak"),
        "messages" to ("com.google.android.apps.messaging" to "Pesan"),
        "pesan" to ("com.google.android.apps.messaging" to "Pesan"),
        "sms" to ("com.google.android.apps.messaging" to "Pesan"),
        "my files" to ("com.sec.android.app.myfiles" to "File Saya"),
        "file saya" to ("com.sec.android.app.myfiles" to "File Saya"),
        "berkas" to ("com.sec.android.app.myfiles" to "File Saya"),
        "perawatan perangkat" to ("com.samsung.android.lool" to "Perawatan perangkat"),
        "device care" to ("com.samsung.android.lool" to "Perawatan perangkat"),
        "samsung members" to ("com.samsung.android.voc" to "Samsung Members"),
        "rekam suara" to ("com.sec.android.app.voicenote" to "Perekam Suara"),
        "voice recorder" to ("com.sec.android.app.voicenote" to "Perekam Suara")
    )

    private val safeClearInputRegex = Regex(
        "(clear\\s*(?:query|search|text|input|field|box)|" +
            "hapus\\s*(?:kueri|pencarian|penelusuran|teks|kolom|input|huruf|tulisan)|" +
            "backspace|bersihkan\\s*(?:pencarian|teks|kolom))"
    )

    private val safeClearViewIdRegex = Regex(
        "(search_close|search_clear|clear_btn|clear_button|clear_text|clear_query|delete_text|btn_clear)"
    )

    fun isSensitiveLabel(
        text: String,
        viewId: String = "",
        reason: String = "",
        isAggregatedCard: Boolean = false,
        isUnlabeled: Boolean = false,
        packageName: String = ""
    ): Boolean {
        val lower = text.lowercase(Locale.ROOT).trim()
        val lowerReason = reason.lowercase(Locale.ROOT).trim()
        val lowerId = viewId.substringAfterLast('/').lowercase(Locale.ROOT).trim()
        val lowerPkg = packageName.lowercase(Locale.ROOT)
        // Never block harmless search-bar clear ("X" / "Hapus kueri penelusuran"),
        // read-only order/filter buttons ("My Orders", "Bayar di Tempat", "Hapus Filter"),
        // or Calculator backspace ("Hapus" / "DEL")!
        if (safeClearInputRegex.containsMatchIn(lower) ||
            safeClearInputRegex.containsMatchIn(lowerReason) ||
            safeClearViewIdRegex.containsMatchIn(lowerId) ||
            nonTransactionalReadOnlyRegex.containsMatchIn(lower)
        ) {
            return false
        }
        if ((lowerPkg.contains("calculator") || lowerPkg.contains("kalkulator")) &&
            (lower == "hapus" || lower == "c (hapus)" || lower.startsWith("c (") || lower == "del" || lower == "delete" ||
                lowerId.contains("del") || lowerId.contains("clear"))
        ) {
            return false
        }
        if (lowerPkg.contains("clock") &&
            (lower == "reset" || lower == "hapus" || lowerId.contains("reset") || lowerId.contains("stopwatch"))
        ) {
            return false
        }
        // CRITICAL: Never trigger HIGH_HARD_CONFIRM solely from aggregated multi-child card text
        // (e.g. Shopee product card "Ofero · Rp 5.2jt · Bayar di Tempat · Pre-Order", WA chat row
        // "Budi · Besok aku transfer ya", YouTube card "Cara Hapus Cache")!
        if (isAggregatedCard) {
            return lowerId.isNotBlank() && lowerId in sensitiveViewIds
        }
        if (lowerId.isNotBlank() && lowerId in sensitiveViewIds) {
            return true
        }
        val matchesLabel = sensitiveKeywords.any { kw ->
            Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lower)
        }
        if (matchesLabel) return true
        if (isUnlabeled && lowerReason.isNotBlank()) {
            return sensitiveKeywords.any { kw ->
                Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lowerReason)
            }
        }
        return false
    }

    /**
     * 2-Tier Smart Safety Classification:
     * - HIGH_HARD_CONFIRM: Financial / permanent destructive actions (Bayar, Transfer, Checkout, Hapus, Reset)
     *   -> ALWAYS requires explicit user tap/voice confirmation (NEVER auto-executes!).
     * - MEDIUM_COUNTDOWN: Outbound social/messaging submit buttons (Kirim, Send, Posting, Post, Tweet, Unggah, Cerita Anda)
     *   -> Shows a sleek 3-second Auto-Countdown Pill (hands-free auto-fires if user doesn't tap Cancel or Vol-Down!).
     * - NONE: Everyday navigation, reading, searching, playback, product/chat/video cards -> instant execution (<200ms).
     */
    fun classifyActionRisk(
        text: String,
        viewId: String = "",
        reason: String = "",
        isAggregatedCard: Boolean = false,
        isUnlabeled: Boolean = false,
        packageName: String = ""
    ): ActionRiskLevel {
        if (isSensitiveLabel(text, viewId, reason, isAggregatedCard, isUnlabeled, packageName)) {
            return ActionRiskLevel.HIGH_HARD_CONFIRM
        }
        val lower = text.lowercase(Locale.ROOT).trim()
        val lowerReason = reason.lowercase(Locale.ROOT).trim()
        val lowerId = viewId.substringAfterLast('/').lowercase(Locale.ROOT).trim()
        if (safeClearInputRegex.containsMatchIn(lower) ||
            safeClearInputRegex.containsMatchIn(lowerReason) ||
            safeClearViewIdRegex.containsMatchIn(lowerId) ||
            nonOutboundMediumRegex.containsMatchIn(lower) ||
            nonTransactionalReadOnlyRegex.containsMatchIn(lower)
        ) {
            return ActionRiskLevel.NONE
        }
        // Never trigger countdown on Instagram Home Story tray avatar ("Cerita Anda" to view/open camera)
        if ((lower.contains("cerita anda") || lower.contains("your story")) &&
            homeStoryTrayViewIdRegex.containsMatchIn(lowerId)
        ) {
            return ActionRiskLevel.NONE
        }
        val matchesMediumId = lowerId.isNotBlank() && lowerId in mediumCountdownViewIds
        if (isAggregatedCard) {
            return if (matchesMediumId) ActionRiskLevel.MEDIUM_COUNTDOWN else ActionRiskLevel.NONE
        }
        val matchesMediumLabel = mediumCountdownKeywords.any { kw ->
            Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lower)
        }
        // Catch unlabeled Send/Post icons when AI's own reason clearly says "Kirim pesan" / "Posting story"
        val matchesMediumReasonOnly = isUnlabeled && mediumCountdownKeywords.any { kw ->
            Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(lowerReason)
        }
        return if (matchesMediumLabel || matchesMediumId || matchesMediumReasonOnly) {
            ActionRiskLevel.MEDIUM_COUNTDOWN
        } else {
            ActionRiskLevel.NONE
        }
    }

    /**
     * Evaluates a user command deterministically against native device controls, system intents,
     * and the current UI tree. Returns null when the request requires real AI reasoning.
     */
    fun tryMatch(
        rawCommand: String,
        currentNodes: List<UiNode>,
        mode: AgentMode
    ): FastPathMatch? {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return null
        val hasQuestionMark = cmd.contains('?')

        val lower = normalizeCommand(cmd)
        if (lower.isEmpty()) return null

        // Multi-step chained requests ("naikan volume lalu buka youtube") always go to the AI brain!
        if (hasMultiStepConjunction(lower)) return null

        // 0. Native Android Device & Hardware Controls + Instant Math/Conversion (Rp 0, <50ms!)
        if (mode == AgentMode.ACTION) {
            tryMatchDeviceControl(lower, cmd, hasQuestionMark)?.let { return it }
        }

        // Complex analytical / open-ended commands must go straight to the AI brain
        if (hasQuestionMark || looksComplexOrAnalytical(lower)) return null

        // 1. System Navigation Shortcuts
        when {
            lower in setOf("kembali", "back", "balik", "go back", "go back please") ->
                return FastPathMatch(AgentAction.SystemKey(SystemKeyAction.BACK, "Back"))

            lower in setOf("home", "beranda", "layar utama", "ke home", "go home") ->
                return FastPathMatch(AgentAction.SystemKey(SystemKeyAction.HOME, "Home"))

            lower in setOf("recent", "recents", "aplikasi terakhir", "multitask") ->
                return FastPathMatch(AgentAction.SystemKey(SystemKeyAction.RECENTS, "Recent apps"))

            lower in setOf("notifikasi", "notifications", "buka notifikasi", "panel notifikasi") ->
                return FastPathMatch(AgentAction.SystemKey(SystemKeyAction.NOTIFICATIONS, "Open notifications"))

            lower in setOf("scroll bawah", "scroll ke bawah", "gulir bawah", "gulir ke bawah", "geser bawah", "geser ke bawah", "scroll down", "swipe down", "bawah") ->
                return FastPathMatch(AgentAction.Swipe(SwipeDirection.DOWN, "Scroll down"))

            lower in setOf("scroll atas", "scroll ke atas", "gulir atas", "gulir ke atas", "geser atas", "geser ke atas", "scroll up", "swipe up", "atas") ->
                return FastPathMatch(AgentAction.Swipe(SwipeDirection.UP, "Scroll up"))

            lower in setOf("geser kanan", "geser ke kanan", "swipe right") ->
                return FastPathMatch(AgentAction.Swipe(SwipeDirection.RIGHT, "Swipe right"))

            lower in setOf("geser kiri", "geser ke kiri", "swipe left") ->
                return FastPathMatch(AgentAction.Swipe(SwipeDirection.LEFT, "Swipe left"))

            lower in setOf("zoom in", "perbesar", "perbesar layar", "perbesar foto", "perbesar peta", "zoom in lagi") ->
                return FastPathMatch(AgentAction.PinchZoom(zoomIn = true, label = "Zoom in (2 cursors)"))

            lower in setOf("zoom out", "perkecil", "perkecil layar", "perkecil foto", "perkecil peta", "zoom out lagi") ->
                return FastPathMatch(AgentAction.PinchZoom(zoomIn = false, label = "Zoom out (2 cursors)"))
        }

        // 2. Deep Search & Navigation Intents (Maps, Navigation, YouTube, Spotify, Play Store, Google, Direct URL)
        val navRegex = Regex("^(?:arahkan|navigasi|rute|petunjuk\\s+arah|jalan|navigate|directions)\\s+(?:ke|to)\\s+(.+)$")
        navRegex.find(lower)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.isNotEmpty() && !dest.contains("pengaturan") && !dest.contains("home")) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.MAPS_NAVIGATION,
                        queryOrUri = dest,
                        label = "Navigate to \"$dest\""
                    )
                )
            }
        }

        val mapsRegex = Regex("^(?:cari|search|find)\\s+(.+?)\\s+(?:di|on|in)\\s+(?:google\\s+)?(?:maps|peta)$")
        mapsRegex.find(lower)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.MAPS_SEARCH,
                        queryOrUri = query,
                        label = "Search \"$query\" on Google Maps"
                    )
                )
            }
        }

        // Only hijack pure "search" navigation; "putar/play/mainkan" goes to AI brain to actually play!
        val ytRegex = Regex("^(?:cari|search)\\s+(.+?)\\s+(?:di|on|in)\\s+(?:youtube|yt)$")
        ytRegex.find(lower)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.YOUTUBE_SEARCH,
                        queryOrUri = query,
                        label = "Search \"$query\" on YouTube"
                    )
                )
            }
        }

        val spotifySearchRegex = Regex("^(?:cari|search)\\s+(.+?)\\s+(?:di|on|in)\\s+spotify$")
        spotifySearchRegex.find(lower)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.SPOTIFY_SEARCH,
                        queryOrUri = query,
                        label = "Search \"$query\" on Spotify"
                    )
                )
            }
        }

        val playStoreRegex = Regex(
            "^(?:(?:cari|search)\\s+(?:aplikasi\\s+|app\\s+)?(.+?)\\s+(?:di|on|in)\\s+(?:google\\s+)?play\\s*store|(?:install|instal|download|unduh)\\s+(?:aplikasi\\s+|app\\s+)(.+))$"
        )
        playStoreRegex.find(lower)?.let { m ->
            val appQuery = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
            if (appQuery.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.PLAY_STORE_SEARCH,
                        queryOrUri = appQuery,
                        label = "Search \"$appQuery\" on Play Store"
                    )
                )
            }
        }

        val googleSearchRegex = Regex(
            "^(?:(?:cari|search)\\s+(.+?)\\s+(?:di|on|in)\\s+google|(?:googling|google|search google|cari di google)\\s+(.+))$"
        )
        googleSearchRegex.find(lower)?.let { m ->
            val query = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
            if (query.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.WEB_SEARCH,
                        queryOrUri = query,
                        label = "Search \"$query\" on Google"
                    )
                )
            }
        }

        // Direct URL open ("buka openai.com" / "open https://...")
        val urlRegex = Regex("^(?:buka|open)\\s+(https?://\\S+|[a-z0-9-]+\\.(?:com|id|org|net|ai|io|co\\.id)(?:/\\S*)?)$")
        urlRegex.find(lower)?.let { m ->
            val rawUrl = m.groupValues[1]
            val normalized = if (rawUrl.startsWith("http")) rawUrl else "https://$rawUrl"
            return FastPathMatch(
                AgentAction.LaunchDeepIntent(
                    intentKind = DeepIntentKind.WEB_URL,
                    queryOrUri = normalized,
                    label = "Open $rawUrl"
                )
            )
        }

        // 3. Direct App Launch & Settings Shortcuts (Indonesian + English)
        val settingsShortcuts = mapOf(
            "wifi" to "android.settings.WIFI_SETTINGS",
            "wi-fi" to "android.settings.WIFI_SETTINGS",
            "bluetooth" to "android.settings.BLUETOOTH_SETTINGS",
            "display" to "android.settings.DISPLAY_SETTINGS",
            "tampilan" to "android.settings.DISPLAY_SETTINGS",
            "layar" to "android.settings.DISPLAY_SETTINGS",
            "screen timeout" to "android.settings.DISPLAY_SETTINGS",
            "baterai" to "android.settings.BATTERY_SAVER_SETTINGS",
            "battery" to "android.settings.BATTERY_SAVER_SETTINGS",
            "nfc" to "android.settings.NFC_SETTINGS",
            "suara" to "android.settings.SOUND_SETTINGS",
            "sound" to "android.settings.SOUND_SETTINGS",
            "pesawat" to "android.settings.AIRPLANE_MODE_SETTINGS",
            "airplane" to "android.settings.AIRPLANE_MODE_SETTINGS",
            "lokasi" to "android.settings.LOCATION_SOURCE_SETTINGS",
            "location" to "android.settings.LOCATION_SOURCE_SETTINGS"
        )
        val settingsRegex = Regex("^(?:buka|open|tunjukkan|show|ke)\\s+(?:aplikasi\\s+|pengaturan\\s+|settings\\s+)?(.+)$")
        settingsRegex.find(lower)?.let { m ->
            val target = m.groupValues[1].trim()
            knownApps[target]?.let { (pkg, appLabel) ->
                if (mode == AgentMode.ACTION) {
                    return FastPathMatch(AgentAction.OpenApp(pkg, appLabel))
                }
            }
            if (lower.contains("pengaturan") || lower.contains("settings") || lower.contains("nfc") || lower.contains("screen timeout")) {
                settingsShortcuts.entries.firstOrNull { target.contains(it.key) }?.let { (kw, actionStr) ->
                    if (mode == AgentMode.ACTION) {
                        return FastPathMatch(
                            AgentAction.LaunchDeepIntent(
                                intentKind = DeepIntentKind.SETTINGS_PAGE,
                                queryOrUri = actionStr,
                                label = "Open Settings ($kw)"
                            )
                        )
                    }
                }
            }
        }

        // 4. Direct Typing into focused/visible EditText ("ketik Halo dunia" / "type hello")
        val typeRegex = Regex("^(?:ketik|tulis|type|input)\\s+(.+)$", RegexOption.IGNORE_CASE)
        typeRegex.find(cmd)?.let { m ->
            val textToType = m.groupValues[1].trim()
            val editableNode = currentNodes.firstOrNull { it.isEditable }
            if (textToType.isNotEmpty() && editableNode != null && mode == AgentMode.ACTION) {
                return FastPathMatch(
                    AgentAction.TypeText(
                        somId = editableNode.somId,
                        text = textToType,
                        submit = false,
                        label = "Type \"$textToType\""
                    )
                )
            }
        }

        // 5. Direct On-Screen Element Matcher (Tap / Guide directly from Accessibility Tree)
        val tapRegex = Regex(
            "^(?:klik|tekan|pilih|pencet|buka|tap|click|press|open|tunjukkan|show|mana|dimana)\\s+(?:tombol\\s+|menu\\s+|icon\\s+|ikon\\s+)?(.+)$"
        )
        tapRegex.find(lower)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.length >= 2) {
                val matchedNode = findBestUiNodeMatch(query, currentNodes)
                if (matchedNode != null) {
                    return if (mode == AgentMode.GUIDANCE || lower.startsWith("mana") || lower.startsWith("dimana") || lower.startsWith("tunjukkan")) {
                        FastPathMatch(
                            AgentAction.GuideHighlight(
                                somId = matchedNode.somId,
                                boundsNorm = matchedNode.boundsNorm,
                                instruction = "Tap \"${matchedNode.displayLabel}\" here"
                            )
                        )
                    } else {
                        val sensitive = isSensitiveLabel(matchedNode.displayLabel) || isSensitiveLabel(query)
                        FastPathMatch(
                            AgentAction.TapNode(
                                somId = matchedNode.somId,
                                label = "Tap \"${matchedNode.displayLabel}\"",
                                isSensitive = sensitive
                            )
                        )
                    }
                }
            }
        }

        return null
    }

    private fun normalizeCommand(raw: String): String {
        var s = raw.lowercase(Locale.ROOT).trim().trimEnd('?', '!', '.')
        // Strip leading conversational fillers ("tolong bantu naikan volume" -> "naikan volume")
        val leadRegex = Regex("^(?:tolong|coba|bisa|please|hey skydive|skydive|hei|hai|eh|bantu|yuk)[,\\s]+")
        while (leadRegex.containsMatchIn(s)) {
            s = s.replaceFirst(leadRegex, "").trim()
        }
        // Strip trailing polite particles ("naikan volume dong ya" -> "naikan volume")
        val trailRegex = Regex("[\\s,]+(?:dong|ya|yah|deh|nih|sih|aja|saja|please|sekarang|bentar|sebentar)$")
        while (trailRegex.containsMatchIn(s)) {
            s = s.replaceFirst(trailRegex, "").trim()
        }
        return s
    }

    private fun tryMatchDeviceControl(lower: String, rawOriginal: String, hasQuestionMark: Boolean): FastPathMatch? {
        // --- 0. Safe Direct Communication Composers (WhatsApp by Phone, SMS, Email, Share) ---
        // Check before the "kirim" guard so direct phone/email composers open pre-filled in <50ms!
        val waDirectRegex = Regex(
            "^(?:kirim\\s+(?:wa|whatsapp)|chat\\s+(?:wa|whatsapp))\\s+(?:ke\\s+)?([+\\d][\\d\\s-]{6,})(?:\\s+(?:bilang|isi|pesan|:)?\\s*(.+))?$"
        )
        waDirectRegex.find(lower)?.let { m ->
            val digits = normalizeIndonesianPhone(m.groupValues[1])
            val body = m.groupValues[2].trim()
            if (digits.length >= 9) {
                val url = if (body.isNotBlank()) {
                    "https://wa.me/$digits?text=${URLEncoder.encode(body, "UTF-8")}"
                } else {
                    "https://wa.me/$digits"
                }
                return FastPathMatch(
                    AgentAction.LaunchDeepIntent(
                        intentKind = DeepIntentKind.WHATSAPP_CHAT,
                        queryOrUri = url,
                        label = "Open WhatsApp to $digits"
                    )
                )
            }
        }

        val smsDirectRegex = Regex(
            "^(?:kirim\\s+sms|sms)\\s+(?:ke\\s+)?([+\\d][\\d\\s-]{5,})(?:\\s+(?:bilang|isi|pesan|:)?\\s*(.+))?$"
        )
        smsDirectRegex.find(lower)?.let { m ->
            val phone = m.groupValues[1].filter { it.isDigit() || it == '+' }
            val body = m.groupValues[2].trim()
            if (phone.length >= 5) {
                return FastPathMatch(
                    AgentAction.DeviceControl(
                        kind = DeviceControlKind.SEND_SMS,
                        valueStr = "$phone|$body",
                        label = "Draft SMS to $phone"
                    )
                )
            }
        }

        val emailDirectRegex = Regex(
            "^(?:kirim\\s+email|email)\\s+(?:ke\\s+)?([a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,})(?:\\s+(?:subjek|subject|tentang)\\s+(.+))?$"
        )
        emailDirectRegex.find(lower)?.let { m ->
            val to = m.groupValues[1].trim()
            val subject = m.groupValues[2].trim()
            return FastPathMatch(
                AgentAction.DeviceControl(
                    kind = DeviceControlKind.COMPOSE_EMAIL,
                    valueStr = "$to|$subject|",
                    label = "Draft email to $to"
                )
            )
        }

        val shareRegex = Regex("^(?:bagikan|share)\\s+(?:teks\\s+)?(.+)$", RegexOption.IGNORE_CASE)
        if (lower.startsWith("bagikan teks ") || lower.startsWith("share teks ")) {
            shareRegex.find(rawOriginal.trim())?.let { m ->
                val payload = m.groupValues[1].trim()
                if (payload.isNotEmpty()) {
                    return FastPathMatch(
                        AgentAction.DeviceControl(DeviceControlKind.SHARE_TEXT, valueStr = payload, label = "Share text")
                    )
                }
            }
        }

        // Never hijack app-specific content searches/playback/typing (e.g. "cari senter di tokopedia")
        val appContentMarkers = listOf(
            " di youtube", " di yt", " di spotify", " di tiktok", " di instagram", " di ig",
            " di tokopedia", " di shopee", " di maps", " di google", " di chrome", " di x",
            " di wa", " di whatsapp", " di play store", " di playstore"
        )
        if (appContentMarkers.any { lower.contains(it) }) return null
        if (Regex("^(?:cari|search|putar|mainkan|play|posting|post|ketik|tulis|kirim|balas)\\s+").containsMatchIn(lower)) {
            return null
        }

        // --- A0. Instant Local Calculator & Unit Converter (Rp 0, <5ms!) ---
        QuickUtilityEngine.tryEvaluate(lower)?.let { calcResult ->
            return FastPathMatch(
                AgentAction.DeviceControl(
                    kind = DeviceControlKind.QUICK_CALCULATE,
                    valueStr = calcResult,
                    label = "Calculation result"
                )
            )
        }

        // --- A. Instant Live Device Status Queries (Clock, Battery, Volume, Storage, Network) ---
        if (Regex("^(?:jam berapa|pukul berapa|sekarang jam berapa|tanggal berapa|hari apa|hari ini tanggal berapa|what time|what date|cek jam|cek tanggal).*$").matches(lower) &&
            !lower.contains("buka") && lower.length <= 42
        ) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.GET_TIME_DATE, label = "Time and date")
            )
        }
        if (Regex("^(?:baterai(?:\\s+tinggal|\\s+sisa)?\\s+berapa|berapa\\s+persen\\s+baterai|cek\\s+baterai|status\\s+baterai|sisa\\s+baterai|battery\\s*(?:level|status)?).*$").matches(lower) &&
            lower.length <= 42
        ) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.GET_BATTERY_STATUS, label = "Battery status")
            )
        }
        if (Regex("^(?:volume\\s+berapa|berapa\\s+persen\\s+volume|cek\\s+volume|status\\s+volume).*$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.GET_VOLUME_STATUS, label = "Volume status")
            )
        }
        if (Regex("^(?:cek\\s+(?:penyimpanan|storage|memori)|sisa\\s+(?:penyimpanan|storage|memori)|(?:penyimpanan|storage|memori)\\s+(?:tinggal|sisa)\\s+berapa|status\\s+(?:penyimpanan|storage)|check\\s+(?:storage|memory)|storage\\s+status).*$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.GET_STORAGE_STATUS, label = "Storage status")
            )
        }
        if (Regex("^(?:cek\\s+(?:wi-?fi|jaringan|internet|koneksi)|status\\s+(?:wi-?fi|jaringan|internet|koneksi)|lagi\\s+pakai\\s+wi-?fi\\s+atau\\s+data).*$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.GET_NETWORK_STATUS, label = "Network status")
            )
        }

        // Never let analytical questions ("Apakah buka m-banking harus matikan Skydive?",
        // "Kenapa suara HP saya kecil?") accidentally trigger disableSelf/orb/volume controls!
        if (hasQuestionMark || looksComplexOrAnalytical(lower)) return null

        // --- A1. Instant Safe Mode m-Banking (officially pauses Accessibility via disableSelf()) ---
        if (Regex("\\b(?:mode\\s*(?:m[-\\s]?banking|banking|bank)|banking\\s*mode|jeda\\s*(?:aksesibilitas|skydive)|matikan\\s*aksesibilitas|mau\\s*(?:buka|akses|pakai)\\s*m[-\\s]?banking)\\b").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.BANKING_MODE, label = "Banking Safe Mode (pause Accessibility)")
            )
        }

        // --- A2. Instant Orb Overlay Controls ("sembunyikan orb", "pindah orb ke kiri bawah") ---
        if (Regex("\\b(?:sembunyikan|hilangkan|tutup|umpetin|matikan|hide|dismiss)\\b.*\\b(?:orb|bola\\s*(?:sky\\w*|orb|melayang)|ikon\\s*sky\\w*|icon\\s*sky\\w*|bubble|overlay)\\b").containsMatchIn(lower) ||
            Regex("^(?:sembunyikan|hilangkan|tutup|hide)\\s+(?:sky|skydive|bola)$").matches(lower)
        ) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.HIDE_ORB, label = "Hide Orb")
            )
        }
        val moveOrbRegex = Regex("\\b(?:pindah\\w*|geser\\w*|taruh|letakkan|move)\\b.*\\b(?:orb|bola\\s*(?:sky\\w*|orb|melayang)|ikon\\s*sky\\w*|icon\\s*sky\\w*)\\b(?:\\s*(?:ke|di|to))?\\s*(.*)$")
        moveOrbRegex.find(lower)?.let { m ->
            val targetPos = m.groupValues[1].trim().ifBlank { lower }
            return FastPathMatch(
                AgentAction.DeviceControl(
                    kind = DeviceControlKind.MOVE_ORB,
                    valueStr = targetPos,
                    label = "Move Orb"
                )
            )
        }

        // --- B. Volume & Ringer Controls ---
        val stream = extractAudioStream(lower)
        if (Regex("^(?:buka\\s+)?(?:panel|slider)\\s+volume$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_VOLUME_PANEL, label = "Open volume panel")
            )
        }

        // Explicit percentage / max / half / zero volume
        if (Regex("(?:volume|suara|audio|sound)\\s*(?:nya)?\\s*(?:media|dering|ring|alarm|telepon)?\\s*(?:maksimal|maks|max|penuh|full|mentok|100\\s*%?)").containsMatchIn(lower) ||
            Regex("(?:maksimal(?:kan|in)?|full(?:kan|in)?|penuh(?:kan|in)?)\\s+(?:volume|suara)").containsMatchIn(lower)
        ) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_SET, valueInt = 100, valueStr = stream, label = "Volume 100%")
            )
        }
        if (Regex("(?:volume|suara)\\s*(?:media|dering|alarm)?\\s*(?:setengah|separuh|50\\s*%)").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_SET, valueInt = 50, valueStr = stream, label = "Volume 50%")
            )
        }
        // "atur volume 70%" / "naikkan volume ke 80%" / "volume 30 persen"
        val volSetRegex = Regex(
            "(?:(?:atur|set|setel|ubah|buat|jadikan|naik(?:kan|an|in)?|turun(?:kan|in)?)\\s+)?(?:volume|suara)(?:\\s+(?:media|dering|ring|alarm|telepon|notif\\w*))?\\s*(?:ke|jadi|di|=)?\\s*(\\d{1,3})\\b\\s*(%|persen|percent)?"
        )
        volSetRegex.find(lower)?.let { m ->
            val num = m.groupValues[1].toIntOrNull()
            val hasPctUnit = m.groupValues[2].isNotBlank()
            val hasTargetPrep = lower.contains(" ke ") || lower.contains(" jadi ") || lower.contains(" di ")
            if (num != null && (hasPctUnit || hasTargetPrep || num == 0 || num >= 10)) {
                return FastPathMatch(
                    AgentAction.DeviceControl(
                        kind = DeviceControlKind.VOLUME_SET,
                        valueInt = num.coerceIn(0, 100),
                        valueStr = stream,
                        label = "Set volume ${num.coerceIn(0, 100)}%"
                    )
                )
            }
        }

        // Mute / Unmute
        if (lower in setOf("mute", "bisukan", "bisukan suara", "matikan suara", "matiin suara", "matikan volume", "matiin volume", "senyapkan suara", "mute volume", "mute sound")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_MUTE, valueStr = stream, label = "Mute sound")
            )
        }
        if (lower in setOf("unmute", "nyalakan suara", "nyalain suara", "hidupkan suara", "aktifkan suara", "unmute volume", "unmute sound")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_UNMUTE, valueStr = stream, label = "Unmute sound")
            )
        }

        // Ringer mode (Silent / Vibrate / Normal)
        if (Regex("^(?:aktifkan\\s+|ubah\\s+ke\\s+|ke\\s+)?(?:mode\\s+senyap|mode\\s+hening|mode\\s+silent|silent\\s+mode)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.RINGER_SILENT, label = "Silent mode")
            )
        }
        if (Regex("^(?:aktifkan\\s+|ubah\\s+ke\\s+|ke\\s+)?(?:mode\\s+getar|mode\\s+vibrate|vibrate\\s+mode|aktifkan\\s+getar)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.RINGER_VIBRATE, label = "Vibrate mode")
            )
        }
        if (Regex("^(?:aktifkan\\s+|ubah\\s+ke\\s+|ke\\s+)?(?:mode\\s+dering|mode\\s+normal|aktifkan\\s+dering)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.RINGER_NORMAL, label = "Normal ringer mode")
            )
        }

        // Volume UP (handles typos & slang: naikan, naikkan, naikin, besarin, gedein, kencengin, keraskan, tambah)
        val volUpRegex = Regex(
            "(?:(?:naik(?:kan|an|in)?|besar(?:kan|in)?|gede(?:kan|in)?|keras(?:kan|in)?|kencang(?:kan|in)?|kenceng(?:kan|in)?|tambah(?:kan|in)?|tingkat(?:kan|in)?|turn up|raise|increase|boost).*?(?:volume|suara|audio|sound)|(?:volume|suara|audio|sound).*?(?:naik|up|keras|kencang|kenceng|besar|gede|tambah|plus|\\+))"
        )
        if (volUpRegex.containsMatchIn(lower) && !lower.contains("kecil") && !lower.contains("turun") && !lower.contains("pelan")) {
            val steps = extractStepCount(lower)
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_UP, valueInt = steps, valueStr = stream, label = "Volume up")
            )
        }

        // Volume DOWN (turunkan, turunin, kecilkan, kecilin, pelankan, pelanin, kurangi)
        val volDownRegex = Regex(
            "(?:(?:turun(?:kan|in)?|kecil(?:kan|in)?|pelan(?:kan|in)?|kurang(?:i|in)?|rendah(?:kan|in)?|turn down|lower|decrease|reduce).*?(?:volume|suara|audio|sound)|(?:volume|suara|audio|sound).*?(?:turun|down|kecil|pelan|rendah|kurang|minus|-))"
        )
        if (volDownRegex.containsMatchIn(lower)) {
            val steps = extractStepCount(lower)
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.VOLUME_DOWN, valueInt = steps, valueStr = stream, label = "Volume down")
            )
        }

        // --- C. Media Playback Controls ---
        if (Regex("^(?:lagu\\s+berikutnya|lagu\\s+selanjutnya|musik\\s+berikutnya|skip\\s+(?:lagu|musik|track)|ganti\\s+lagu|lewati\\s+lagu|next\\s+(?:song|track|music)|next)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.MEDIA_NEXT, label = "Next track")
            )
        }
        if (Regex("^(?:lagu\\s+sebelumnya|musik\\s+sebelumnya|previous\\s+(?:song|track|music)|prev\\s+(?:song|track)|ulang\\s+lagu)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.MEDIA_PREVIOUS, label = "Previous track")
            )
        }
        if (Regex("^(?:pause|jeda|pause\\s+(?:lagu|musik|video)|jeda\\s+(?:lagu|musik|video)|hentikan\\s+(?:lagu|musik)|stop\\s+(?:lagu|musik)|matikan\\s+(?:lagu|musik)|matiin\\s+(?:lagu|musik)|lanjutkan\\s+(?:lagu|musik)|resume\\s+(?:lagu|musik)|play\\s+pause)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.MEDIA_PLAY_PAUSE, label = "Play / pause media")
            )
        }

        // --- D. Flashlight / Senter ---
        if (Regex("(?:(?:nyala(?:kan|in)?|hidup(?:kan|in)?|idup(?:kan|in)?|aktif(?:kan|in)?|buka|turn on|enable).*?(?:senter|flashlight|torch|lampu flash)|(?:senter|flashlight|torch)\\s+(?:nyala|hidup|on|aktif))").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.TORCH_ON, label = "Turn flashlight on")
            )
        }
        if (Regex("(?:(?:mati(?:kan|in)?|tutup|nonaktif(?:kan|in)?|padam(?:kan|in)?|turn off|disable).*?(?:senter|flashlight|torch|lampu flash)|(?:senter|flashlight|torch)\\s+(?:mati|off))").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.TORCH_OFF, label = "Turn flashlight off")
            )
        }
        if (lower in setOf("senter", "flashlight", "torch", "toggle senter", "lampu senter")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.TORCH_TOGGLE, label = "Toggle flashlight")
            )
        }

        // --- E. Screenshot, Lock Screen, Split Screen, Quick Settings, Power Dialog, Auto-Rotate ---
        if (Regex("^(?:ambil\\s+|take\\s+)?(?:screenshot|ss|ss\\s+layar|tangkap\\s+layar|capture\\s+screen|foto\\s+layar)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.TAKE_SCREENSHOT, label = "Take screenshot")
            )
        }
        if (Regex("^(?:kunci\\s+layar|matikan\\s+layar|matiin\\s+layar|lock\\s+screen|kunci\\s+hp|tidurkan\\s+hp)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.LOCK_SCREEN, label = "Lock screen")
            )
        }
        if (Regex("^(?:buka\\s+|aktifkan\\s+|mode\\s+)?(?:split\\s+screen|layar\\s+belah|bagi\\s+layar)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.SPLIT_SCREEN, label = "Split screen")
            )
        }
        if (Regex("^(?:buka\\s+|turunkan\\s+)?(?:quick\\s+settings|panel\\s+cepat|kontrol\\s+cepat|panel\\s+atas)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.QUICK_SETTINGS, label = "Open quick settings")
            )
        }
        if (Regex("^(?:buka\\s+)?(?:menu\\s+power|menu\\s+daya|tombol\\s+power|power\\s+menu|matikan\\s+hp|restart\\s+hp|mulai\\s+ulang\\s+hp)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.POWER_DIALOG, label = "Open power menu")
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|aktif(?:kan|in)?|hidup(?:kan|in)?|enable)\\s+(?:rotasi\\s+otomatis|rotasi\\s+layar|auto\\s*rotate)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.ROTATION_ON, label = "Turn auto-rotate on")
            )
        }
        if (Regex("^(?:mati(?:kan|in)?|nonaktif(?:kan|in)?|kunci|disable|lock)\\s+(?:rotasi\\s+otomatis|rotasi\\s+layar|auto\\s*rotate)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.ROTATION_OFF, label = "Lock screen rotation")
            )
        }

        // --- E2. Clipboard & Camera Direct Modes & Calendar Events ---
        if (lower in setOf("baca clipboard", "isi clipboard", "cek clipboard", "lihat clipboard", "apa isi clipboard")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.CLIPBOARD_READ, label = "Read clipboard")
            )
        }
        if (lower in setOf("tempel", "paste", "tempel teks", "paste teks", "tempel clipboard")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.CLIPBOARD_PASTE, label = "Paste clipboard")
            )
        }
        val copyRegex = Regex("^(?:(?:tolong|coba|bisa)\\s+)*(?:salin|copy)\\s+(?:teks\\s+)?(.+)$", RegexOption.IGNORE_CASE)
        if ((lower.startsWith("salin ") || lower.startsWith("copy ")) && !lower.contains("layar")) {
            copyRegex.find(rawOriginal.trim())?.let { m ->
                val txt = m.groupValues[1].trim()
                if (txt.isNotEmpty()) {
                    return FastPathMatch(
                        AgentAction.DeviceControl(DeviceControlKind.CLIPBOARD_COPY, valueStr = txt, label = "Copy text")
                    )
                }
            }
        }

        if (lower in setOf("ambil foto", "buka kamera foto", "jepret foto", "foto sekarang")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_CAMERA_PHOTO, label = "Open photo camera")
            )
        }
        if (lower in setOf("rekam video", "buka kamera video", "ambil video", "mode video")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_CAMERA_VIDEO, label = "Open video camera")
            )
        }
        if (lower in setOf("foto selfie", "ambil selfie", "kamera depan", "buka kamera depan", "mode selfie")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_CAMERA_SELFIE, label = "Open selfie camera")
            )
        }

        val calRegex = Regex("^(?:buat|tambah(?:kan)?|catat)\\s+(?:jadwal|acara|event|agenda)\\s+(.+)$")
        calRegex.find(lower)?.let { m ->
            val rawRest = m.groupValues[1].trim()
            val timeInCal = Regex("\\s+(?:jam|pukul)\\s+(\\d{1,2})(?:[:.](\\d{2}))?(?:\\s*(pagi|siang|sore|malam|am|pm))?$").find(rawRest)
            val title = if (timeInCal != null) rawRest.removeRange(timeInCal.range).trim() else rawRest
            var hr = timeInCal?.groupValues?.get(1)?.toIntOrNull()
            val min = timeInCal?.groupValues?.get(2)?.toIntOrNull() ?: 0
            val period = timeInCal?.groupValues?.get(3).orEmpty()
            if (hr != null && hr in 0..23) {
                hr = when (period) {
                    "siang" -> if (hr in 1..4) hr + 12 else hr
                    "sore", "pm" -> if (hr in 1..11) hr + 12 else hr
                    "malam" -> when {
                        hr == 12 -> 0
                        hr in 1..11 -> hr + 12
                        else -> hr
                    }
                    "pagi", "am" -> if (hr == 12) 0 else hr
                    else -> hr
                }
            }
            if (title.isNotEmpty()) {
                return FastPathMatch(
                    AgentAction.DeviceControl(
                        kind = DeviceControlKind.CREATE_CALENDAR_EVENT,
                        valueInt = hr,
                        secondaryInt = min,
                        valueStr = title.replaceFirstChar { it.uppercase() },
                        label = "Create event \"$title\""
                    )
                )
            }
        }

        // --- F. Brightness Controls ---
        val brightSetRegex = Regex(
            "(?:(?:atur|set|setel|ubah)\\s+)?(?:kecerahan|brightness)(?:\\s+layar)?\\s*(?:ke|jadi|di|=)?\\s*(\\d{1,3})\\s*(?:%|persen|percent)?"
        )
        brightSetRegex.find(lower)?.let { m ->
            val pct = m.groupValues[1].toIntOrNull()
            if (pct != null) {
                return FastPathMatch(
                    AgentAction.DeviceControl(DeviceControlKind.BRIGHTNESS_SET, valueInt = pct.coerceIn(5, 100), label = "Brightness ${pct.coerceIn(5, 100)}%")
                )
            }
        }
        if (Regex("(?:(?:kecerahan|brightness|layar).*?(?:maksimal|penuh|full|max|paling terang))").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.BRIGHTNESS_SET, valueInt = 100, label = "Brightness 100%")
            )
        }
        if (Regex("(?:(?:kecerahan|brightness|layar).*?(?:minimum|min|paling redup|paling gelap))").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.BRIGHTNESS_SET, valueInt = 10, label = "Brightness 10%")
            )
        }
        if (Regex("(?:(?:terang(?:kan|in)?|cerah(?:kan|in)?|naik(?:kan|an|in)?|tambah(?:kan|in)?|increase|raise).*?(?:layar|kecerahan|brightness)|(?:kecerahan|brightness).*?(?:naik|up|terang))").containsMatchIn(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.BRIGHTNESS_UP, valueInt = 22, label = "Brighten screen")
            )
        }
        if (!lower.contains("mode gelap") && !lower.contains("dark mode") &&
            Regex("(?:(?:redup(?:kan|in)?|gelap(?:kan|in)?|turun(?:kan|in)?|kurang(?:i|in)?|lower|decrease|dim).*?(?:layar|kecerahan|brightness)|(?:kecerahan|brightness).*?(?:turun|down|redup))").containsMatchIn(lower)
        ) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.BRIGHTNESS_DOWN, valueInt = 22, label = "Dim screen")
            )
        }

        // --- G. Timer & Alarm (+ View Alarms/Timers) ---
        if (lower in setOf("lihat alarm", "daftar alarm", "cek alarm", "show alarms")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.SHOW_ALARMS, label = "Show alarms")
            )
        }
        if (lower in setOf("lihat timer", "daftar timer", "cek timer", "show timers")) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.SHOW_TIMERS, label = "Show timers")
            )
        }
        val timerRegex = Regex(
            "(?:pasang|set|setel|atur|mulai|buat|nyala(?:kan|in)?)?\\s*timer\\s+(?:selama\\s+|untuk\\s+)?(\\d+)\\s*(detik|second|seconds|menit|minute|minutes|jam|hour|hours)"
        )
        timerRegex.find(lower)?.let { m ->
            val amt = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = m.groupValues[2]
            val seconds = when {
                unit.startsWith("jam") || unit.startsWith("hour") -> amt * 3600
                unit.startsWith("menit") || unit.startsWith("minute") -> amt * 60
                else -> amt
            }
            if (seconds in 1..86400) {
                return FastPathMatch(
                    AgentAction.DeviceControl(DeviceControlKind.SET_TIMER, valueInt = seconds, label = "Timer $amt $unit")
                )
            }
        }

        if ((lower.contains("alarm") || lower.contains("bangunkan") || lower.contains("bangunin")) &&
            !Regex("\\b(?:hapus|matikan|matiin|batalkan|batal|nonaktif\\w*|delete|cancel|remove|off)\\b").containsMatchIn(lower)
        ) {
            val alarmRegex = Regex("(?:jam|pukul|at)?\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(pagi|siang|sore|malam|am|pm)?")
            val match = alarmRegex.findAll(lower).firstOrNull { it.groupValues[1].isNotBlank() }
            if (match != null) {
                var hour = match.groupValues[1].toIntOrNull() ?: -1
                val minute = match.groupValues[2].toIntOrNull() ?: 0
                val period = match.groupValues[3]
                if (hour in 0..23 && minute in 0..59) {
                    hour = when (period) {
                        "siang" -> if (hour in 1..4) hour + 12 else hour
                        "sore", "pm" -> if (hour in 1..11) hour + 12 else hour
                        "malam" -> when {
                            hour == 12 -> 0
                            hour in 1..11 -> hour + 12
                            else -> hour
                        }
                        "pagi", "am" -> if (hour == 12) 0 else hour
                        else -> hour
                    }
                    val hh = hour.toString().padStart(2, '0')
                    val mm = minute.toString().padStart(2, '0')
                    return FastPathMatch(
                        AgentAction.DeviceControl(
                            kind = DeviceControlKind.SET_ALARM,
                            valueInt = hour,
                            secondaryInt = minute,
                            label = "Set alarm $hh:$mm"
                        )
                    )
                }
            }
        }

        // --- H. Wi-Fi / Bluetooth / NFC Panels & Smart Toggle Hybrid Handoff ---
        if (Regex("^(?:buka\\s+)?(?:panel\\s+)?(?:wi-?fi|internet)$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_WIFI_PANEL, label = "Open Wi-Fi panel")
            )
        }
        if (Regex("^(?:buka\\s+)?panel\\s+nfc$").matches(lower)) {
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.OPEN_NFC_PANEL, label = "Open NFC panel")
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|hidup(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|turn on|turn off)\\s+(?:wi-?fi|internet)$").matches(lower)) {
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_WIFI_PANEL, label = "Open Wi-Fi panel"),
                shouldContinueToCloudAfter = true
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|hidup(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|turn on|turn off)\\s+bluetooth$").matches(lower)) {
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_BLUETOOTH_SETTINGS, label = "Open Bluetooth settings"),
                shouldContinueToCloudAfter = true
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|ubah\\s+ke)?\\s*(?:mode\\s+gelap|dark\\s+mode|mode\\s+terang|light\\s+mode)(?:\\s+layar)?$").matches(lower)) {
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_DISPLAY_SETTINGS, label = "Open display settings"),
                shouldContinueToCloudAfter = true
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|turn on|turn off)\\s+(?:mode\\s+pesawat|airplane\\s+mode)$").matches(lower)) {
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_AIRPLANE_SETTINGS, label = "Open airplane mode"),
                shouldContinueToCloudAfter = true
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|buka)\\s+hotspot$").matches(lower)) {
            val isToggle = !lower.startsWith("buka ")
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_HOTSPOT_SETTINGS, label = "Open hotspot settings"),
                shouldContinueToCloudAfter = isToggle
            )
        }
        if (Regex("^(?:nyala(?:kan|in)?|aktif(?:kan|in)?|mati(?:kan|in)?|nonaktif(?:kan|in)?|buka)?\\s*(?:mode\\s+)?(?:jangan\\s+ganggu|do\\s+not\\s+disturb|dnd)$").matches(lower)) {
            return FastPathMatch(
                action = AgentAction.DeviceControl(DeviceControlKind.OPEN_DND_SETTINGS, label = "Open Do Not Disturb"),
                shouldContinueToCloudAfter = !lower.startsWith("buka ")
            )
        }

        // --- I. Safe Dialer Pre-fill ("telepon 08123456789") ---
        val dialRegex = Regex("^(?:telepon|telpon|telfon|hubungi|call|dial)\\s+([+\\d][\\d\\s-]{5,})$")
        dialRegex.find(lower)?.let { m ->
            val num = m.groupValues[1].trim()
            return FastPathMatch(
                AgentAction.DeviceControl(DeviceControlKind.DIAL_NUMBER, valueStr = num, label = "Call $num")
            )
        }

        return null
    }

    private fun normalizeIndonesianPhone(raw: String): String {
        val clean = raw.filter { it.isDigit() }
        return when {
            clean.startsWith("0") -> "62" + clean.drop(1)
            clean.startsWith("62") -> clean
            else -> clean
        }
    }

    private fun extractAudioStream(lower: String): String {
        return when {
            lower.contains("dering") || lower.contains("ring") || lower.contains("nada") -> "ring"
            lower.contains("alarm") -> "alarm"
            lower.contains("telepon") || lower.contains("call") -> "call"
            lower.contains("notif") -> "notification"
            else -> "media"
        }
    }

    private fun extractStepCount(lower: String): Int {
        val explicit = Regex("\\b([1-6])\\s*(?:tingkat|kali|step|level|bar)?\\b").find(lower)?.groupValues?.get(1)?.toIntOrNull()
        return when {
            explicit != null -> explicit
            lower.contains("dikit") || lower.contains("sedikit") || lower.contains("pelan-pelan") -> 1
            lower.contains("banyak") || lower.contains("jauh") || lower.contains("banget") -> 4
            else -> 2
        }
    }

    private fun hasMultiStepConjunction(lower: String): Boolean {
        val chainMarkers = listOf(
            " lalu ", " kemudian ", " terus ", " trus ", " sambil ", " setelah itu ", " habis itu ",
            " and then ", " then ", " and "
        )
        if (chainMarkers.any { lower.contains(it) }) return true
        return Regex("\\bdan\\s+(?:buka|cari|ketik|tulis|kirim|balas|putar|mainkan|play|scroll|geser|pilih|klik|ketuk|pencet|nyalakan|matikan|naikkan|turunkan|atur)\\b")
            .containsMatchIn(lower)
    }

    private val complexWordRegex = Regex(
        "\\b(?:compare|bandingkan|rangkum|summarize|jelaskan|explain|rekomendasi|recommend|" +
            "termurah|cheapest|terbaik|best|kenapa|mengapa|apakah|berapa|apa\\s+itu|what|which|how|" +
            "buatkan|tolong\\s+cek|cari\\s+tahu|kirim\\s+pesan\\s+ke|balas)\\b"
    )

    private fun looksComplexOrAnalytical(lower: String): Boolean {
        return lower.length > 75 || complexWordRegex.containsMatchIn(lower) || lower.contains("?")
    }

    private fun findBestUiNodeMatch(query: String, nodes: List<UiNode>): UiNode? {
        val q = query.lowercase(Locale.ROOT).trim()
        var bestNode: UiNode? = null
        var bestScore = 0f

        for (node in nodes) {
            val candidates = listOf(node.text, node.contentDescription)
                .map { it.lowercase(Locale.ROOT).trim() }
                .filter { it.isNotEmpty() }
            if (candidates.isEmpty()) continue

            for (c in candidates) {
                val score = when {
                    c == q -> 1.0f
                    c.startsWith(q) && q.length >= 3 -> 0.88f
                    c.contains(q) && q.length >= 3 -> 0.78f
                    q.contains(c) && c.length >= 4 -> 0.72f
                    else -> 0f
                }
                val boosted = if (node.isClickable || node.isEditable) score + 0.08f else score
                if (boosted > bestScore) {
                    bestScore = boosted
                    bestNode = node
                }
            }
        }
        return if (bestScore >= 0.78f) bestNode else null
    }
}
