package com.dupclean.studio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MediaScanService : Service() {

    companion object {
        const val ACTION_START_SCAN = "com.dupclean.studio.action.START_SCAN"
        const val ACTION_CANCEL_SCAN = "com.dupclean.studio.action.CANCEL_SCAN"
        const val EXTRA_SCREENSHOTS_ONLY = "extra_screenshots_only"
        const val EXTRA_INCLUDED_FOLDERS = "extra_included_folders"

        private const val CHANNEL_ID = "dupclean_scan_progress"
        private const val PROGRESS_NOTIF_ID = 4101
        private const val COMPLETE_NOTIF_ID = 4102
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var scanJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifUpdateMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_SCAN -> {
                scanJob?.cancel()
                ScanCoordinator.cancelOrFailScan()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START_SCAN -> {
                if (scanJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                val screenshotsOnly = intent.getBooleanExtra(EXTRA_SCREENSHOTS_ONLY, false)
                val includedFolders = intent.getStringArrayListExtra(EXTRA_INCLUDED_FOLDERS)?.toSet() ?: emptySet()
                startScanInForeground(screenshotsOnly, includedFolders)
            }
        }
        return START_NOT_STICKY
    }

    private fun startScanInForeground(screenshotsOnly: Boolean, includedFolders: Set<String>) {
        acquireWakeLock()
        ScanCoordinator.setScanningStarted()
        val initialNotif = buildProgressNotification(
            ScanProgress(0, 0, "Preparing background scan...")
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PROGRESS_NOTIF_ID,
                initialNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(PROGRESS_NOTIF_ID, initialNotif)
        }

        val exclusionPrefs = FolderExclusionPrefs(applicationContext)
        val hashCachePrefs = HashCachePrefs(applicationContext)

        scanJob = serviceScope.launch {
            try {
                val result = MediaScanner.scanDuplicates(
                    resolver = contentResolver,
                    exclusionPrefs = exclusionPrefs,
                    hashCachePrefs = hashCachePrefs,
                    screenshotsOnly = screenshotsOnly,
                    includedFolders = includedFolders,
                    applyExclusions = includedFolders.isEmpty(),
                    onProgress = { progress ->
                        ScanCoordinator.updateProgress(progress)
                        val now = System.currentTimeMillis()
                        if (now - lastNotifUpdateMs >= 350L ||
                            (progress.total > 0 && progress.processed >= progress.total)
                        ) {
                            lastNotifUpdateMs = now
                            notifyProgress(progress)
                        }
                    }
                )
                ScanCoordinator.completeScan(result)
                showCompletionNotification(result)
            } catch (_: CancellationException) {
                ScanCoordinator.cancelOrFailScan()
            } catch (_: Exception) {
                ScanCoordinator.cancelOrFailScan()
            } finally {
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun buildProgressNotification(progress: ScanProgress) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle(
                if (progress.total > 0) {
                    val pct = ((progress.processed * 100f) / progress.total).toInt().coerceIn(0, 100)
                    "Scanning Media • ${progress.processed}/${progress.total} ($pct%)"
                } else {
                    "Scanning Media..."
                }
            )
            .setContentText(progress.stage)
            .setSubText(
                if (progress.total > 0) "${progress.processed} of ${progress.total}" else "Querying"
            )
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(createOpenAppPendingIntent())
            .setProgress(
                progress.total.coerceAtLeast(0),
                progress.processed.coerceAtLeast(0),
                progress.total <= 0
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                createCancelPendingIntent()
            )
            .build()

    private fun notifyProgress(progress: ScanProgress) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(PROGRESS_NOTIF_ID, buildProgressNotification(progress))
    }

    private fun showCompletionNotification(result: ScanResult) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val groupCount = result.groups.size
        val summaryText =
            "Found $groupCount duplicate groups • ${result.stats.totalQueriedImages} photos, ${result.stats.totalQueriedVideos} videos"

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("DupClean Scan Complete")
            .setContentText(summaryText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summaryText))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(createOpenAppPendingIntent())
            .build()

        manager.notify(COMPLETE_NOTIF_ID, notif)
    }

    private fun createOpenAppPendingIntent(): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createCancelPendingIntent(): PendingIntent {
        val cancelIntent = Intent(this, MediaScanService::class.java).apply {
            action = ACTION_CANCEL_SCAN
        }
        return PendingIntent.getService(
            this,
            101,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media Scan Progress",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live duplicate scan progress bar and item count"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "DupCleanStudio::BackgroundScanWakeLock"
            ).apply {
                acquire(30 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
