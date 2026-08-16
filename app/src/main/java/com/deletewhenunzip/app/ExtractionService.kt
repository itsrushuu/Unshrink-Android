package com.deletewhenunzip.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.*
import androidx.core.app.NotificationCompat
import com.deletewhenunzip.app.extract.ArchiveExtractor
import com.deletewhenunzip.app.extract.ExtractProgress
import com.deletewhenunzip.app.extract.ExtractResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

class ExtractionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private lateinit var notificationManager: NotificationManager
    private var lastNotificationUpdateMs = 0L
    private var speedTracker: SpeedTracker? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            ExtractionStatus.requestCancel()
            return START_NOT_STICKY
        }

        // INSTANT UI FEEDBACK: Show notification and Starting state immediately
        startForegroundCompat(buildNotification(indeterminate = true, text = "Preparing extraction…"))
        ExtractionStatus.beginNewRun("Preparing Extraction...")

        if (job?.isActive == true) return START_NOT_STICKY

        val sourceUri = intent?.getStringExtra(EXTRA_SOURCE_URI)?.let(Uri::parse)
        val outputUri = intent?.getStringExtra(EXTRA_OUTPUT_URI)?.let(Uri::parse)
        val password = intent?.getStringExtra(EXTRA_PASSWORD)

        if (sourceUri == null || outputUri == null) {
            ExtractionStatus.publish(ExtractUiState.Error("Missing archive or output folder."))
            stopSelf()
            return START_NOT_STICKY
        }

        val outputFolder = File(outputUri.path ?: "")
        speedTracker = SpeedTracker()

        job = scope.launch {
            val extractor = ArchiveExtractor(applicationContext)
            val result = extractor.extract(
                sourceUri = sourceUri,
                outputFolder = outputFolder,
                password = password,
                isCancelled = { ExtractionStatus.cancelRequested.get() },
                onProgress = { progress -> onProgress(progress) },
            )

            val finalState = when (result) {
                is ExtractResult.Success -> ExtractUiState.Done(result.filesExtracted, isCompression = false)
                is ExtractResult.Cancelled -> ExtractUiState.Error("Extraction Cancelled.")
                is ExtractResult.Failure -> ExtractUiState.Error(result.message)
            }
            
            ExtractionStatus.publish(finalState)
            notifyFinished(finalState)
            
            kotlinx.coroutines.delay(1000) 
            stopForegroundCompat()
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun onProgress(progress: ExtractProgress) {
        val bytesPerSecond = speedTracker?.sample(progress.sourceRemainingBytes) ?: 0.0
        
        ExtractionStatus.publish(ExtractUiState.Running(progress, bytesPerSecond))

        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdateMs < 800) return
        lastNotificationUpdateMs = now

        val fraction = if (progress.sourceTotalBytes > 0) {
            1f - (progress.sourceRemainingBytes.toFloat() / progress.sourceTotalBytes.toFloat())
        } else 0f
        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
        
        val speedText = formatSpeed(bytesPerSecond)
        val etaText = formatEta(progress.sourceRemainingBytes, bytesPerSecond)

        notificationManager.notify(
            NOTIFICATION_ID,
            buildNotification(
                indeterminate = false,
                progressPercent = percent,
                text = "$percent% • $speedText • ETA: $etaText",
                subText = "Extracted ${progress.filesExtracted} files..."
            ),
        )
    }

    private fun formatSpeed(bytesPerSecond: Double): String {
        val mbps = bytesPerSecond / (1024.0 * 1024.0)
        return "%.1f MB/s".format(mbps)
    }

    private fun formatEta(remainingBytes: Long, bytesPerSecond: Double): String {
        if (bytesPerSecond <= 1024) return "--:--"
        val s = (remainingBytes / bytesPerSecond).toLong()
        if (s > 3600) return "${s / 3600}h ${ (s % 3600) / 60}m"
        return "%dm %ds".format(s / 60, s % 60)
    }

    private fun buildNotification(
        indeterminate: Boolean,
        progressPercent: Int = 0,
        text: String,
        subText: String? = null
    ): Notification {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this, 0, mainIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, ExtractionService::class.java).setAction(ACTION_CANCEL)
        val cancelPendingIntent = PendingIntent.getService(
            this, 0, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Extracting Archive")
            .setContentText(text)
            .setSubText(subText)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPercent, indeterminate)
            .setContentIntent(contentIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun notifyFinished(state: ExtractUiState) {
        val text = when (state) {
            is ExtractUiState.Done -> "Extraction Complete! ${state.filesProcessed} files saved."
            is ExtractUiState.Error -> "Failed: ${state.message}"
            else -> "Finished."
        }
        
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(500)
            }
        } catch (e: Exception) {}

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Extraction Finished")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        
        notificationManager.notify(NOTIFICATION_ID + 1, notification)
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Archive Extraction",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows progress while extracting game files and ROMs."
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class SpeedTracker {
        private var lastBytes: Long? = null
        private var lastTimeNs: Long = 0
        private var smoothed = 0.0

        fun sample(remainingBytes: Long): Double {
            val now = System.nanoTime()
            val prevBytes = lastBytes
            val prevTime = lastTimeNs
            lastBytes = remainingBytes
            lastTimeNs = now
            if (prevBytes == null) return smoothed

            val elapsedSec = (now - prevTime) / 1_000_000_000.0
            if (elapsedSec <= 0) return smoothed
            val consumed = (prevBytes - remainingBytes).coerceAtLeast(0L)
            val instantaneous = consumed / elapsedSec
            smoothed = if (smoothed == 0.0) instantaneous else (smoothed * 0.8 + instantaneous * 0.2)
            return smoothed
        }
    }

    companion object {
        private const val CHANNEL_ID = "extraction_progress"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_CANCEL = "com.deletewhenunzip.app.action.CANCEL"
        private const val EXTRA_SOURCE_URI = "source_uri"
        private const val EXTRA_OUTPUT_URI = "output_uri"
        private const val EXTRA_PASSWORD = "password"

        fun start(context: android.content.Context, sourceUri: Uri, outputUri: Uri, password: String?) {
            val intent = Intent(context, ExtractionService::class.java)
                .putExtra(EXTRA_SOURCE_URI, sourceUri.toString())
                .putExtra(EXTRA_OUTPUT_URI, outputUri.toString())
                .putExtra(EXTRA_PASSWORD, password)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
