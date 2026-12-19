package com.skydive.fold.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.skydive.fold.R
import com.skydive.fold.SkydiveApp

/**
 * Android 14–16 (API 34–36) compliant Foreground Service for MediaProjection real-time screen vision.
 * Calls startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) strictly AFTER user consent
 * and right BEFORE getMediaProjection(resultCode, data).
 */
class MediaProjectionVisionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SkydiveApp.instance.mediaProjectionEngine.stopProjection()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            Log.w(TAG, "MediaProjectionVisionService started without valid grant; stopping")
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }

            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                Log.e(TAG, "getMediaProjection returned null")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            val wm = getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm?.currentWindowMetrics?.bounds
            } else null
            val geom = SkydiveApp.instance.foldDisplayManager.geometry.value
            val dm = resources.displayMetrics
            val w = bounds?.width()?.takeIf { it > 0 } ?: if (geom.widthPx > 0) geom.widthPx else dm.widthPixels
            val h = bounds?.height()?.takeIf { it > 0 } ?: if (geom.heightPx > 0) geom.heightPx else dm.heightPixels
            SkydiveApp.instance.mediaProjectionEngine.attachMediaProjection(
                projection = projection,
                screenWidthPx = w,
                screenHeightPx = h,
                densityDpi = dm.densityDpi
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize MediaProjection foreground service: ${t.message}", t)
            stopCatching()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SkydiveApp.instance.mediaProjectionEngine.stopProjection()
        super.onDestroy()
    }

    private fun stopCatching() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Mata Real-Time Skydive (30 FPS)",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Streaming visual layar lokal 0-jeda untuk Skydive Live & Agen Otonom"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, MediaProjectionVisionService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            510,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sky_status)
            .setContentTitle("Mata Real-Time Sky Aktif (30 FPS)")
            .setContentText("Penglihatan kontinyu tanpa jeda aktif · Otomatis jeda di m-Banking")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .addAction(0, "Matikan Mata 30 FPS", stopPi)
            .build()
    }

    companion object {
        private const val TAG = "SkydiveProjectionSvc"
        private const val CHANNEL_ID = "skydive_realtime_vision"
        private const val NOTIF_ID = 4218

        const val ACTION_START = "com.skydive.fold.action.START_PROJECTION"
        const val ACTION_STOP = "com.skydive.fold.action.STOP_PROJECTION"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun startWithGrant(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, MediaProjectionVisionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MediaProjectionVisionService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
