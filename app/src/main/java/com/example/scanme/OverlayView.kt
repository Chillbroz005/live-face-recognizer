package com.example.scanme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

data class FaceBox(
    val rect: RectF,
    val label: String,
    val isMatched: Boolean,
    val isBodyTracked: Boolean = false
)

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val boxes = mutableListOf<FaceBox>()
    private var status: String? = null

    private val matchedBoxPaint = Paint().apply {
        color = 0xFF10B981.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 6f
        isAntiAlias = true
    }

    private val scanningBoxPaint = Paint().apply {
        color = 0xFF06B6D4.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
    }

    private val bodyTrackedBoxPaint = Paint().apply {
        color = 0xFFF59E0B.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(16f, 12f), 0f)
        isAntiAlias = true
    }

    private val textBgPaint = Paint().apply {
        color = 0xCC0F172A.toInt()
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    private val textPaint = Paint().apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 38f
        isAntiAlias = true
        isFakeBoldText = true
    }

    fun updateBoxes(newBoxes: List<FaceBox>) {
        clearStatus()
        boxes.clear()
        boxes.addAll(newBoxes)
        postInvalidate()
    }

    fun showStatus(message: String) {
        if (status == message) return
        boxes.clear()
        status = message
        contentDescription = message
        postInvalidate()
    }

    private fun clearStatus() {
        if (status == null) return
        status = null
        contentDescription = null
    }

    fun clearBoxes() {
        clearStatus()
        boxes.clear()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        status?.let { message ->
            val x = (width - textPaint.measureText(message)) / 2f
            canvas.drawText(message, x, (height - textPaint.ascent() - textPaint.descent()) / 2f, textPaint)
        }
        for (box in boxes) {
            val paint = when {
                box.isMatched -> matchedBoxPaint
                box.isBodyTracked -> bodyTrackedBoxPaint
                else -> scanningBoxPaint
            }
            canvas.drawRoundRect(box.rect, 16f, 16f, paint)

            val text = box.label
            val textWidth = textPaint.measureText(text)
            val textHeight = 44f
            val isNearTop = (box.rect.top - textHeight - 8f < 0)
            val bgRect = if (isNearTop) {
                RectF(box.rect.left, box.rect.bottom, box.rect.left + textWidth + 24f, box.rect.bottom + textHeight + 8f)
            } else {
                RectF(box.rect.left, box.rect.top - textHeight - 8f, box.rect.left + textWidth + 24f, box.rect.top)
            }
            val textY = if (isNearTop) {
                box.rect.bottom + textHeight - 4f
            } else {
                box.rect.top - 12f
            }
            canvas.drawRoundRect(bgRect, 8f, 8f, textBgPaint)
            canvas.drawText(text, box.rect.left + 12f, textY, textPaint)
        }
    }
}
