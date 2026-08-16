package com.deletewhenunzip.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import com.deletewhenunzip.app.extract.ArchiveCompressor
import com.deletewhenunzip.app.extract.ExtractProgress
import kotlinx.coroutines.*
import java.io.File

class CompressionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private lateinit var notificationManager: NotificationManager
    private var lastNotificationUpdateMs = 0L
    private var speedTracker = SpeedTracker()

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

        startForegroundCompat(buildNotification(indeterminate = true, text = "Preparing compression…"))

        if (job?.isActive == true) return START_NOT_STICKY

        val filePaths = intent?.getStringArrayExtra(EXTRA_FILES) ?: emptyArray()
        val outPath = intent?.getStringExtra(EXTRA_OUTPUT_PATH) ?: ""
        val format = intent?.getStringExtra(EXTRA_FORMAT) ?: "zip"
        
        if (filePaths.isEmpty() || outPath.isEmpty()) {
            ExtractionStatus.publish(ExtractUiState.Error("Nothing to compress."))
            stopSelf()
            return START_NOT_STICKY
        }

        val inputFiles = filePaths.map { File(it) }
        val outputFile = File(outPath)

        ExtractionStatus.beginNewRun("Preparing Compression...")
        speedTracker = SpeedTracker()

        job = scope.launch {
            val compressor = ArchiveCompressor()
            val success = compressor.compress(
                files = inputFiles,
                outputFile = outputFile,
                format = format,
                isCancelled = { ExtractionStatus.cancelRequested.get() },
                onProgress = { progress -> onProgress(progress) }
            )

            val finalState = if (success) {
                ExtractUiState.Done(inputFiles.size, "Compression Complete!", isCompression = true)
            } else if (ExtractionStatus.cancelRequested.get()) {
                ExtractUiState.Error("Compression Cancelled.")
            } else {
                val reason = compressor.lastError?.let { describeError(it) }
                ExtractUiState.Error(if (reason != null) "Compression Failed: $reason" else "Compression Failed.")
            }
            
            ExtractionStatus.publish(finalState)
            notifyFinished(finalState)
            
            delay(1000)
            stopForegroundCompat()
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun describeError(e: Throwable): String {
        val msg = e.message?.lowercase() ?: ""
        return when {
            e is java.io.IOException && (msg.contains("no space") || msg.contains("enospc")) ->
                "not enough free space on the device."
            e is SecurityException || msg.contains("permission denied") ->
                "permission denied reading one of the selected files."
            e is java.io.FileNotFoundException ->
                "a selected file went missing while compressing (moved, deleted, or on unmounted storage)."
            else -> e.message ?: e::class.simpleName ?: "an unexpected error"
        }
    }

    private fun onProgress(progress: ExtractProgress) {
        val bytesPerSecond = speedTracker.sample(progress.sourceRemainingBytes)
        
        ExtractionStatus.publish(ExtractUiState.Running(progress, bytesPerSecond, label = "Compressing"))

        val now = System.currentTimeMillis()
        if (now - lastNotificationUpdateMs < 800) return
        lastNotificationUpdateMs = now

        val fraction = if (progress.sourceTotalBytes > 0) {
            1f - (progress.sourceRemainingBytes.toFloat() / progress.sourceTotalBytes.toFloat())
        } else 0f
        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
        
        notificationManager.notify(
            NOTIFICATION_ID,
            buildNotification(
                indeterminate = false,
                progressPercent = percent,
                text = "Compressing: $percent% • ${formatSpeed(bytesPerSecond)}"
            ),
        )
    }

    private fun formatSpeed(bytesPerSecond: Double): String {
        val mbps = bytesPerSecond / (1024.0 * 1024.0)
        return "%.1f MB/s".format(mbps)
    }

    private fun buildNotification(
        indeterminate: Boolean,
        progressPercent: Int = 0,
        text: String
    ): Notification {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this, 0, mainIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, CompressionService::class.java).setAction(ACTION_CANCEL)
        val cancelPendingIntent = PendingIntent.getService(
            this, 0, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Creating Archive")
            .setContentText(text)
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
        val text = if (state is ExtractUiState.Done) state.message else (state as? ExtractUiState.Error)?.message ?: "Finished."
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Compression")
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
            val channel = NotificationChannel(CHANNEL_ID, "Compression", NotificationManager.IMPORTANCE_LOW)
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
        private const val CHANNEL_ID = "compression_progress"
        private const val NOTIFICATION_ID = 2001
        private const val ACTION_CANCEL = "com.deletewhenunzip.app.action.CANCEL"
        private const val EXTRA_FILES = "files"
        private const val EXTRA_OUTPUT_PATH = "output_path"
        private const val EXTRA_FORMAT = "format"

        fun start(context: Context, files: List<File>, outputPath: String, format: String) {
            val intent = Intent(context, CompressionService::class.java).apply {
                putExtra(EXTRA_FILES, files.map { it.absolutePath }.toTypedArray())
                putExtra(EXTRA_OUTPUT_PATH, outputPath)
                putExtra(EXTRA_FORMAT, format)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
