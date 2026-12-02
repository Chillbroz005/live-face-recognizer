package com.example.scanme

import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val matrixValues = FloatArray(9)
    private val currentMatrix = Matrix()
    private val prevMatrix = Matrix()

    private val startPoint = PointF()
    private val midPoint = PointF()

    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 5f

    private var mode = NONE

    companion object {
        private const val NONE = 0
        private const val DRAG = 1
        private const val ZOOM = 2
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val scaleFactor = detector.scaleFactor
                val newScale = currentScale * scaleFactor

                if (newScale in minScale..maxScale) {
                    currentScale = newScale
                    currentMatrix.postScale(scaleFactor, scaleFactor, detector.focusX, detector.focusY)
                    fixTranslation()
                    imageMatrix = currentMatrix
                }
                return true
            }
        }
    )

    private val doubleTapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    resetZoom()
                } else {
                    resetZoom()
                    currentScale = 2.5f
                    currentMatrix.postScale(2.5f, 2.5f, e.x, e.y)
                    fixTranslation()
                    imageMatrix = currentMatrix
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    fun resetZoom() {
        currentScale = 1f
        currentMatrix.reset()
        fitCenter()
        imageMatrix = currentMatrix
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitCenter()
    }

    private fun fitCenter() {
        val drawable = drawable ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        val drawableWidth = drawable.intrinsicWidth.toFloat()
        val drawableHeight = drawable.intrinsicHeight.toFloat()

        if (drawableWidth <= 0 || drawableHeight <= 0) return

        val scale = minOf(viewWidth / drawableWidth, viewHeight / drawableHeight)
        val dx = (viewWidth - drawableWidth * scale) / 2f
        val dy = (viewHeight - drawableHeight * scale) / 2f

        currentMatrix.setScale(scale, scale)
        currentMatrix.postTranslate(dx, dy)
        imageMatrix = currentMatrix
    }

    private fun fixTranslation() {
        val drawable = drawable ?: return
        currentMatrix.getValues(matrixValues)

        val transX = matrixValues[Matrix.MTRANS_X]
        val transY = matrixValues[Matrix.MTRANS_Y]
        val scaleX = matrixValues[Matrix.MSCALE_X]
        val scaleY = matrixValues[Matrix.MSCALE_Y]

        val origW = drawable.intrinsicWidth * scaleX
        val origH = drawable.intrinsicHeight * scaleY
        val viewW = width.toFloat()
        val viewH = height.toFloat()

        var fixX = 0f
        var fixY = 0f

        if (origW < viewW) {
            fixX = (viewW - origW) / 2f - transX
        } else if (transX > 0) {
            fixX = -transX
        } else if (transX + origW < viewW) {
            fixX = viewW - (transX + origW)
        }

        if (origH < viewH) {
            fixY = (viewH - origH) / 2f - transY
        } else if (transY > 0) {
            fixY = -transY
        } else if (transY + origH < viewH) {
            fixY = viewH - (transY + origH)
        }

        currentMatrix.postTranslate(fixX, fixY)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        doubleTapDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)

        when (event.action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_DOWN -> {
                prevMatrix.set(currentMatrix)
                startPoint.set(event.x, event.y)
                mode = DRAG
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                mode = ZOOM
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == DRAG && currentScale > 1f) {
                    val dx = event.x - startPoint.x
                    val dy = event.y - startPoint.y
                    currentMatrix.set(prevMatrix)
                    currentMatrix.postTranslate(dx, dy)
                    fixTranslation()
                    imageMatrix = currentMatrix
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                mode = NONE
            }
        }
        return true
    }
}
