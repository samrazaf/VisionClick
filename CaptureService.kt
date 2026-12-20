package com.visionclick.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_COUNT = "capture_count"
        const val EXTRA_INTERVAL = "capture_interval"
        const val EXTRA_DELAY = "initial_delay"
        const val ACTION_STOP = "com.visionclick.app.STOP_CAPTURE"
        private const val CHANNEL_ID = "visionclick_capture"
        private const val NOTIFICATION_ID = 2401

        /** Vrai tant qu'une série de captures est en cours (lu par l'interface). */
        @Volatile
        var isRunning = false
    }

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var handlerThread: HandlerThread? = null
    private var worker: Handler? = null
    private var targetCount = 20
    private var intervalMs = 500L
    private var initialDelayMs = 0L
    private var captured = 0
    private var lastCaptureAt = 0L
    private var width = 0
    private var height = 0
    private var density = 0
    private var captureNotBefore = 0L
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture("Capture arrêtée par l’utilisateur.")
            return START_NOT_STICKY
        }

        val alreadyRunning = isRunning
        targetCount = (intent?.getIntExtra(EXTRA_COUNT, 20) ?: 20).coerceIn(1, MAX_CAPTURES)
        intervalMs = (intent?.getLongExtra(EXTRA_INTERVAL, 500L) ?: 500L).coerceAtLeast(500L)
        initialDelayMs = (intent?.getLongExtra(EXTRA_DELAY, 0L) ?: 0L).coerceAtLeast(0L)
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        createNotificationChannel()
        val notification = buildNotification("Autorisation reçue. Préparation…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (alreadyRunning && !stopping) {
            // startForeground vient d'être appelé (obligatoire) ; on ne relance pas une 2e session.
            return START_NOT_STICKY
        }
        isRunning = true
        stopping = false
        captured = 0
        lastCaptureAt = 0L

        // Limite globale : 50 captures stockées au maximum.
        val room = MAX_CAPTURES - Store.captureFiles(this).size
        if (room <= 0) {
            stopCapture("Limite de $MAX_CAPTURES captures atteinte. Supprime d’anciennes captures.")
            return START_NOT_STICKY
        }
        targetCount = minOf(targetCount, room)

        if (resultData == null) {
            stopCapture("Données de capture manquantes.")
            return START_NOT_STICKY
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture("Session de capture terminée.")
                }
            }, Handler(Looper.getMainLooper()))

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
            density = metrics.densityDpi

            handlerThread = HandlerThread("VisionClickCapture").also { it.start() }
            worker = Handler(handlerThread!!.looper)
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            captureNotBefore = System.currentTimeMillis() + initialDelayMs
            reader?.setOnImageAvailableListener({ imageReader ->
                val now = System.currentTimeMillis()
                if (now >= captureNotBefore && now - lastCaptureAt >= intervalMs && captured < targetCount) {
                    var image: Image? = null
                    try {
                        image = imageReader.acquireLatestImage()
                        if (image != null) {
                            saveImage(image)
                            lastCaptureAt = now
                            captured++
                            updateNotification("Capture $captured / $targetCount")
                            if (captured >= targetCount) {
                                stopCapture("Terminé : $captured captures enregistrées.")
                            }
                        }
                    } catch (e: Exception) {
                        stopCapture("Erreur de capture : ${e.localizedMessage}")
                    } finally {
                        image?.close()
                    }
                } else {
                    val image = imageReader.acquireLatestImage()
                    image?.close()
                }
            }, worker)

            virtualDisplay = projection?.createVirtualDisplay(
                "VisionClickDisplay", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface, null, worker
            )

            updateNotification(if (initialDelayMs > 0) "Démarrage dans ${initialDelayMs} ms…" else "Capture en cours…")
        } catch (e: Exception) {
            stopCapture("Impossible de démarrer : ${e.localizedMessage}")
        }
        return START_NOT_STICKY
    }

    private fun saveImage(image: Image) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val paddedBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        paddedBitmap.copyPixelsFromBuffer(buffer)
        // Si aucun padding, createBitmap renvoie le MÊME bitmap : le recycler faisait
        // planter la compression JPEG. On ne recadre (et ne recycle) que si nécessaire.
        val bitmap = if (rowPadding == 0) {
            paddedBitmap
        } else {
            Bitmap.createBitmap(paddedBitmap, 0, 0, width, height).also { paddedBitmap.recycle() }
        }

        val directory = File(getExternalFilesDir(null), "VisionClick/captures")
        if (!directory.exists()) directory.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val file = File(directory, "capture_$stamp.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }
        bitmap.recycle()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Captures VisionClick", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String, ongoing: Boolean = true): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setContentTitle("VisionClick")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun updateNotification(message: String) {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun stopCapture(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            finishOnMain(message)
        } else {
            Handler(Looper.getMainLooper()).post { finishOnMain(message) }
        }
    }

    private fun finishOnMain(message: String) {
        if (stopping) return
        stopping = true
        isRunning = false
        virtualDisplay?.release()
        virtualDisplay = null
        reader?.close()
        reader = null
        projection?.stop()
        projection = null
        handlerThread?.quitSafely()
        handlerThread = null
        // On garde le message final visible (et supprimable) au lieu de le retirer aussitôt,
        // et on évite une notification « en cours » qui resterait bloquée.
        stopForeground(STOP_FOREGROUND_DETACH)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(message, ongoing = false))
        stopSelf()
    }

    override fun onDestroy() {
        // stopping = true empêche le callback de MediaProjection de republier une notification
        stopping = true
        isRunning = false
        virtualDisplay?.release()
        virtualDisplay = null
        reader?.close()
        reader = null
        projection?.stop()
        projection = null
        handlerThread?.quitSafely()
        handlerThread = null
        super.onDestroy()
    }
}
