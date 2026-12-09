package com.example.camerapc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors


class CameraService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.example.camerapc.START"
        const val ACTION_STOP = "com.example.camerapc.STOP"
        const val ACTION_SWITCH = "com.example.camerapc.SWITCH"
        const val ACTION_ROTATE = "com.example.camerapc.ROTATE"
        const val PORT = 8080
        private const val CHANNEL_ID = "stream"
        private const val NOTIF_ID = 1

        @Volatile
        var running = false
            private set

        @Volatile
        var useBackCamera = true

        /** Surface.ROTATION_0/90/180/270 (0..3). 90 = horizontal, 0 = vertical. */
        @Volatile
        var targetRotation = Surface.ROTATION_90

        /** A tela avisa o serviço quando quer ser notificada de mudanças (iniciou/parou). */
        var onStateChanged: (() -> Unit)? = null
    }

    private var server: MjpegServer? = null
    private var analysis: ImageAnalysis? = null
    private var executor: ExecutorService? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> stopStreaming()
            ACTION_SWITCH -> if (running) bindCamera()
            ACTION_ROTATE -> {
                analysis?.targetRotation = targetRotation
            }
            else -> startStreaming()
        }
        return START_NOT_STICKY
    }

    private fun startStreaming() {
        if (running) return
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        )
        server = MjpegServer(PORT).also { it.start() }
        executor = Executors.newSingleThreadExecutor()
        acquireLocks()
        running = true
        bindCamera()
        onStateChanged?.invoke()
    }

    private fun bindCamera() {
        val exec = executor ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (!running) return@addListener
            val provider = future.get()
            analysis?.let { provider.unbind(it) }

            val newAnalysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()
                )
                .setTargetRotation(targetRotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            newAnalysis.setAnalyzer(exec) { image ->
                try {
                    val srv = server
                    // só codifica se houver alguém assistindo (economiza bateria)
                    if (srv != null && srv.clientCount() > 0) srv.push(toJpeg(image))
                } finally {
                    image.close()
                }
            }

            val selector = if (useBackCamera) CameraSelector.DEFAULT_BACK_CAMERA
            else CameraSelector.DEFAULT_FRONT_CAMERA

            try {
                provider.bindToLifecycle(this, selector, newAnalysis)
                analysis = newAnalysis
            } catch (e: Exception) {
                stopStreaming()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopStreaming() {
        running = false
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            analysis?.let { a -> runCatching { future.get().unbind(a) } }
            analysis = null
            server?.stop()
            server = null
            executor?.shutdown()
            executor = null
            releaseLocks()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            onStateChanged?.invoke()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        running = false
        server?.stop()
        executor?.shutdownNow()
        releaseLocks()
        super.onDestroy()
    }

    private fun toJpeg(image: ImageProxy): ByteArray {
        var bmp = image.toBitmap()
        val rotation = image.imageInfo.rotationDegrees
        if (rotation != 0) {
            val m = Matrix().apply { postRotate(rotation.toFloat()) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return out.toByteArray()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CameraPC:stream").apply {
            setReferenceCounted(false)
            acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "CameraPC:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Transmissão da câmera", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, CameraService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("CameraPC transmitindo")
            .setContentText("Webcam ativa na porta $PORT")
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Parar", stop)
            .setOngoing(true)
            .build()
    }
}
