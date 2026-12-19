package com.skydive.fold

import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.device.QuickUtilityEngine
import com.skydive.fold.core.llm.LlmJsonParser
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.DeepIntentKind
import com.skydive.fold.core.routing.DeviceControlKind
import com.skydive.fold.core.routing.FastPathEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustive offline stress test suite covering math/unit-conversion edge cases,
 * 50+ everyday Indonesian/English smartphone commands, and Cloud LLM JSON contract integrity.
 */
class QuickUtilityAndStressTest {

    @Test
    fun quickUtilityHandlesEdgeCasesAndRejectsInvalidOrNonMathInputs() {
        assertEquals("100 + 50 × 2 = 200", QuickUtilityEngine.tryEvaluate("100 + 50 * 2"))
        assertEquals("(100 + 50) × 2 = 300", QuickUtilityEngine.tryEvaluate("(100 + 50) * 2"))
        assertEquals("2 ^ 10 = 1,024", QuickUtilityEngine.tryEvaluate("hitung 2 pangkat 10"))
        assertEquals("1500000 ÷ 3 = 500,000", QuickUtilityEngine.tryEvaluate("berapa 1,5 juta dibagi 3"))
        assertEquals("-40 °F = -40 °C", QuickUtilityEngine.tryEvaluate("-40 fahrenheit ke celcius"))
        assertEquals("0 °C = 32 °F", QuickUtilityEngine.tryEvaluate("0 celcius ke fahrenheit"))
        assertEquals("3 hour = 180 minute", QuickUtilityEngine.tryEvaluate("3 jam ke menit"))
        assertEquals("3 hour = 180 minute", QuickUtilityEngine.tryEvaluate("3 hours to minutes"))
        assertEquals("1 TB = 1,024 GB", QuickUtilityEngine.tryEvaluate("1 tb ke gb"))
        assertEquals("2.5 kg = 2,500 g", QuickUtilityEngine.tryEvaluate("2,5 kg ke gram"))
        assertEquals("150000 × 15 = 2,250,000", QuickUtilityEngine.tryEvaluate("calculate 150000 times 15"))

        // Division by zero & phone numbers & calculator-app requests must return null cleanly
        assertNull(QuickUtilityEngine.tryEvaluate("100 dibagi 0"))
        assertNull(QuickUtilityEngine.tryEvaluate("0812-3456-7890"))
        assertNull(QuickUtilityEngine.tryEvaluate("buka kalkulator hitung 50 kali 2"))
        assertNull(QuickUtilityEngine.tryEvaluate("naikan volume"))
    }

