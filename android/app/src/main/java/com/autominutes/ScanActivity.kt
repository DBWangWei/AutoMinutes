package com.autominutes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ViewfinderView

/** Portrait scan page in the app's own style: dark top bar, clear square window, white corner marks. */
class ScanActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.am_scan)
        findViewById<View>(R.id.am_scan_back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.am_scan_link).setOnClickListener { finish() }
        return findViewById(R.id.zxing_barcode_scanner)
    }
}

/** Replaces zxing's grey mask, red laser and yellow result dots. */
class ScanFrameView(context: Context, attrs: AttributeSet?) : ViewfinderView(context, attrs) {
    private val density = resources.displayMetrics.density
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 10, 14, 22) }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        refreshSizes()
        val frame = framingRect ?: return
        val r = 16f * density
        val window = RectF(frame)
        val mask = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            addRoundRect(window, r, r, Path.Direction.CW)
        }
        canvas.drawPath(mask, shade)
        val len = 28f * density
        val l = window.left; val t = window.top; val rr = window.right; val b = window.bottom
        fun bracket(x: Float, y: Float, dx: Float, dy: Float) {
            canvas.drawPath(Path().apply {
                moveTo(x, y + dy * len); lineTo(x, y + dy * r)
                quadTo(x, y, x + dx * r, y); lineTo(x + dx * len, y)
            }, corner)
        }
        bracket(l, t, 1f, 1f); bracket(rr, t, -1f, 1f); bracket(l, b, 1f, -1f); bracket(rr, b, -1f, -1f)
    }
}
