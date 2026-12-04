package com.example.screentranslator

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** MediaProjection으로 화면을 계속 미러링하고, 요청 시 최신 프레임을 Bitmap으로 돌려준다. */
class ScreenCapturer(
    private val projection: MediaProjection,
    val width: Int,
    val height: Int,
    dpi: Int,
    onStopped: () -> Unit,
) {
    private val thread = HandlerThread("screen-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
    private val lock = Any()
    private var latest: Image? = null
    private var display: VirtualDisplay? = null

    init {
        // Android 14+: createVirtualDisplay 전에 콜백 등록이 필수
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { onStopped() }
        }, handler)

        reader.setOnImageAvailableListener({ r ->
            synchronized(lock) {
                latest?.close()
                latest = try { r.acquireLatestImage() } catch (e: IllegalStateException) { null }
            }
        }, handler)

        display = projection.createVirtualDisplay(
            "screen-translator", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
    }

    fun latestBitmap(): Bitmap? = synchronized(lock) {
        val image = latest ?: return null
        val plane = image.planes[0]
        val buffer = plane.buffer.apply { rewind() }
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * width
        val padded = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        if (rowPadding == 0) padded else Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
    }

    fun release() {
        display?.release()
        synchronized(lock) { latest?.close(); latest = null }
        reader.close()
        runCatching { projection.stop() }
        thread.quitSafely()
    }

    companion object {
        /** 긴 변을 maxSide 이하로 줄여 JPEG로 인코딩. (바이트, 보낸 폭, 보낸 높이) */
        fun encode(src: Bitmap, maxSide: Int = 1568): Triple<ByteArray, Int, Int> {
            val scale = minOf(1f, maxSide.toFloat() / max(src.width, src.height))
            val w = (src.width * scale).roundToInt()
            val h = (src.height * scale).roundToInt()
            val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, w, h, true) else src
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            return Triple(out.toByteArray(), w, h)
        }
    }
}

/** 화면이 바뀌었는지 판단하기 위한 작은 흑백 썸네일 */
class FrameSignature private constructor(private val px: IntArray) {
    fun diff(other: FrameSignature): Float {
        var sum = 0L
        for (i in px.indices) sum += abs(px[i] - other.px[i])
        return sum.toFloat() / px.size
    }

    companion object {
        private const val W = 36
        private const val H = 72

        /** excludeBottom: 아래쪽에서 비교에서 뺄 높이(소설 패널 영역) */
        fun of(bmp: Bitmap, excludeBottom: Int = 0): FrameSignature {
            val usable = (bmp.height - excludeBottom).coerceAtLeast(1)
            val cropped = Bitmap.createBitmap(bmp, 0, 0, bmp.width, usable)
            val small = Bitmap.createScaledBitmap(cropped, W, H, true)
            val px = IntArray(W * H)
            small.getPixels(px, 0, W, 0, 0, W, H)
            for (i in px.indices) {
                val c = px[i]
                px[i] = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
            }
            return FrameSignature(px)
        }
    }
}
