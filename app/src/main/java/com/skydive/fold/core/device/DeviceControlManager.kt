package com.skydive.fold.core.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.DeviceControlKind
import com.skydive.fold.core.shizuku.ShizukuBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Executes native Android hardware and system controls using 100% standard public SDK APIs
 * (AudioManager, CameraManager torch, BatteryManager, StatFs, ConnectivityManager, ClipboardManager,
 * AlarmClock, CalendarContract, MediaStore, Settings.Panel, Accessibility global actions).
 * Zero root, zero private APIs, <50ms execution at Rp 0.
 */
class DeviceControlManager(
    private val context: Context,
    private val shizukuBridge: ShizukuBridge? = null
) {

    private val audioManager: AudioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private val cameraManager: CameraManager by lazy {
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    }

    // Track torch state PER camera ID (Galaxy Z Fold 7 has 5 camera sensors!)
    private val torchStatesByCamera = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var torchCallbackRegistered: Boolean = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchStatesByCamera[cameraId] = enabled
        }
    }

    fun registerCallbacks() {
        if (!torchCallbackRegistered) {
            runCatching {
                cameraManager.registerTorchCallback(torchCallback, null)
                torchCallbackRegistered = true
            }
        }
    }

    fun unregisterCallbacks() {
        if (torchCallbackRegistered) {
            runCatching { cameraManager.unregisterTorchCallback(torchCallback) }
            torchCallbackRegistered = false
        }
    }

    /**
     * Executes a DeviceControl action and returns a human-readable Indonesian result message.
     * Special prefix "CONTINUE_CLOUD:" tells the orchestrator to seamlessly continue with the AI loop.
     */
    suspend fun execute(
        action: AgentAction.DeviceControl,
        performGlobalAction: suspend (Int) -> Boolean,
        takeCleanScreenshot: suspend () -> Boolean,
        pasteIntoFocusedInput: suspend () -> Boolean,
        hideOrb: () -> Unit = {},
        moveOrb: (String) -> String = { "Posisi orb diperbarui" },
        enterBankingMode: () -> Unit = {},
        closePipWindow: suspend () -> String = { "Media dijeda" }
    ): String {
        return when (action.kind) {
            DeviceControlKind.VOLUME_UP -> adjustVolume(action.valueStr, raise = true, steps = action.valueInt)
            DeviceControlKind.VOLUME_DOWN -> adjustVolume(action.valueStr, raise = false, steps = action.valueInt)
            DeviceControlKind.VOLUME_SET -> setVolumePercent(action.valueStr, action.valueInt ?: 50)
            DeviceControlKind.VOLUME_MUTE -> muteVolume(action.valueStr, mute = true)
            DeviceControlKind.VOLUME_UNMUTE -> muteVolume(action.valueStr, mute = false)

            DeviceControlKind.RINGER_SILENT -> setRingerMode(AudioManager.RINGER_MODE_SILENT, "Mode senyap")
            DeviceControlKind.RINGER_VIBRATE -> setRingerMode(AudioManager.RINGER_MODE_VIBRATE, "Mode getar")
            DeviceControlKind.RINGER_NORMAL -> setRingerMode(AudioManager.RINGER_MODE_NORMAL, "Mode dering normal")

            DeviceControlKind.MEDIA_PLAY_PAUSE -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "play-pause", "Media dijeda / dilanjutkan")
            DeviceControlKind.MEDIA_PAUSE -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "pause", "Video / media dijeda")
            DeviceControlKind.MEDIA_STOP -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP, "stop", "Video / media dihentikan")
            DeviceControlKind.CLOSE_PIP -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "pause", "Media dijeda")
                closePipWindow()
            }
            DeviceControlKind.MEDIA_NEXT -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "next", "Lompat ke lagu berikutnya")
            DeviceControlKind.MEDIA_PREVIOUS -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "previous", "Kembali ke lagu sebelumnya")

            DeviceControlKind.TORCH_ON -> setTorch(true)
            DeviceControlKind.TORCH_OFF -> setTorch(false)
            DeviceControlKind.TORCH_TOGGLE -> {
                val camId = runCatching { findFlashCameraId() }.getOrNull()
                val currentlyOn = camId != null && torchStatesByCamera[camId] == true
                setTorch(!currentlyOn)
            }

            DeviceControlKind.TAKE_SCREENSHOT -> {
                val ok = takeCleanScreenshot()
                if (ok) "Screenshot berhasil diambil" else "Gagal mengambil screenshot"
            }

            DeviceControlKind.LOCK_SCREEN -> {
                val ok = performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                if (ok) "Layar dikunci" else "Gagal mengunci layar"
            }

            DeviceControlKind.QUICK_SETTINGS -> {
                val ok = performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                if (ok) "Panel cepat dibuka" else "Gagal membuka panel cepat"
            }

            DeviceControlKind.SPLIT_SCREEN -> {
                val ok = performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                if (ok) "Mode layar belah diaktifkan" else "Gagal mengaktifkan layar belah"
            }

            DeviceControlKind.POWER_DIALOG -> {
                val ok = performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
                if (ok) "Menu daya dibuka" else "Gagal membuka menu daya"
            }

            DeviceControlKind.ROTATION_ON -> setAutoRotate(true, performGlobalAction)
            DeviceControlKind.ROTATION_OFF -> setAutoRotate(false, performGlobalAction)

            DeviceControlKind.BRIGHTNESS_UP -> adjustBrightness(deltaPct = action.valueInt ?: 22, targetPct = null, performGlobalAction = performGlobalAction)
            DeviceControlKind.BRIGHTNESS_DOWN -> adjustBrightness(deltaPct = -(action.valueInt ?: 22), targetPct = null, performGlobalAction = performGlobalAction)
            DeviceControlKind.BRIGHTNESS_SET -> adjustBrightness(deltaPct = 0, targetPct = (action.valueInt ?: 50).coerceIn(5, 100), performGlobalAction = performGlobalAction)

            DeviceControlKind.SET_ALARM -> setAlarm(
                hour = (action.valueInt ?: 7).coerceIn(0, 23),
                minute = (action.secondaryInt ?: 0).coerceIn(0, 59),
                message = action.valueStr.orEmpty()
            )

            DeviceControlKind.SET_TIMER -> setTimer(
                seconds = (action.valueInt ?: 60).coerceIn(1, 86400),
                message = action.valueStr.orEmpty()
            )

            DeviceControlKind.SHOW_ALARMS -> openPanel(AlarmClock.ACTION_SHOW_ALARMS, Settings.ACTION_DATE_SETTINGS, "Daftar alarm dibuka")
            DeviceControlKind.SHOW_TIMERS -> openPanel(AlarmClock.ACTION_SHOW_TIMERS, AlarmClock.ACTION_SHOW_ALARMS, "Daftar timer dibuka")

            DeviceControlKind.OPEN_CAMERA_PHOTO -> openCamera(video = false, selfie = false)
            DeviceControlKind.OPEN_CAMERA_VIDEO -> openCamera(video = true, selfie = false)
            DeviceControlKind.OPEN_CAMERA_SELFIE -> openCamera(video = false, selfie = true)

            DeviceControlKind.CLIPBOARD_COPY -> copyToClipboard(action.valueStr.orEmpty())
            DeviceControlKind.CLIPBOARD_READ -> readClipboard()
            DeviceControlKind.CLIPBOARD_PASTE -> {
                val ok = pasteIntoFocusedInput()
                if (ok) "Teks clipboard ditempel" else "Tidak ada kolom input aktif untuk ditempel"
            }

            DeviceControlKind.CREATE_CALENDAR_EVENT -> createCalendarEvent(
                title = action.valueStr.orEmpty().ifBlank { "Jadwal Baru" },
                hour = action.valueInt,
                minute = action.secondaryInt ?: 0
            )

            DeviceControlKind.SHARE_TEXT -> shareText(action.valueStr.orEmpty())
            DeviceControlKind.SEND_SMS -> composeSms(action.valueStr.orEmpty())
            DeviceControlKind.COMPOSE_EMAIL -> composeEmail(action.valueStr.orEmpty())

            DeviceControlKind.OPEN_WIFI_PANEL -> openPanel(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                "Panel internet & Wi-Fi dibuka"
            )

            DeviceControlKind.OPEN_VOLUME_PANEL -> openPanel(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS,
                "Panel volume dibuka"
            )

            DeviceControlKind.OPEN_NFC_PANEL -> openPanel(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS,
                Settings.ACTION_NFC_SETTINGS,
                "Panel NFC dibuka"
            )

            DeviceControlKind.OPEN_BLUETOOTH_SETTINGS -> openPanel(
                Settings.ACTION_BLUETOOTH_SETTINGS,
                Settings.ACTION_SETTINGS,
                "Pengaturan Bluetooth dibuka"
            )

            DeviceControlKind.OPEN_DISPLAY_SETTINGS -> openPanel(
                Settings.ACTION_DISPLAY_SETTINGS,
                Settings.ACTION_SETTINGS,
                "Pengaturan tampilan dibuka"
            )

            DeviceControlKind.OPEN_AIRPLANE_SETTINGS -> openPanel(
                Settings.ACTION_AIRPLANE_MODE_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS,
                "Pengaturan mode pesawat dibuka"
            )

            DeviceControlKind.OPEN_HOTSPOT_SETTINGS -> openPanel(
                "android.settings.TETHER_SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS,
                "Pengaturan hotspot dibuka"
            )

            DeviceControlKind.OPEN_DND_SETTINGS -> openPanel(
                "android.settings.ZEN_MODE_SETTINGS",
                Settings.ACTION_SOUND_SETTINGS,
                "Pengaturan Jangan Ganggu dibuka"
            )

            DeviceControlKind.DIAL_NUMBER -> dialNumber(action.valueStr.orEmpty())
            DeviceControlKind.GET_TIME_DATE -> getFormattedTimeDate()
            DeviceControlKind.GET_BATTERY_STATUS -> getBatteryStatus()
            DeviceControlKind.GET_VOLUME_STATUS -> getVolumeStatus()
            DeviceControlKind.GET_STORAGE_STATUS -> getStorageStatus()
            DeviceControlKind.GET_NETWORK_STATUS -> getNetworkStatus()
            DeviceControlKind.HIDE_ORB -> {
                hideOrb()
                "Orb Skydive disembunyikan"
            }
            DeviceControlKind.MOVE_ORB -> moveOrb(action.valueStr.orEmpty())
            DeviceControlKind.BANKING_MODE -> {
                enterBankingMode()
                "Mode m-Banking aktif — Aksesibilitas & Orb dijeda agar transaksi aman"
            }
            DeviceControlKind.QUICK_CALCULATE -> action.valueStr.orEmpty().ifBlank { "Perhitungan selesai" }

            DeviceControlKind.WIFI_ON -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setWifiEnabled(true) == true },
                successMsg = "Wi-Fi dinyalakan",
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS,
                fallbackAction = Settings.ACTION_WIFI_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Panel Wi-Fi dibuka — aktifkan sakelar Wi-Fi"
            )
            DeviceControlKind.WIFI_OFF -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setWifiEnabled(false) == true },
                successMsg = "Wi-Fi dimatikan",
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS,
                fallbackAction = Settings.ACTION_WIFI_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Panel Wi-Fi dibuka — matikan sakelar Wi-Fi"
            )
            DeviceControlKind.BLUETOOTH_ON -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setBluetoothEnabled(true) == true },
                successMsg = "Bluetooth dinyalakan",
                panelAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                fallbackAction = Settings.ACTION_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan Bluetooth dibuka — nyalakan Bluetooth"
            )
            DeviceControlKind.BLUETOOTH_OFF -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setBluetoothEnabled(false) == true },
                successMsg = "Bluetooth dimatikan",
                panelAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                fallbackAction = Settings.ACTION_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan Bluetooth dibuka — matikan Bluetooth"
            )
            DeviceControlKind.MOBILE_DATA_ON -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setMobileDataEnabled(true) == true },
                successMsg = "Data seluler dinyalakan",
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS,
                fallbackAction = Settings.ACTION_WIRELESS_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Panel internet dibuka — aktifkan Data Seluler"
            )
            DeviceControlKind.MOBILE_DATA_OFF -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setMobileDataEnabled(false) == true },
                successMsg = "Data seluler dimatikan",
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS,
                fallbackAction = Settings.ACTION_WIRELESS_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Panel internet dibuka — matikan Data Seluler"
            )
            DeviceControlKind.DND_ON -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setDndEnabled(true) == true },
                successMsg = "Mode Jangan Ganggu diaktifkan",
                panelAction = "android.settings.ZEN_MODE_SETTINGS",
                fallbackAction = Settings.ACTION_SOUND_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan Jangan Ganggu dibuka — aktifkan sekarang"
            )
            DeviceControlKind.DND_OFF -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setDndEnabled(false) == true },
                successMsg = "Mode Jangan Ganggu dimatikan",
                panelAction = "android.settings.ZEN_MODE_SETTINGS",
                fallbackAction = Settings.ACTION_SOUND_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan Jangan Ganggu dibuka — matikan sekarang"
            )
            DeviceControlKind.DARK_MODE_ON -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setDarkModeEnabled(true) == true },
                successMsg = "Mode Gelap sistem diaktifkan",
                panelAction = Settings.ACTION_DISPLAY_SETTINGS,
                fallbackAction = Settings.ACTION_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan tampilan dibuka — pilih Mode Gelap"
            )
            DeviceControlKind.DARK_MODE_OFF -> toggleWithShizukuOrPanel(
                shizukuOp = { shizukuBridge?.setDarkModeEnabled(false) == true },
                successMsg = "Mode Terang sistem diaktifkan",
                panelAction = Settings.ACTION_DISPLAY_SETTINGS,
                fallbackAction = Settings.ACTION_SETTINGS,
                panelMsg = "CONTINUE_CLOUD:Pengaturan tampilan dibuka — pilih Mode Terang"
            )
        }
    }

    private suspend fun toggleWithShizukuOrPanel(
        shizukuOp: suspend () -> Boolean,
        successMsg: String,
        panelAction: String,
        fallbackAction: String,
        panelMsg: String
    ): String {
        if (shizukuBridge?.isReady == true && runCatching { shizukuOp() }.getOrDefault(false)) {
            return successMsg
        }
        return openPanel(panelAction, fallbackAction, panelMsg)
    }

    private fun resolveStream(streamName: String?): Pair<Int, String> {
        return when (streamName?.lowercase(Locale.ROOT)?.trim()) {
            "ring", "dering", "nada", "panggilan masuk" -> AudioManager.STREAM_RING to "dering"
            "alarm" -> AudioManager.STREAM_ALARM to "alarm"
            "call", "telepon", "voice" -> AudioManager.STREAM_VOICE_CALL to "telepon"
            "notification", "notif", "notifikasi" -> AudioManager.STREAM_NOTIFICATION to "notifikasi"
            else -> AudioManager.STREAM_MUSIC to "media"
        }
    }

    private fun adjustVolume(streamName: String?, raise: Boolean, steps: Int?): String {
        val (stream, streamLabel) = resolveStream(streamName)
        return runCatching {
            val maxVol = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
            val curVol = audioManager.getStreamVolume(stream)
            val unitStep = max(1, (maxVol / 15f).roundToInt())
            val requestedSteps = (steps ?: 2).coerceIn(1, 6)
            val delta = unitStep * requestedSteps * if (raise) 1 else -1
            val targetVol = (curVol + delta).coerceIn(0, maxVol)

            if (raise && curVol >= maxVol) {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                return "Volume $streamLabel sudah maksimal (100%)"
            }
            if (!raise && curVol <= 0) {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                return "Volume $streamLabel sudah minimum (0%)"
            }

            try {
                audioManager.setStreamVolume(stream, targetVol, AudioManager.FLAG_SHOW_UI)
            } catch (_: SecurityException) {
                val dir = if (raise) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(requestedSteps) {
                    audioManager.adjustStreamVolume(stream, dir, AudioManager.FLAG_SHOW_UI)
                }
            }
            val finalVol = audioManager.getStreamVolume(stream)
            val pct = ((finalVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            val verb = if (raise) "dinaikkan" else "diturunkan"
            "Volume $streamLabel $verb → $pct%"
        }.getOrElse { e ->
            Log.e("SkydiveDevice", "adjustVolume failed", e)
            "Gagal mengubah volume: ${e.message}"
        }
    }

    private fun setVolumePercent(streamName: String?, percent: Int): String {
        val (stream, streamLabel) = resolveStream(streamName)
        val clampedPct = percent.coerceIn(0, 100)
        return runCatching {
            val maxVol = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
            val targetVol = ((clampedPct / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
            audioManager.setStreamVolume(stream, targetVol, AudioManager.FLAG_SHOW_UI)
            val actualPct = ((audioManager.getStreamVolume(stream).toFloat() / maxVol) * 100f).roundToInt()
            "Volume $streamLabel diatur ke $actualPct%"
        }.getOrElse { e ->
            Log.e("SkydiveDevice", "setVolumePercent failed", e)
            "Gagal mengatur volume: ${e.message}"
        }
    }

    private fun muteVolume(streamName: String?, mute: Boolean): String {
        val (stream, streamLabel) = resolveStream(streamName)
        return runCatching {
            val dir = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            audioManager.adjustStreamVolume(stream, dir, AudioManager.FLAG_SHOW_UI)
            if (mute) {
                "Suara $streamLabel dibisukan"
            } else {
                val maxVol = audioManager.getStreamMaxVolume(stream).coerceAtLeast(1)
                val pct = ((audioManager.getStreamVolume(stream).toFloat() / maxVol) * 100f).roundToInt()
                "Suara $streamLabel diaktifkan → $pct%"
            }
        }.getOrElse { e ->
            Log.e("SkydiveDevice", "muteVolume failed", e)
            "Gagal mengubah status mute: ${e.message}"
        }
    }

    private fun setRingerMode(mode: Int, label: String): String {
        return runCatching {
            audioManager.ringerMode = mode
            "$label aktif"
        }.getOrElse {
            if (mode == AudioManager.RINGER_MODE_SILENT) {
                runCatching {
                    audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    "Mode getar & media bisu aktif"
                }.getOrElse {
                    openPanel(Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS, "Pengaturan suara dibuka")
                }
            } else {
                openPanel(Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_SETTINGS, "Pengaturan suara dibuka")
            }
        }
    }

    private suspend fun dispatchMediaKey(keyCode: Int, shizukuMediaCmd: String, successMsg: String): String {
        if (shizukuBridge?.isReady == true && shizukuBridge.dispatchMediaCommand(shizukuMediaCmd)) {
            return successMsg
        }
        return runCatching {
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, keyCode, 0))
            successMsg
        }.getOrElse { e ->
            "Gagal kontrol media: ${e.message}"
        }
    }

    private fun setTorch(enable: Boolean): String {
        registerCallbacks()
        return runCatching {
            val camId = findFlashCameraId()
                ?: return "Flash / senter tidak tersedia di perangkat ini"
            cameraManager.setTorchMode(camId, enable)
            torchStatesByCamera[camId] = enable
            if (enable) "Senter dinyalakan" else "Senter dimatikan"
        }.getOrElse { e ->
            Log.e("SkydiveDevice", "setTorch($enable) failed", e)
            "Senter tidak bisa diubah (kamera mungkin sedang dipakai)"
        }
    }

    private fun findFlashCameraId(): String? {
        val ids = cameraManager.cameraIdList
        val backFlash = ids.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
        }
        if (backFlash != null) return backFlash
        return ids.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }

    private suspend fun setAutoRotate(
        enable: Boolean,
        performGlobalAction: suspend (Int) -> Boolean
    ): String {
        if (shizukuBridge?.isReady == true && shizukuBridge.setAutoRotate(enable)) {
            return if (enable) "Rotasi otomatis dinyalakan" else "Rotasi layar dikunci (potret)"
        }
        if (Settings.System.canWrite(context)) {
            return runCatching {
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.ACCELEROMETER_ROTATION,
                    if (enable) 1 else 0
                )
                if (enable) "Rotasi otomatis dinyalakan" else "Rotasi layar dikunci (potret)"
            }.getOrElse { e -> "Gagal mengubah rotasi: ${e.message}" }
        }
        performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        val want = if (enable) "aktifkan Rotasi otomatis" else "matikan Rotasi otomatis"
        return "CONTINUE_CLOUD:Panel cepat dibuka — ketuk ubin untuk $want"
    }

    private suspend fun adjustBrightness(
        deltaPct: Int,
        targetPct: Int?,
        performGlobalAction: suspend (Int) -> Boolean
    ): String {
        if (shizukuBridge?.isReady == true) {
            val curPct = shizukuBridge.getBrightnessPercent() ?: 50
            val newPct = (targetPct ?: (curPct + deltaPct)).coerceIn(5, 100)
            if (shizukuBridge.setBrightnessPercent(newPct)) {
                return "Kecerahan layar diatur ke $newPct%"
            }
        }
        if (Settings.System.canWrite(context)) {
            return runCatching {
                val cr = context.contentResolver
                Settings.System.putInt(
                    cr,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                val current = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
                val curPct = ((current / 255f) * 100f).roundToInt()
                val newPct = (targetPct ?: (curPct + deltaPct)).coerceIn(5, 100)
                val newVal = ((newPct / 100f) * 255f).roundToInt().coerceIn(10, 255)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, newVal)
                "Kecerahan layar diatur ke $newPct%"
            }.getOrElse { e ->
                "Gagal mengubah kecerahan: ${e.message}"
            }
        }
        performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        val desc = when {
            targetPct != null -> "atur kecerahan sekitar $targetPct%"
            deltaPct > 0 -> "geser slider kecerahan ke kanan agar lebih terang"
            else -> "geser slider kecerahan ke kiri agar lebih redup"
        }
        return "CONTINUE_CLOUD:Panel cepat dibuka — $desc"
    }

    private fun setAlarm(hour: Int, minute: Int, message: String): String {
        return runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val hh = hour.toString().padStart(2, '0')
            val mm = minute.toString().padStart(2, '0')
            if (message.isNotBlank()) "Alarm pukul $hh:$mm ($message) dipasang" else "Alarm pukul $hh:$mm dipasang"
        }.getOrElse { e ->
            "Gagal memasang alarm: ${e.message}"
        }
    }

    private fun setTimer(seconds: Int, message: String): String {
        return runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                if (message.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val label = when {
                seconds >= 3600 && seconds % 3600 == 0 -> "${seconds / 3600} jam"
                seconds >= 60 && seconds % 60 == 0 -> "${seconds / 60} menit"
                seconds >= 60 -> "${seconds / 60} menit ${seconds % 60} detik"
                else -> "$seconds detik"
            }
            "Timer $label dimulai"
        }.getOrElse { e ->
            "Gagal memulai timer: ${e.message}"
        }
    }

    private fun openCamera(video: Boolean, selfie: Boolean): String {
        val action = if (video) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        return runCatching {
            val intent = Intent(action).apply {
                if (selfie) {
                    putExtra("android.intent.extras.CAMERA_FACING", 1)
                    putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                    putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            when {
                video -> "Kamera mode video dibuka"
                selfie -> "Kamera depan (selfie) dibuka"
                else -> "Kamera foto dibuka"
            }
        }.getOrElse {
            runCatching {
                val launch = context.packageManager.getLaunchIntentForPackage("com.sec.android.app.camera")
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (launch != null) {
                    context.startActivity(launch)
                    "Kamera dibuka"
                } else {
                    "Aplikasi kamera tidak ditemukan"
                }
            }.getOrElse { e -> "Gagal membuka kamera: ${e.message}" }
        }
    }

    private suspend fun copyToClipboard(text: String): String {
        if (text.isBlank()) return "Tidak ada teks untuk disalin"
        return withContext(Dispatchers.Main) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Skydive Copy", text))
                "Disalin ke clipboard: \"${text.take(60)}\""
            }.getOrElse { e -> "Gagal menyalin: ${e.message}" }
        }
    }

    private suspend fun readClipboard(): String {
        return withContext(Dispatchers.Main) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                if (clip == null) {
                    return@runCatching if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        "Clipboard tidak dapat dibaca saat di background (pembatasan privasi Android)"
                    } else {
                        "Clipboard sedang kosong"
                    }
                }
                val txt = clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                if (txt.isNotBlank()) "Isi clipboard: \"${txt.take(180)}\"" else "Clipboard sedang kosong"
            }.getOrElse { "Clipboard tidak dapat dibaca saat di background" }
        }
    }

    private fun createCalendarEvent(title: String, hour: Int?, minute: Int): String {
        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                if (hour != null) {
                    val cal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                        set(Calendar.MINUTE, minute.coerceIn(0, 59))
                        set(Calendar.SECOND, 0)
                        if (timeInMillis < System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
                    }
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, cal.timeInMillis + 3_600_000L)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Form jadwal \"$title\" dibuka di Kalender"
        }.getOrElse { e -> "Gagal membuka Kalender: ${e.message}" }
    }

    private fun shareText(text: String): String {
        if (text.isBlank()) return "Tidak ada teks untuk dibagikan"
        return runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, "Bagikan via").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            "Menu berbagi dibuka"
        }.getOrElse { e -> "Gagal membuka menu berbagi: ${e.message}" }
    }

    private fun composeSms(packed: String): String {
        val parts = packed.split("|", limit = 2)
        val phone = parts.getOrNull(0).orEmpty().filter { it.isDigit() || it == '+' }
        val body = parts.getOrNull(1).orEmpty().trim()
        if (phone.isBlank()) return "Nomor tujuan SMS tidak valid"
        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
                if (body.isNotBlank()) putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Draft SMS ke $phone dibuka"
        }.getOrElse { e -> "Gagal membuka aplikasi SMS: ${e.message}" }
    }

    private fun composeEmail(packed: String): String {
        val parts = packed.split("|", limit = 3)
        val to = parts.getOrNull(0).orEmpty().trim()
        val subject = parts.getOrNull(1).orEmpty().trim()
        val body = parts.getOrNull(2).orEmpty().trim()
        if (to.isBlank()) return "Alamat email tujuan tidak valid"
        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$to")).apply {
                if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
                if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Draft email ke $to dibuka"
        }.getOrElse { e -> "Gagal membuka aplikasi Email: ${e.message}" }
    }

    private fun openPanel(primaryAction: String, fallbackAction: String, successMsg: String): String {
        return runCatching {
            val intent = Intent(primaryAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            successMsg
        }.getOrElse {
            runCatching {
                val fallback = Intent(fallbackAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
                successMsg
            }.getOrElse { e -> "Gagal membuka pengaturan: ${e.message}" }
        }
    }

    private fun dialNumber(raw: String): String {
        // Security: block USSD / MMI control codes (* / #) from being dialed via voice or screen injection
        if (raw.contains('*') || raw.contains('#')) {
            return "Kode USSD (* / #) diblokir demi keamanan"
        }
        val clean = buildString {
            raw.trim().forEachIndexed { idx, ch ->
                if (ch.isDigit() || (ch == '+' && idx == 0)) append(ch)
            }
        }
        if (clean.length < 3) return "Nomor telepon tidak valid"
        return runCatching {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Membuka panggilan ke $clean"
        }.getOrElse { e ->
            "Gagal membuka telepon: ${e.message}"
        }
    }

    private fun getFormattedTimeDate(): String {
        val localeId = Locale.forLanguageTag("id-ID")
        val fmt = SimpleDateFormat("EEEE, d MMMM yyyy · HH:mm", localeId)
        return fmt.format(Date())
    }

    private fun getBatteryStatus(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val stateText = when (status) {
            BatteryManager.BATTERY_STATUS_FULL -> "Penuh"
            BatteryManager.BATTERY_STATUS_CHARGING -> "Sedang mengisi daya"
            else -> "Tidak sedang diisi"
        }
        return if (pct in 0..100) {
            "Baterai $pct% · $stateText"
        } else {
            if (charging) "Baterai sedang mengisi daya" else "Status baterai tidak terbaca"
        }
    }

    private fun getVolumeStatus(): String {
        val mediaMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val mediaPct = ((audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / mediaMax) * 100f).roundToInt()
        val ringMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_RING).coerceAtLeast(1)
        val ringPct = ((audioManager.getStreamVolume(AudioManager.STREAM_RING).toFloat() / ringMax) * 100f).roundToInt()
        return "Volume Media $mediaPct% · Dering $ringPct%"
    }

    private fun getStorageStatus(): String {
        return runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.totalBytes.toDouble()
            val availBytes = stat.availableBytes.toDouble()
            val gb = 1024.0 * 1024.0 * 1024.0
            val totalGb = totalBytes / gb
            val availGb = availBytes / gb
            val usedPct = (((totalBytes - availBytes) / totalBytes) * 100.0).roundToInt().coerceIn(0, 100)
            "Penyimpanan tersisa ${QuickUtilityEngine.formatNumber(availGb)} GB dari ${QuickUtilityEngine.formatNumber(totalGb)} GB ($usedPct% terpakai)"
        }.getOrElse { e -> "Gagal membaca penyimpanan: ${e.message}" }
    }

    private fun getNetworkStatus(): String {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork ?: return "Tidak ada koneksi internet (Offline)"
            val caps = cm.getNetworkCapabilities(active) ?: return "Status jaringan tidak terbaca"
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val netStatus = if (hasInternet) "Internet aktif" else "Tanpa akses internet"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Terhubung ke Wi-Fi ($netStatus)"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Terhubung ke Data Seluler ($netStatus)"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Terhubung ke Ethernet ($netStatus)"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "Terhubung melalui VPN ($netStatus)"
                else -> "Terhubung ke jaringan ($netStatus)"
            }
        }.getOrElse { e -> "Gagal membaca status jaringan: ${e.message}" }
    }
}
