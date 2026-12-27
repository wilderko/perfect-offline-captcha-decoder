package app.captchadecoder.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var activeModel: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val modelId = intent?.getStringExtra(EXTRA_MODEL)?.takeIf { it.isNotBlank() } ?: ModelRegistry.DEFAULT_MODEL_ID
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Downloading model…", 0))
        if (job?.isActive == true && activeModel == modelId) return START_NOT_STICKY
        if (job?.isActive == true) {
            job?.cancel()
            job = null
        }
        activeModel = modelId
        val context = applicationContext
        val store = ModelStore(context)
        val spec = try { ModelRegistry.get(modelId) } catch (_: Exception) { ModelRegistry.krakenV12 }
        if (store.isInstalled(modelId)) {
            val ready = DownloadProgress("ready", spec.totalBytes, spec.totalBytes, "", "", modelId)
            DownloadCenter.state.value = ready
            stopSelf()
            return START_NOT_STICKY
        }
        if (DownloadCenter.state.value.status != "downloading" || DownloadCenter.state.value.modelId != modelId) {
            DownloadCenter.state.value = DownloadProgress("downloading", 0, spec.totalBytes, "", "", modelId)
        }
        val downloader = ModelDownloader(context)
        job = scope.launch {
            try {
                var lastNotify = 0L
                downloader.download(modelId) { p ->
                    DownloadCenter.state.value = p
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 900 || p.status != "downloading") {
                        lastNotify = now
                        notify(notification("${spec.title} · ${p.percent.toInt()}%", p.percent.toInt(), p.file))
                    }
                }
                notify(notification("${spec.title} ready — 100% offline", 100))
            } catch (_: Exception) {
                val st = DownloadCenter.state.value
                notify(notification("Download failed: ${st.error.take(80)}", st.percent.toInt()))
            } finally {
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Model download", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(title: String, percent: Int, file: String = ""): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Captcha Decoder")
            .setContentText(if (file.isBlank()) title else "$title · $file")
            .setOnlyAlertOnce(true)
            .setOngoing(percent < 100)
        if (percent in 1..99) builder.setProgress(100, percent, false)
        return builder.build()
    }

    private fun notify(n: Notification) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {}
    }

    companion object {
        private const val CHANNEL_ID = "captcha_decoder_model_download"
        private const val NOTIFICATION_ID = 4101
        private const val EXTRA_MODEL = "model"

        fun start(context: Context, modelId: String = ModelRegistry.DEFAULT_MODEL_ID) {
            val intent = Intent(context, ModelDownloadService::class.java).putExtra(EXTRA_MODEL, modelId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
