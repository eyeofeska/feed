package io.github.eyeofeska.feed

import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ZoomTest {
    private val view = ZoomView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 1080, 2340)
        setImageBitmap(Bitmap.createBitmap(1350, 1350, Bitmap.Config.ARGB_8888))
    }
    private val scale get() = FloatArray(9).also { view.imageMatrix.getValues(it) }[Matrix.MSCALE_X]
    private var time = 1000L

    private fun touch(action: Int, vararg at: Pair<Float, Float>) {
        time += 16
        val who = Array(at.size) { n -> MotionEvent.PointerProperties().apply { id = n; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val where = Array(at.size) { n -> MotionEvent.PointerCoords().apply { x = at[n].first; y = at[n].second; pressure = 1f; size = 1f } }
        view.onTouchEvent(MotionEvent.obtain(1000, time, action, at.size, who, where, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0))
    }

    private fun pinch(from: Float, to: Float) {
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        touch(MotionEvent.ACTION_DOWN, 540f to 1170f - from)
        touch(second, 540f to 1170f - from, 540f to 1170f + from)
        for (n in 1..30) (from + (to - from) * n / 30).let { touch(MotionEvent.ACTION_MOVE, 540f to 1170f - it, 540f to 1170f + it) }
        touch(second + 1, 540f to 1170f - to, 540f to 1170f + to)
        touch(MotionEvent.ACTION_UP, 540f to 1170f - to)
    }

    @Test fun `two fingers zoom in, and out no further than the whole chart`() {
        assertEquals(0.8f, scale, 0.001f)
        pinch(250f, 900f)
        assertTrue("$scale", scale > 2f)
        pinch(900f, 100f)
        pinch(900f, 100f)
        assertEquals(0.8f, scale, 0.001f)
    }
}
