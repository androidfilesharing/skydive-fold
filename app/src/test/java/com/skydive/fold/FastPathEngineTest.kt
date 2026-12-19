package com.skydive.fold

import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.DeepIntentKind
import com.skydive.fold.core.routing.DeviceControlKind
import com.skydive.fold.core.routing.FastPathEngine
import com.skydive.fold.core.routing.SystemKeyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPathEngineTest {

    private val sampleNodes = listOf(
        UiNode(
            somId = 1,
            text = "Photos",
            role = "Btn",
            isClickable = true,
            boundsPx = NodeRect(40, 200, 300, 300),
            boundsNorm = NodeRect(37, 80, 277, 120)
        ),
        UiNode(
            somId = 2,
            text = "Bayar Sekarang",
            role = "Btn",
            isClickable = true,
            boundsPx = NodeRect(40, 2100, 1000, 2240),
            boundsNorm = NodeRect(37, 833, 925, 888)
        ),
        UiNode(
            somId = 3,
            text = "",
            contentDescription = "Search",
            role = "Input",
            isEditable = true,
            isClickable = true,
            boundsPx = NodeRect(60, 100, 960, 190),
            boundsNorm = NodeRect(55, 40, 888, 75)
        )
    )

    @Test
    fun matchesIndonesianSystemBackAndScroll() {
        val back = FastPathEngine.tryMatch("kembali", emptyList(), AgentMode.ACTION)
        assertNotNull(back)
        assertEquals(SystemKeyAction.BACK, (back!!.action as AgentAction.SystemKey).key)
    }

    @Test
    fun matchesMapsDeepSearchIntent() {
        val m = FastPathEngine.tryMatch("cari kopi terdekat di maps", emptyList(), AgentMode.ACTION)
        assertNotNull(m)
        val intent = m!!.action as AgentAction.LaunchDeepIntent
        assertEquals(DeepIntentKind.MAPS_SEARCH, intent.intentKind)
        assertEquals("kopi terdekat", intent.queryOrUri)
    }

    @Test
    fun matchesDirectUiNodeAndFlagsSensitivePayment() {
        val safeTap = FastPathEngine.tryMatch("klik photos", sampleNodes, AgentMode.ACTION)
        assertNotNull(safeTap)
        val safeAction = safeTap!!.action as AgentAction.TapNode
        assertEquals(1, safeAction.somId)
        assertTrue(!safeAction.isSensitive)

        val payTap = FastPathEngine.tryMatch("klik bayar sekarang", sampleNodes, AgentMode.ACTION)
        assertNotNull(payTap)
        val payAction = payTap!!.action as AgentAction.TapNode
        assertEquals(2, payAction.somId)
        assertTrue(payAction.isSensitive)
    }

    @Test
    fun guidanceModeProducesHighlightInsteadOfTap() {
        val guide = FastPathEngine.tryMatch("tunjukkan photos", sampleNodes, AgentMode.GUIDANCE)
        assertNotNull(guide)
        assertTrue(guide!!.action is AgentAction.GuideHighlight)
    }

    @Test
    fun routesComplexMultiStepCommandsToAiBrain() {
        val complex = FastPathEngine.tryMatch(
            "Bandingkan harga kopi di Tokopedia lalu kirim rangkumannya ke WA Budi",
            sampleNodes,
            AgentMode.ACTION
        )
        assertNull(complex)
    }

    @Test
    fun sensitiveGuardFlagsFinancialAndDeleteButNotComposeFab() {
        assertTrue(FastPathEngine.isSensitiveLabel("Bayar Sekarang"))
        assertTrue(FastPathEngine.isSensitiveLabel("Transfer Rp 250.000"))
        assertTrue(FastPathEngine.isSensitiveLabel("Hapus Akun Permanen"))
        assertTrue(FastPathEngine.isSensitiveLabel("Checkout"))
        // Compose FAB or general nav buttons should NOT hard-block before LLM flags final Publish
        assertTrue(!FastPathEngine.isSensitiveLabel("Posting"))
        assertTrue(!FastPathEngine.isSensitiveLabel("Kirim"))
        assertTrue(!FastPathEngine.isSensitiveLabel("Putar"))
    }

    @Test
    fun matchesAllVolumeAndRingerControlsIncludingIndonesianTyposAndSlang() {
        fun assertCtrl(cmd: String, expectedKind: DeviceControlKind, expectedVal: Int? = null, expectedStr: String? = null) {
            val match = FastPathEngine.tryMatch(cmd, emptyList(), AgentMode.ACTION)
            assertNotNull("Expected match for '$cmd'", match)
            val ctrl = match!!.action as AgentAction.DeviceControl
            assertEquals("Wrong kind for '$cmd'", expectedKind, ctrl.kind)
            if (expectedVal != null) assertEquals("Wrong valueInt for '$cmd'", expectedVal, ctrl.valueInt)
            if (expectedStr != null) assertEquals("Wrong valueStr for '$cmd'", expectedStr, ctrl.valueStr)
        }

        // Exact user phrasing + typos + slang
        assertCtrl("naikan volume", DeviceControlKind.VOLUME_UP, expectedVal = 2, expectedStr = "media")
        assertCtrl("tolong naikkan volume dong", DeviceControlKind.VOLUME_UP, expectedVal = 2)
        assertCtrl("besarin suara dikit ya", DeviceControlKind.VOLUME_UP, expectedVal = 1)
        assertCtrl("naikkan volume 4 tingkat", DeviceControlKind.VOLUME_UP, expectedVal = 4)
        assertCtrl("volume naik", DeviceControlKind.VOLUME_UP)
        assertCtrl("kecilkan suara", DeviceControlKind.VOLUME_DOWN, expectedVal = 2)
        assertCtrl("turunin volume dering", DeviceControlKind.VOLUME_DOWN, expectedStr = "ring")
        assertCtrl("pelanin suara dong", DeviceControlKind.VOLUME_DOWN)
        assertCtrl("atur volume ke 80%", DeviceControlKind.VOLUME_SET, expectedVal = 80)
        assertCtrl("naikan volume ke 75 persen", DeviceControlKind.VOLUME_SET, expectedVal = 75)
        assertCtrl("volume full", DeviceControlKind.VOLUME_SET, expectedVal = 100)
        assertCtrl("volume setengah", DeviceControlKind.VOLUME_SET, expectedVal = 50)
        assertCtrl("volume 0", DeviceControlKind.VOLUME_SET, expectedVal = 0)
        assertCtrl("matikan suara", DeviceControlKind.VOLUME_MUTE)
        assertCtrl("nyalakan suara", DeviceControlKind.VOLUME_UNMUTE)
        assertCtrl("mode getar", DeviceControlKind.RINGER_VIBRATE)
        assertCtrl("mode senyap", DeviceControlKind.RINGER_SILENT)
        assertCtrl("mode dering", DeviceControlKind.RINGER_NORMAL)
    }

    @Test
    fun matchesMediaTorchScreenBrightnessAlarmTimerAndStatusControls() {
        fun assertCtrl(cmd: String, expectedKind: DeviceControlKind, expectedVal: Int? = null, expectedSec: Int? = null, continueCloud: Boolean = false) {
            val match = FastPathEngine.tryMatch(cmd, emptyList(), AgentMode.ACTION)
            assertNotNull("Expected match for '$cmd'", match)
            assertEquals("Wrong continueCloud for '$cmd'", continueCloud, match!!.shouldContinueToCloudAfter)
            val ctrl = match.action as AgentAction.DeviceControl
            assertEquals("Wrong kind for '$cmd'", expectedKind, ctrl.kind)
            if (expectedVal != null) assertEquals("Wrong valueInt for '$cmd'", expectedVal, ctrl.valueInt)
            if (expectedSec != null) assertEquals("Wrong secondaryInt for '$cmd'", expectedSec, ctrl.secondaryInt)
        }

        // Media playback
        assertCtrl("pause lagu", DeviceControlKind.MEDIA_PLAY_PAUSE)
        assertCtrl("lanjutkan musik dong", DeviceControlKind.MEDIA_PLAY_PAUSE)
        assertCtrl("lagu berikutnya", DeviceControlKind.MEDIA_NEXT)
        assertCtrl("skip lagu ya", DeviceControlKind.MEDIA_NEXT)
        assertCtrl("lagu sebelumnya", DeviceControlKind.MEDIA_PREVIOUS)

        // Flashlight
        assertCtrl("nyalain senter dong", DeviceControlKind.TORCH_ON)
        assertCtrl("matikan senter", DeviceControlKind.TORCH_OFF)
        assertCtrl("senter", DeviceControlKind.TORCH_TOGGLE)

        // Screen & hardware
        assertCtrl("ambil screenshot", DeviceControlKind.TAKE_SCREENSHOT)
        assertCtrl("ss layar", DeviceControlKind.TAKE_SCREENSHOT)
        assertCtrl("kunci layar", DeviceControlKind.LOCK_SCREEN)
        assertCtrl("layar belah", DeviceControlKind.SPLIT_SCREEN)
        assertCtrl("buka panel cepat", DeviceControlKind.QUICK_SETTINGS)

        // Brightness
        assertCtrl("terangkan layar", DeviceControlKind.BRIGHTNESS_UP)
        assertCtrl("redupkan layar", DeviceControlKind.BRIGHTNESS_DOWN)
        assertCtrl("atur kecerahan 70%", DeviceControlKind.BRIGHTNESS_SET, expectedVal = 70)
        assertCtrl("layar paling terang", DeviceControlKind.BRIGHTNESS_SET, expectedVal = 100)

        // Timer & Alarm
        assertCtrl("pasang timer 5 menit", DeviceControlKind.SET_TIMER, expectedVal = 300)
        assertCtrl("set timer 45 detik", DeviceControlKind.SET_TIMER, expectedVal = 45)
        assertCtrl("pasang alarm jam 6 pagi", DeviceControlKind.SET_ALARM, expectedVal = 6, expectedSec = 0)
        assertCtrl("bangunkan aku jam 5.30 sore", DeviceControlKind.SET_ALARM, expectedVal = 17, expectedSec = 30)
        assertCtrl("set alarm 07:15", DeviceControlKind.SET_ALARM, expectedVal = 7, expectedSec = 15)

        // Status queries
        assertCtrl("jam berapa sekarang", DeviceControlKind.GET_TIME_DATE)
        assertCtrl("tanggal berapa hari ini", DeviceControlKind.GET_TIME_DATE)
        assertCtrl("baterai tinggal berapa", DeviceControlKind.GET_BATTERY_STATUS)
        assertCtrl("volume berapa sekarang", DeviceControlKind.GET_VOLUME_STATUS)

        // Hybrid Wi-Fi / Bluetooth toggle handoff
        assertCtrl("nyalakan wifi", DeviceControlKind.OPEN_WIFI_PANEL, continueCloud = true)
        assertCtrl("matikan bluetooth", DeviceControlKind.OPEN_BLUETOOTH_SETTINGS, continueCloud = true)

        // Dialer & Google Web Search
        assertCtrl("telepon 08123456789", DeviceControlKind.DIAL_NUMBER)
        val g = FastPathEngine.tryMatch("googling resep nasi goreng", emptyList(), AgentMode.ACTION)
        assertNotNull(g)
        assertEquals(DeepIntentKind.WEB_SEARCH, (g!!.action as AgentAction.LaunchDeepIntent).intentKind)
        assertEquals("resep nasi goreng", (g.action as AgentAction.LaunchDeepIntent).queryOrUri)
    }

    @Test
    fun matchesInstantCalculatorUnitConversionsAndExtendedPhoneControls() {
        // Instant Rp 0 Math & Unit Conversions
        val calc1 = FastPathEngine.tryMatch("hitung 150000 kali 15", emptyList(), AgentMode.ACTION)
        assertNotNull(calc1)
        assertEquals(DeviceControlKind.QUICK_CALCULATE, (calc1!!.action as AgentAction.DeviceControl).kind)
        assertTrue((calc1.action as AgentAction.DeviceControl).valueStr!!.contains("2,250,000"))

        val calc2 = FastPathEngine.tryMatch("berapa 250 ribu dibagi 4", emptyList(), AgentMode.ACTION)
        assertNotNull(calc2)
        assertTrue((calc2!!.action as AgentAction.DeviceControl).valueStr!!.contains("62,500"))

        val pct = FastPathEngine.tryMatch("18 persen dari 450000", emptyList(), AgentMode.ACTION)
        assertNotNull(pct)
        assertTrue((pct!!.action as AgentAction.DeviceControl).valueStr!!.contains("81,000"))

        val km = FastPathEngine.tryMatch("konversi 5 kilometer ke meter", emptyList(), AgentMode.ACTION)
        assertNotNull(km)
        assertTrue((km!!.action as AgentAction.DeviceControl).valueStr!!.contains("5,000 m"))

        val temp = FastPathEngine.tryMatch("212 fahrenheit ke celcius", emptyList(), AgentMode.ACTION)
        assertNotNull(temp)
        assertTrue((temp!!.action as AgentAction.DeviceControl).valueStr!!.contains("100 °C"))

        val data = FastPathEngine.tryMatch("2 gb ke mb", emptyList(), AgentMode.ACTION)
        assertNotNull(data)
        assertTrue((data!!.action as AgentAction.DeviceControl).valueStr!!.contains("2,048 MB"))

        // Storage, Network, Clipboard, Camera, Calendar, Power, Rotation, Alarms List
        assertEquals(
            DeviceControlKind.GET_STORAGE_STATUS,
            (FastPathEngine.tryMatch("cek penyimpanan", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.GET_NETWORK_STATUS,
            (FastPathEngine.tryMatch("lagi pakai wifi atau data", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        val copy = FastPathEngine.tryMatch("salin Halo Skydive Fold", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl
        assertEquals(DeviceControlKind.CLIPBOARD_COPY, copy.kind)
        assertEquals("Halo Skydive Fold", copy.valueStr)

        assertEquals(
            DeviceControlKind.CLIPBOARD_READ,
            (FastPathEngine.tryMatch("baca clipboard", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.CLIPBOARD_PASTE,
            (FastPathEngine.tryMatch("tempel teks", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.OPEN_CAMERA_SELFIE,
            (FastPathEngine.tryMatch("foto selfie", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.OPEN_CAMERA_VIDEO,
            (FastPathEngine.tryMatch("rekam video", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        val cal = FastPathEngine.tryMatch("buat jadwal rapat proyek jam 2 siang", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl
        assertEquals(DeviceControlKind.CREATE_CALENDAR_EVENT, cal.kind)
        assertEquals(14, cal.valueInt)
        assertEquals("Rapat proyek", cal.valueStr)

        assertEquals(
            DeviceControlKind.POWER_DIALOG,
            (FastPathEngine.tryMatch("menu power", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.ROTATION_ON,
            (FastPathEngine.tryMatch("nyalakan rotasi otomatis", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.ROTATION_OFF,
            (FastPathEngine.tryMatch("kunci rotasi layar", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )
        assertEquals(
            DeviceControlKind.SHOW_ALARMS,
            (FastPathEngine.tryMatch("lihat alarm", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl).kind
        )

        // Hybrid Dark Mode, Airplane Mode, Hotspot, DND
        val dark = FastPathEngine.tryMatch("nyalakan mode gelap", emptyList(), AgentMode.ACTION)!!
        assertEquals(DeviceControlKind.OPEN_DISPLAY_SETTINGS, (dark.action as AgentAction.DeviceControl).kind)
        assertTrue(dark.shouldContinueToCloudAfter)

        val air = FastPathEngine.tryMatch("nyalakan mode pesawat", emptyList(), AgentMode.ACTION)!!
        assertEquals(DeviceControlKind.OPEN_AIRPLANE_SETTINGS, (air.action as AgentAction.DeviceControl).kind)
        assertTrue(air.shouldContinueToCloudAfter)

        val hs = FastPathEngine.tryMatch("nyalakan hotspot", emptyList(), AgentMode.ACTION)!!
        assertEquals(DeviceControlKind.OPEN_HOTSPOT_SETTINGS, (hs.action as AgentAction.DeviceControl).kind)
        assertTrue(hs.shouldContinueToCloudAfter)

        // Direct WA by phone, SMS, Email, Share, Maps Navigation, Play Store, Spotify search
        val wa = FastPathEngine.tryMatch("kirim wa ke 08123456789 bilang halo bro", emptyList(), AgentMode.ACTION)!!.action as AgentAction.LaunchDeepIntent
        assertEquals(DeepIntentKind.WHATSAPP_CHAT, wa.intentKind)
        assertTrue(wa.queryOrUri.startsWith("https://wa.me/628123456789?text="))

        val sms = FastPathEngine.tryMatch("kirim sms ke 08123456789 bilang saya otw", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl
        assertEquals(DeviceControlKind.SEND_SMS, sms.kind)
        assertEquals("08123456789|saya otw", sms.valueStr)

        val email = FastPathEngine.tryMatch("kirim email ke budi@gmail.com subjek laporan bulanan", emptyList(), AgentMode.ACTION)!!.action as AgentAction.DeviceControl
        assertEquals(DeviceControlKind.COMPOSE_EMAIL, email.kind)
        assertTrue(email.valueStr!!.startsWith("budi@gmail.com|laporan bulanan|"))

        val nav = FastPathEngine.tryMatch("arahkan ke bandara soekarno hatta", emptyList(), AgentMode.ACTION)!!.action as AgentAction.LaunchDeepIntent
        assertEquals(DeepIntentKind.MAPS_NAVIGATION, nav.intentKind)
        assertEquals("bandara soekarno hatta", nav.queryOrUri)

        val ps = FastPathEngine.tryMatch("cari aplikasi capcut di play store", emptyList(), AgentMode.ACTION)!!.action as AgentAction.LaunchDeepIntent
        assertEquals(DeepIntentKind.PLAY_STORE_SEARCH, ps.intentKind)
        assertEquals("capcut", ps.queryOrUri)

        val sp = FastPathEngine.tryMatch("cari coldplay di spotify", emptyList(), AgentMode.ACTION)!!.action as AgentAction.LaunchDeepIntent
        assertEquals(DeepIntentKind.SPOTIFY_SEARCH, sp.intentKind)
        assertEquals("coldplay", sp.queryOrUri)
    }

    @Test
    fun deviceControlsNeverHijackMultiStepOrAppSearchCommands() {
        val shouldRouteToAi = listOf(
            "naikan volume lalu buka youtube",
            "cari lampu senter di tokopedia",
            "putar lagu naik naik ke puncak gunung di youtube",
            "mainkan lagu teratas di spotify",
            "posting di x aku sedang mengembangkan skydive di android",
            "buka instagram lalu cari akun openai",
            "jelaskan singkat bedanya ram lpddr5 dan lpddr5x",
            "buka kalkulator hitung 150000 kali 15",
            "kirim wa ke budi bilang halo",
            "ringkas layar ini"
        )
        for (cmd in shouldRouteToAi) {
            val match = FastPathEngine.tryMatch(cmd, emptyList(), AgentMode.ACTION)
            assertNull("Command '$cmd' must route to AI brain, not Fast-Path ($match)", match)
        }
    }
}
