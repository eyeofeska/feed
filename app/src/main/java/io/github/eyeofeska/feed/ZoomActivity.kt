package io.github.eyeofeska.feed

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.Toast
import kotlin.concurrent.thread

/** A whole infographic on the full screen: pinch, drag, and double tap to zoom. */
class ZoomActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val key = intent.getStringExtra(Taps.WHICH)?.takeIf { it.matches(Regex("[0-9a-f]{12}")) } ?: return finish()
        val view = ZoomView(this)
        view.contentDescription = getString(R.string.zoomed)
        setContentView(view)
        window.insetsController?.hide(WindowInsets.Type.statusBars())
        thread {
            val picture = if (Net.loadChart(applicationContext, key)) BitmapFactory.decodeFile(Net.chart(this, key).path) else null
            runOnUiThread {
                if (picture != null) view.setImageBitmap(picture)
                else if (!isDestroyed) { Toast.makeText(this, R.string.no_chart, Toast.LENGTH_LONG).show(); finish() }
            }
        }
    }
}

class ZoomView(ctx: Context) : ImageView(ctx) {
    private val shown = Matrix()
    private var least = 1f   // the scale at which all of it fits
    private val now get() = FloatArray(9).also(shown::getValues)[Matrix.MSCALE_X]

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom(now * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })
    private val drag = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(first: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            shown.postTranslate(-dx, -dy)
            settle()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoom(if (now > least * 1.1f) least else least * 2.5f, e.x, e.y)
            return true
        }
    })

    init { scaleType = ScaleType.MATRIX }

    override fun setImageBitmap(picture: android.graphics.Bitmap?) { super.setImageBitmap(picture); fit() }
    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { super.onSizeChanged(w, h, oldW, oldH); fit() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        drag.onTouchEvent(e)
        return true
    }

    private fun fit() {
        val d = drawable ?: return
        if (width == 0) return
        least = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        shown.setScale(least, least)
        settle()
    }

    private fun zoom(to: Float, x: Float, y: Float) {
        val by = to.coerceIn(least, least * 8) / now
        shown.postScale(by, by, x, y)
        settle()
    }

    /** Keeps the picture on the screen, and in the middle where it is smaller. */
    private fun settle() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat()).also(shown::mapRect)
        fun move(from: Float, to: Float, room: Int) = when {
            to - from <= room -> (room - from - to) / 2
            from > 0 -> -from
            to < room -> room - to
            else -> 0f
        }
        shown.postTranslate(move(r.left, r.right, width), move(r.top, r.bottom, height))
        imageMatrix = shown
    }
}
