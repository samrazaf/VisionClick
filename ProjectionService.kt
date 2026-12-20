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
import kotlinx.coroutines.delay

/**
 * Android 10 uniquement : takeScreenshot() du service d'accessibilité n'existe qu'à partir d'Android 11.
 * Ce service garde donc une projection d'écran ouverte et conserve la dernière image affichée.
 */
class ProjectionService : Service() {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "visionclick_projection"
        private const val NOTIF_ID = 2403

        @Volatile
        var instance: ProjectionService? = null
        val isActive: Boolean get() = instance?.ready == true

        suspend fun grab(): Bitmap? = instance?.grabInternal()
    }

    @Volatile
    private var ready = false
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var pending: Image? = null
    private val lock = Any()
    private var width = 0
    private var height = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Capture pour scénarios", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("VisionClick")
            .setContentText("Capture d’écran autorisée (Android 10)")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true).build()
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        if (ready) return START_NOT_STICKY
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mgr.getMediaProjection(code, data)
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { cleanup(); stopSelf() }
            }, Handler(Looper.getMainLooper()))

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
            val t = HandlerThread("VisionClickProjection").also { it.start() }
            thread = t
            val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            reader = r
            r.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                synchronized(lock) { pending?.close(); pending = img }
            }, Handler(t.looper))
            display = p.createVirtualDisplay(
                "VisionClickShot", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, Handler(t.looper)
            )
            instance = this
            ready = true
        } catch (e: Exception) {
            cleanup(); stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Dernière image de l'écran (attend jusqu'à 1,5 s la première image). */
    suspend fun grabInternal(): Bitmap? {
        var waited = 0
        while (waited < 1500) {
            synchronized(lock) { pending?.let { return toBitmap(it) } }
            delay(50); waited += 50
        }
        return null
    }

    private fun toBitmap(image: Image): Bitmap? = try {
        val plane = image.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * width
        val padded = Bitmap.createBitmap(width + rowPadding / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) padded else Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
    } catch (_: Exception) { null }

    private fun cleanup() {
        ready = false
        instance = null
        synchronized(lock) { pending?.close(); pending = null }
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.stop(); projection = null
        thread?.quitSafely(); thread = null
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }
}
