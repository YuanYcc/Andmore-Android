package ai.andmore.device

import ai.andmore.R
import ai.andmore.agent.Picture
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ProjectionState(val active: Boolean = false, val continuous: Boolean = false, val error: String? = null)
data class ScreenFrame(val sequence: Long, val picture: Picture)

class ProjectionService : Service() {
    companion object {
        const val STOP = "ai.andmore.STOP_PROJECTION"
        const val CONSENT = "consent"
        const val CONTINUOUS = "continuous"
        private val mutableState = MutableStateFlow(ProjectionState())
        private val mutableFrame = MutableStateFlow<ScreenFrame?>(null)
        val state = mutableState.asStateFlow()
        val frame = mutableFrame.asStateFlow()
        private val nextSequence = java.util.concurrent.atomic.AtomicLong()
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val worker = HandlerThread("andmore-projection")
    private lateinit var handler: Handler
    private val main = Handler(android.os.Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var stopping = false
    private var continuous = false
    private var warmup = 0L
    private var lastFrame = 0L
    private var pendingFrame: Picture? = null // 仅在采集线程使用。
    private val publishWarmFrame = Runnable {
        if (running && !stopping && pendingFrame != null) publish(checkNotNull(pendingFrame))
    }
    private val singleDeadline = Runnable {
        if (running && !continuous) finish("未获取到可用画面，请切换到允许截图的页面")
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finish()
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (running && width > 0 && height > 0) resize(width, height)
        }
    }

    override fun onCreate() {
        super.onCreate()
        worker.start()
        handler = Handler(worker.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            finish()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val consent = intent?.getParcelableExtra(CONSENT, Intent::class.java)
        if (consent == null) {
            finish("未获得系统屏幕共享授权")
            return START_NOT_STICKY
        }
        continuous = intent.getBooleanExtra(CONTINUOUS, false)
        try {
            // Android 14+ 要求先启动 mediaProjection 类型前台服务，再消费一次性授权。
            startForeground(18, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager = getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(Activity.RESULT_OK, consent)
            projection?.registerCallback(callback, main)
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            warmup = android.os.SystemClock.elapsedRealtime() + if (continuous) 2_000 else 5_000
            running = true
            mutableFrame.value = null
            resize(bounds.width(), bounds.height())
            mutableState.value = ProjectionState(true, continuous)
            handler.postAtTime(publishWarmFrame, android.os.SystemClock.uptimeMillis() + if (continuous) 2_000 else 5_000)
            if (!continuous) main.postDelayed(singleDeadline, 14_000)
        } catch (_: Exception) {
            finish("系统无法开始屏幕共享，请重新授权")
        }
        return START_NOT_STICKY
    }

    private fun resize(width: Int, height: Int) {
        val scale = (960.0 / maxOf(width, height)).coerceAtMost(1.0)
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        if (reader?.width == w && reader?.height == h) return
        val density = resources.displayMetrics.densityDpi
        val replacement = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        replacement.setOnImageAvailableListener(::consume, handler)
        val old = reader
        reader = replacement
        if (display == null) {
            display = checkNotNull(projection?.createVirtualDisplay("Andmore AI", w, h, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, replacement.surface, null, null))
        } else {
            display?.resize(w, h, density)
            display?.surface = replacement.surface
        }
        old?.let { handler.post { it.close() } }
    }

    private fun consume(source: ImageReader) {
        try {
            source.acquireLatestImage()?.use { image ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (!running || stopping) return
                val gap = if (continuous && now >= warmup) 2_500 else 350
                if (lastFrame != 0L && now - lastFrame < gap && (continuous || now < warmup)) return
                // 系统保护内容仍保持遮罩。统一回收位图，截图全程留在内存。
                val plane = image.planes.first()
                val strideWidth = plane.rowStride / plane.pixelStride
                val padded = Bitmap.createBitmap(strideWidth, image.height, Bitmap.Config.ARGB_8888)
                try {
                    padded.copyPixelsFromBuffer(plane.buffer)
                    val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
                    try {
                        val bytes = ByteArrayOutputStream()
                        cropped.compress(Bitmap.CompressFormat.JPEG, 78, bytes)
                        val data = Picture(Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
                        lastFrame = now
                        pendingFrame = data
                        if (now >= warmup) publish(data)
                    } finally {
                        if (cropped !== padded) cropped.recycle()
                    }
                } finally {
                    padded.recycle()
                }
            }
        } catch (_: IllegalStateException) {
            // 旋转或停止时，ImageReader 可能在读取前关闭。
        }
    }

    private fun publish(data: Picture) {
        pendingFrame = null
        main.post {
            if (!running || stopping) return@post
            mutableFrame.value = ScreenFrame(nextSequence.incrementAndGet(), data)
            if (!continuous) finish(keepFrame = true)
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("screen", "屏幕共享", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ProjectionService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, "screen")
            .setSmallIcon(R.drawable.ic_andmore)
            .setContentTitle(if (continuous) "Andmore AI 正在共享屏幕" else "Andmore AI 将截取一次屏幕")
            .setContentText(if (continuous) "点击停止，结束屏幕共享" else "请在 5 秒内切换到要分析的页面")
            .setOngoing(true).addAction(Notification.Action.Builder(null, "停止共享", stop).build())
            .build()
    }

    private fun finish(error: String? = null, keepFrame: Boolean = false) {
        if (stopping) return
        stopping = true
        running = false
        main.removeCallbacks(singleDeadline)
        handler.removeCallbacks(publishWarmFrame)
        handler.post { pendingFrame = null }
        if (!keepFrame) mutableFrame.value = null
        display?.release()
        display = null
        val closing = reader
        reader = null
        if (closing != null) handler.post { closing.close() }
        projection?.unregisterCallback(callback)
        projection?.stop()
        projection = null
        mutableState.value = ProjectionState(error = error)
        if (keepFrame) {
            val id = mutableFrame.value?.sequence
            main.postDelayed({
                if (!mutableState.value.active && mutableFrame.value?.sequence == id) mutableFrame.value = null
            }, 90_000)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finish()
        worker.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
