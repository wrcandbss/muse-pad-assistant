package io.github.muserooms.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import io.github.muserooms.R
import io.github.muserooms.ui.MainActivity
import io.github.muserooms.ui.overlay.CallOverlayWindow
import io.github.muserooms.ui.overlay.NoticeOverlayWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MuseRoomsService : Service() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: CallOverlayWindow? = null
    private var noticeOverlay: NoticeOverlayWindow? = null
    private var micForeground = false

    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>) {
        CallDiagnostics.snapshot().forEach { writer.println(it) }
    }

    companion object {
        const val CHANNEL_ID = "muserooms_resident"
        /** The channel before the app was renamed: removed so the settings show one. */
        private const val LEGACY_CHANNEL_ID = "echomuse_resident"
        const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, MuseRoomsService::class.java)
            context.startForegroundService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        toForeground(withMic = false)
        MuseRoomsRuntime.initialize(this)
        overlay = CallOverlayWindow(this).also { it.start() }
        noticeOverlay = NoticeOverlayWindow(this).also { it.start() }
        uiScope.launch {
            MuseRoomsRuntime.state
                .map { it.pttRecording || it.callPhase != CallPhase.IDLE }
                .distinctUntilChanged()
                .collect { activeMic ->
                    if (activeMic != micForeground) {
                        toForeground(withMic = activeMic)
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started again once the microphone is allowed or the screen is open: it may be used from then on.
        toForeground(withMic = micForeground)
        MuseRoomsRuntime.initialize(this)
        MuseRoomsRuntime.refreshPermissions()
        return START_STICKY
    }

    /**
     * Keeps the connection to Muse alive without holding the microphone in the background.
     * Elevates to `FOREGROUND_SERVICE_TYPE_MICROPHONE` only while PTT recording or a call is active.
     */
    private fun toForeground(withMic: Boolean) {
        micForeground = withMic
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification)
            return
        }
        val fgsType = if (withMic && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        if (fgsType != 0) startForeground(NOTIFICATION_ID, notification, fgsType)
        else startForeground(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        noticeOverlay?.stop()
        noticeOverlay = null
        overlay?.stop()
        overlay = null
        uiScope.cancel()
        MuseRoomsRuntime.closeSoundPlayer()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        createNotificationChannel()
        if (android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        }
        MuseRoomsRuntime.onConfigurationChanged()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_content_text))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