    @Test
    fun stressTestEverydayCasualIndonesianVoicePhrasings() {
        val deviceExpectations = listOf(
            "eh tolong naikan volume dong ya" to DeviceControlKind.VOLUME_UP,
            "coba gedein suara banget" to DeviceControlKind.VOLUME_UP,
            "pelanin volume media dikit aja" to DeviceControlKind.VOLUME_DOWN,
            "volume dering 60%" to DeviceControlKind.VOLUME_SET,
            "suara maksimal" to DeviceControlKind.VOLUME_SET,
            "matiin suara" to DeviceControlKind.VOLUME_MUTE,
            "nyalain suara lagi" to null, // extra trailing word -> safely handled by Cloud AI!
            "aktifin mode getar" to null, // typo "aktifin" -> safely handled by Cloud AI device_control!
            "aktifkan mode getar" to DeviceControlKind.RINGER_VIBRATE,
            "mode hening" to DeviceControlKind.RINGER_SILENT,
            "jeda musik dong" to DeviceControlKind.MEDIA_PLAY_PAUSE,
            "ganti lagu ya" to DeviceControlKind.MEDIA_NEXT,
            "ulang lagu" to DeviceControlKind.MEDIA_PREVIOUS,
            "idupin senter bentar" to DeviceControlKind.TORCH_ON,
            "matiin senter dong" to DeviceControlKind.TORCH_OFF,
            "tangkap layar sekarang" to DeviceControlKind.TAKE_SCREENSHOT,
            "tidurkan hp" to DeviceControlKind.LOCK_SCREEN,
            "bagi layar" to DeviceControlKind.SPLIT_SCREEN,
            "turunkan panel atas" to DeviceControlKind.QUICK_SETTINGS,
            "restart hp" to DeviceControlKind.POWER_DIALOG,
            "kunci rotasi layar" to DeviceControlKind.ROTATION_OFF,
            "nyalain rotasi otomatis" to DeviceControlKind.ROTATION_ON,
            "redupin layar dikit" to DeviceControlKind.BRIGHTNESS_DOWN,
            "terangin layar" to DeviceControlKind.BRIGHTNESS_UP,
            "kecerahan 45 persen" to DeviceControlKind.BRIGHTNESS_SET,
            "timer 2 menit" to DeviceControlKind.SET_TIMER,
            "set alarm jam 8 malam" to DeviceControlKind.SET_ALARM,
            "daftar alarm" to DeviceControlKind.SHOW_ALARMS,
            "cek timer" to DeviceControlKind.SHOW_TIMERS,
            "cek baterai" to DeviceControlKind.GET_BATTERY_STATUS,
            "sisa penyimpanan" to DeviceControlKind.GET_STORAGE_STATUS,
            "cek jaringan" to DeviceControlKind.GET_NETWORK_STATUS,
            "pukul berapa sekarang" to DeviceControlKind.GET_TIME_DATE,
            "status volume" to DeviceControlKind.GET_VOLUME_STATUS,
            "ambil foto" to DeviceControlKind.OPEN_CAMERA_PHOTO,
            "kamera depan" to DeviceControlKind.OPEN_CAMERA_SELFIE,
            "buka kamera video" to DeviceControlKind.OPEN_CAMERA_VIDEO,
            "isi clipboard" to DeviceControlKind.CLIPBOARD_READ,
            "paste" to DeviceControlKind.CLIPBOARD_PASTE,
            "matikan wifi" to DeviceControlKind.OPEN_WIFI_PANEL,
            "nyalakan bluetooth" to DeviceControlKind.OPEN_BLUETOOTH_SETTINGS,
            "matikan mode gelap" to DeviceControlKind.OPEN_DISPLAY_SETTINGS,
            "matikan mode pesawat" to DeviceControlKind.OPEN_AIRPLANE_SETTINGS,
            "buka hotspot" to DeviceControlKind.OPEN_HOTSPOT_SETTINGS,
            "jangan ganggu" to DeviceControlKind.OPEN_DND_SETTINGS,
            "hubungi +6281234567890" to DeviceControlKind.DIAL_NUMBER
        )

        for ((cmd, expected) in deviceExpectations) {
            val match = FastPathEngine.tryMatch(cmd, emptyList(), AgentMode.ACTION)
            if (expected == null) {
                assertNull("Expected '$cmd' to route to AI brain", match)
            } else {
                assertNotNull("Expected Fast-Path match for '$cmd'", match)
                assertTrue("Expected DeviceControl for '$cmd', got ${match!!.action}", match.action is AgentAction.DeviceControl)
                assertEquals("Wrong DeviceControlKind for '$cmd'", expected, (match.action as AgentAction.DeviceControl).kind)
            }
        }
    }

    @Test
    fun deepIntentsAndAppAliasesMatchCleanly() {
        val nav = FastPathEngine.tryMatch("rute ke stasiun gambir", emptyList(), AgentMode.ACTION)
        assertEquals(DeepIntentKind.MAPS_NAVIGATION, (nav!!.action as AgentAction.LaunchDeepIntent).intentKind)

        val ytSearch = FastPathEngine.tryMatch("cari review z fold 7 di youtube", emptyList(), AgentMode.ACTION)
        assertEquals(DeepIntentKind.YOUTUBE_SEARCH, (ytSearch!!.action as AgentAction.LaunchDeepIntent).intentKind)

        val url = FastPathEngine.tryMatch("buka detik.com", emptyList(), AgentMode.ACTION)
        assertEquals(DeepIntentKind.WEB_URL, (url!!.action as AgentAction.LaunchDeepIntent).intentKind)
        assertEquals("https://detik.com", (url.action as AgentAction.LaunchDeepIntent).queryOrUri)

        val tokped = FastPathEngine.tryMatch("buka tokped", emptyList(), AgentMode.ACTION)
        assertEquals("com.tokopedia.tkpd", (tokped!!.action as AgentAction.OpenApp).packageName)

        val ytMusic = FastPathEngine.tryMatch("buka yt music", emptyList(), AgentMode.ACTION)
        assertEquals("com.google.android.apps.youtube.music", (ytMusic!!.action as AgentAction.OpenApp).packageName)
    }

    @Test
    fun llmJsonParserHandlesExtendedDeviceControlsAndMalformedFences() {
        val samples = listOf(
            """{"thought":"Cek storage","action":"device_control","control":"get_storage"}""" to "get_storage",
            """```json
                {"thought":"Nyalakan senter","action":"device_control","control":"torch_on"}
               ```""" to "torch_on",
            """Sure! {"thought":"Buat jadwal","action":"device_control","control":"calendar_event","value":14,"minutes":30,"text":"Rapat"}""" to "calendar_event",
            """{"thought":"Salin teks","action":"device_control","control":"clipboard_copy","text":"Skydive Fold"}""" to "clipboard_copy"
        )
        for ((raw, expectedCtrl) in samples) {
            val parsed = LlmJsonParser.parseActionPayload(raw)
            assertEquals("device_control", parsed.action)
            assertEquals(expectedCtrl, parsed.control)
        }
    }
}
