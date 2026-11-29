package com.clipmesh.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Bounded, visible-only previews of the existing encrypted payload. Never writes a thumbnail cache. */
internal class HistoryImagePreview(context: Context, private val item: HistoryClip) : FrameLayout(context) {
    companion object {
        const val MAX_WIDTH = 704
        const val MAX_HEIGHT = 448
        private val decoders = ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
            { action -> Thread(action, "clipmesh-image-preview").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
    }
    private val app = context.applicationContext
    private val ui = MobileUi(context)
    private val image = ImageView(context).apply {
        id = R.id.history_image_thumbnail; scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = "历史图片预览"; setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
    }
    private val message = ui.text("正在加载图片", 13f, MobileUi.muted).apply { gravity = Gravity.CENTER }
    private val visibleRect = Rect()
    private var observer: ViewTreeObserver? = null
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updateVisibility() }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { updateVisibility() }
    private var pending: FutureTask<Unit>? = null
    private var generation = 0L
    private var active = true
    private var wasVisible = false
    private var completed = false
    init {
        layoutParams = android.widget.LinearLayout.LayoutParams(-1, ui.dp(200))
        background = ui.shape(MobileUi.background, 14); clipToOutline = true
        addView(image, LayoutParams(-1, -1)); addView(message, LayoutParams(-1, -1))
    }
    fun setActive(value: Boolean) { active = value; if (!value) release(); else updateVisibility() }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observer = viewTreeObserver.also { it.addOnScrollChangedListener(scroll); it.addOnGlobalLayoutListener(layout) }
        post { updateVisibility() }
    }
    override fun onDetachedFromWindow() {
        observer?.takeIf { it.isAlive }?.let { it.removeOnScrollChangedListener(scroll); it.removeOnGlobalLayoutListener(layout) }
        observer = null; release(); super.onDetachedFromWindow()
    }
    private fun release() {
        ++generation; pending?.let { it.cancel(true); decoders.remove(it) }; pending = null
        image.setImageDrawable(null); message.visibility = View.VISIBLE; message.text = "正在加载图片"
        completed = false; wasVisible = false
    }
    private fun updateVisibility() {
        val visible = active && isAttachedToWindow && isShown && getGlobalVisibleRect(visibleRect) && visibleRect.width() > 0 && visibleRect.height() > 0
        if (!visible) { if (wasVisible) release(); return }
        wasVisible = true
        if (completed || pending != null) return
        val request = generation
        val task = FutureTask<Unit> {
            val bitmap = try { decode() } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            if (Thread.currentThread().isInterrupted) { bitmap?.recycle(); return@FutureTask Unit }
            post {
                if (generation != request || !active || !isAttachedToWindow || !wasVisible || DeviceSecurity.locked(app)) {
                    bitmap?.recycle()
                } else {
                    pending = null; completed = true
                    if (bitmap == null) message.text = "图片预览不可用"
                    else { image.setImageBitmap(bitmap); message.visibility = View.GONE }
                }
            }
            Unit
        }
        pending = task; decoders.execute(task)
    }
    private fun decode(): Bitmap {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        DeviceSecurity.requireUnlocked(app)
        val bytes = ClipboardHistory(app.filesDir).read(item)
        try {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width; val height = info.size.height
                if (width <= 0 || height <= 0 || width.toLong() * height > 100_000_000L) throw IOException("Image exceeds preview dimensions")
                val scale = minOf(1.0, MAX_WIDTH.toDouble() / width, MAX_HEIGHT.toDouble() / height)
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
        } finally { bytes.fill(0) }
    }
}
