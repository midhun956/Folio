package com.example.frogreader.data.online.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.frogreader.FrogReaderApp
import kotlinx.coroutines.*

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val key = inputData.getString("id") ?: return@withContext Result.failure()
        val app = applicationContext as FrogReaderApp
        val manager = NotificationManagerCompat.from(app)
        val channel = "ebook_downloads"
        val notificationId = key.hashCode()
        fun show(title: String, progress: Progress?, finished: Boolean = false) {
            if (!manager.areNotificationsEnabled()) return
            val percent = progress?.total?.takeIf { it > 0 }?.let { (100 * progress.received / it).toInt() }
            val notification = NotificationCompat.Builder(app, channel)
                .setSmallIcon(if (finished) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_download)
                .setContentTitle(title).setOnlyAlertOnce(true).setOngoing(!finished)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setProgress(if (finished) 0 else 100, percent ?: 0, !finished && percent == null)
                .build()
            try {
                manager.notify(notificationId, notification)
            } catch (_: SecurityException) {
                // Notification permission is optional.
            }
        }
        var finished = false
        try {
            manager.createNotificationChannel(NotificationChannel(channel, "Book downloads", NotificationManager.IMPORTANCE_LOW))
            val retry = app.downloads.run(key, inputData.getInt("generation", 0), runAttemptCount) { title, p ->
                show(title, p)
            }
            val task = app.downloads.tasks.value.firstOrNull { it.id == key }
            if (task?.status == Status.COMPLETE || task?.status == Status.FAILED) {
                show(task.error?.label ?: "Added to library · ${task.title}", null, true)
                finished = true
            }
            if (retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        } finally {
            if (!finished) manager.cancel(notificationId)
        }
    }
}
