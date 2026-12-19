package com.menpareja.traductor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View

/** Una traducción colocada debajo del texto original que se ve en pantalla. */
data class OverlayItem(
    val source: Rect,          // dónde está el texto original, en coordenadas de pantalla
    val lines: Int,            // cuántas líneas tiene el original
    val original: String,
    val translated: String,
    val pinyin: String?
)

/** Capa transparente a pantalla completa que dibuja las cajitas de traducción. */
class OverlayView(context: Context) : View(context) {

    var onItemTapped: ((OverlayItem) -> Unit)? = null
    var onOutsideTapped: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var items: List<OverlayItem> = emptyList()
    private val drawn = mutableListOf<Pair<RectF, OverlayItem>>()
    private var highlighted: OverlayItem? = null

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFF4C2") }
    private val bgOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DCE7FF") }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = Color.parseColor("#C98B00")
    }
    private val borderOn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = Color.parseColor("#2457D6")
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A1A1A") }
    private val pinyinPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5A4A1A") }
    private val loc = IntArray(2)

    fun setItems(newItems: List<OverlayItem>) {
        items = newItems
        if (highlighted != null && newItems.none { it.original == highlighted!!.original }) highlighted = null
        invalidate()
    }

    fun highlight(item: OverlayItem?) { highlighted = item; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawn.clear()
        getLocationOnScreen(loc)
        val pad = 5 * density
        val gap = 3 * density
        val minW = 140 * density
        val occupied = mutableListOf<RectF>()

        for (item in items) {
            val src = RectF(item.source).apply { offset(-loc[0].toFloat(), -loc[1].toFloat()) }
            // Tamaño de letra parecido al original, dentro de un rango legible.
            val lineH = src.height() / item.lines.coerceAtLeast(1)
            val size = (lineH * 0.72f).coerceIn(11 * density, 22 * density)
            textPaint.textSize = size
            pinyinPaint.textSize = size * 0.8f

            val maxW = (width - src.left - 4 * density).coerceAtLeast(minW)
            val innerW = src.width().coerceAtLeast(minW).coerceAtMost(maxW).toInt() - (2 * pad).toInt()
            if (innerW <= 0) continue
            val main = layout(item.translated, textPaint, innerW)
            val py = item.pinyin?.takeIf { it.isNotBlank() }?.let { layout(it, pinyinPaint, innerW) }
            val boxH = main.height + (py?.height ?: 0) + 2 * pad
            val boxW = maxOf(main.widest(), py?.widest() ?: 0f) + 2 * pad

            var top = src.bottom + gap
            if (top + boxH > height) top = src.top - gap - boxH   // sin sitio debajo: va encima
            val box = RectF(src.left, top, src.left + boxW, top + boxH)
            // Si choca con otra cajita, la bajamos un poco.
            for (o in occupied) if (RectF.intersects(o, box)) box.offsetTo(box.left, o.bottom + gap)
            occupied += box

            val on = highlighted?.original == item.original
            val r = 8 * density
            canvas.drawRoundRect(box, r, r, if (on) bgOn else bg)
            canvas.drawRoundRect(box, r, r, if (on) borderOn else border)
            canvas.save()
            canvas.translate(box.left + pad, box.top + pad)
            main.draw(canvas)
            if (py != null) { canvas.translate(0f, main.height.toFloat()); py.draw(canvas) }
            canvas.restore()
            drawn += box to item
        }
    }

    private fun layout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.1f)
            .setIncludePad(false)
            .build()

    private fun StaticLayout.widest(): Float = (0 until lineCount).maxOfOrNull { getLineWidth(it) } ?: 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        val hit = drawn.lastOrNull { it.first.contains(event.x, event.y) }?.second
        if (hit != null) onItemTapped?.invoke(hit) else onOutsideTapped?.invoke()
        return true
    }
}
