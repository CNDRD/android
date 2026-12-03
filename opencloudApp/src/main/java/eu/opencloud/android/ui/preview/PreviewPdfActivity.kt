package eu.opencloud.android.ui.preview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import eu.opencloud.android.R
import eu.opencloud.android.ui.activity.enableEdgeToEdgePreSetContentView
import eu.opencloud.android.ui.activity.enableEdgeToEdgePostSetContentView
import timber.log.Timber
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.sqrt

/** Renders only the current page, with bounded bitmap memory and no network dependency. */
class PreviewPdfActivity : AppCompatActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    // Renderer and its descriptor belong exclusively to the worker thread.
    private var renderer: PdfRenderer? = null
    private lateinit var pageView: PdfPageView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var errorMessage: TextView
    private lateinit var previous: MaterialButton
    private lateinit var next: MaterialButton
    private var pageIndex = 0
    private var pageCount = 0
    private var generation = 0
    private var destroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgePreSetContentView(false)
        pageIndex = savedInstanceState?.getInt("page") ?: 0
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = MaterialToolbar(this).apply {
            title = intent.getStringExtra(EXTRA_TITLE)
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationOnClickListener { finish() }
            menu.add(R.string.actionbar_open_with).setOnMenuItemClickListener {
                try {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(intent.data, "application/pdf")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, getString(R.string.actionbar_open_with)))
                } catch (error: android.content.ActivityNotFoundException) {
                    Timber.w(error, "No external PDF reader available")
                    android.widget.Toast.makeText(this@PreviewPdfActivity,
                        R.string.file_list_no_app_for_file_type, android.widget.Toast.LENGTH_LONG).show()
                }
                true
            }
        }
        root.addView(toolbar)
        val pages = FrameLayout(this)
        pageView = PdfPageView(this) { delta ->
            if (!progress.isVisible) showPage(pageIndex + delta)
        }
        pages.addView(pageView, FrameLayout.LayoutParams(-1, -1))
        progress = ProgressBar(this)
        pages.addView(progress, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
        errorMessage = TextView(this).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(24, 24, 24, 24)
            setText(R.string.pdf_open_error)
            isVisible = false
        }
        pages.addView(errorMessage, FrameLayout.LayoutParams(-1, -1))
        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))
        val controls = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER }
        previous = MaterialButton(this).apply {
            setText(R.string.pdf_previous)
            setOnClickListener { showPage(pageIndex - 1) }
        }
        next = MaterialButton(this).apply {
            setText(R.string.pdf_next)
            setOnClickListener { showPage(pageIndex + 1) }
        }
        status = TextView(this).apply { gravity = android.view.Gravity.CENTER }
        controls.addView(previous)
        controls.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(next)
        root.addView(controls)
        setContentView(root)
        enableEdgeToEdgePostSetContentView { root.updatePadding(left = it.left, top = it.top, right = it.right, bottom = it.bottom) }
        updateControls()
        worker.execute {
            try {
                val descriptor = contentResolver.openFileDescriptor(requireNotNull(intent.data), "r")
                    ?: error("Missing PDF descriptor")
                val opened = try { PdfRenderer(descriptor) } catch (error: Exception) {
                    descriptor.close()
                    throw error
                }
                renderer = opened
                val count = opened.pageCount
                require(count > 0) { "Empty PDF" }
                runOnUiThread {
                    if (!destroyed) {
                        pageCount = count
                        pageView.post { if (!destroyed) showPage(pageIndex.coerceIn(0, count - 1)) }
                    }
                }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun updateControls() {
        previous.isEnabled = pageCount > 0 && pageIndex > 0 && !progress.isVisible
        next.isEnabled = pageCount > 0 && pageIndex < pageCount - 1 && !progress.isVisible
    }

    private fun showPage(index: Int) {
        if (index !in 0 until pageCount || destroyed) return
        errorMessage.isVisible = false
        pageIndex = index
        val request = ++generation
        progress.isVisible = true
        pageView.setPage(null)
        status.text = getString(R.string.pdf_page_number, index + 1, pageCount)
        updateControls()
        val targetWidth = pageView.width.coerceAtLeast(resources.displayMetrics.widthPixels) * 2
        worker.execute {
            try {
                val bitmap = requireNotNull(renderer).openPage(index).use { page ->
                    val scale = min(targetWidth.toDouble() / page.width,
                        min(4096.0 / maxOf(page.width, page.height),
                            sqrt(8_000_000.0 / (page.width.toDouble() * page.height))))
                    val result = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    try {
                        result.eraseColor(Color.WHITE)
                        page.render(result, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        result
                    } catch (error: Exception) {
                        result.recycle()
                        throw error
                    }
                }
                runOnUiThread {
                    if (destroyed || request != generation) {
                        bitmap.recycle()
                    } else {
                        pageView.setPage(bitmap)
                        progress.isVisible = false
                        updateControls()
                    }
                }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun showError(error: Exception) {
        Timber.w(error, "Unable to render PDF")
        runOnUiThread {
            if (!destroyed) {
                progress.isVisible = false
                errorMessage.isVisible = true
                updateControls()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", pageIndex)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        destroyed = true
        worker.execute { renderer?.close(); renderer = null }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TITLE = "pdf_title"

        @JvmStatic
        fun isPdf(mimeType: String?, fileName: String): Boolean =
            mimeType?.substringBefore(';')?.trim().equals("application/pdf", ignoreCase = true) ||
                fileName.endsWith(".pdf", ignoreCase = true)
    }
}

/** Pinch, double-tap and pan within a page; swipe horizontally at fit size to turn pages. */
private class PdfPageView(context: Context, private val turnPage: (Int) -> Unit) : View(context) {
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var scaling = false
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scaling = true
            zoom = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
            constrainOffsets()
            invalidate()
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onDoubleTap(event: MotionEvent): Boolean {
            zoom = if (zoom > 1f) 1f else 2.5f
            offsetX = 0f
            offsetY = 0f
            invalidate()
            return true
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (zoom > 1f && !pinch.isInProgress) {
                offsetX -= distanceX
                offsetY -= distanceY
                constrainOffsets()
                invalidate()
            }
            return true
        }
        override fun onFling(first: MotionEvent?, current: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (!scaling && zoom == 1f && first != null &&
                kotlin.math.abs(current.x - first.x) > 64 * resources.displayMetrics.density &&
                kotlin.math.abs(velocityX) > kotlin.math.abs(velocityY)) {
                turnPage(if (velocityX < 0) 1 else -1)
            }
            return true
        }
    })

    init { contentDescription = context.getString(R.string.pdf_page_description) }

    fun setPage(page: Bitmap?) {
        bitmap = page
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        invalidate()
    }

    private fun constrainOffsets() {
        val page = bitmap ?: return
        val scale = min(width.toFloat() / page.width, height.toFloat() / page.height) * zoom
        val maxX = ((page.width * scale - width) / 2).coerceAtLeast(0f)
        val maxY = ((page.height * scale - height) / 2).coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val page = bitmap ?: return
        val scale = min(width.toFloat() / page.width, height.toFloat() / page.height) * zoom
        val left = (width - page.width * scale) / 2 + offsetX
        val top = (height - page.height * scale) / 2 + offsetY
        canvas.drawBitmap(page, null, RectF(left, top, left + page.width * scale, top + page.height * scale), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) scaling = false
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
