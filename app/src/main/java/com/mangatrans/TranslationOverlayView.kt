package com.mangatrans

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.text.LineBreakConfig
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 전체를 덮는 투명한 뷰. 번역 영역마다 흰 바탕을 깔고 한국어 대사를 그립니다.
 * 터치는 받지 않으므로(FLAG_NOT_TOUCHABLE) 아래 만화 앱을 그대로 조작할 수 있습니다.
 */
class TranslationOverlayView(context: Context) : View(context) {

    private class Item(val rect: RectF, val layout: StaticLayout, val textTop: Float)

    private val density = resources.displayMetrics.density
    private val screenW = resources.displayMetrics.widthPixels.toFloat()
    private val items = ArrayList<Item>()
    private val loc = IntArray(2)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x40000000
        strokeWidth = density
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    val isShowing get() = items.isNotEmpty()

    fun show(regions: List<Region>) {
        items.clear()
        for (r in regions) items += layoutRegion(r)
        invalidate()
    }

    fun clear() {
        if (items.isEmpty()) return
        items.clear()
        invalidate()
    }

    private fun layoutRegion(r: Region): Item {
        val pad = 3 * density
        val rect = RectF(r.box).apply { inset(-pad, -pad) }
        // 세로쓰기 말풍선은 폭이 좁아 가로쓰기 한국어가 너무 작아지므로, 가운데를 기준으로 넓힙니다.
        if (rect.width() < rect.height() * 0.6f) {
            val target = min(rect.height() * 0.75f, max(rect.width() * 2.2f, 60 * density))
            val cx = rect.centerX()
            rect.left = cx - target / 2
            rect.right = cx + target / 2
        }
        if (rect.left < 0) rect.offset(-rect.left, 0f)
        if (rect.right > screenW) rect.offset(screenW - rect.right, 0f)
        rect.left = max(rect.left, 0f)

        val inner = 4 * density
        val maxW = max((rect.width() - inner * 2).toInt(), 1)
        val maxH = rect.height() - inner * 2
        val minSize = 9 * density
        var size = min(maxH / 1.3f, 22 * density).coerceAtLeast(minSize)
        var layout: StaticLayout
        while (true) {
            textPaint.textSize = size
            layout = buildLayout(r.translated, maxW)
            if (layout.height <= maxH || size <= minSize) break
            size = max(size * 0.9f, minSize)
        }
        // 최소 글자 크기로도 넘치면 박스를 아래로 늘립니다.
        if (layout.height > maxH) rect.bottom = rect.top + layout.height + inner * 2
        val textTop = rect.top + (rect.height() - layout.height) / 2
        return Item(rect, layout, textTop)
    }

    private fun buildLayout(text: String, width: Int): StaticLayout {
        val b = StaticLayout.Builder.obtain(text, 0, text.length, TextPaint(textPaint), width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
        if (Build.VERSION.SDK_INT >= 33) {
            // 한국어를 어절 단위로 줄바꿈합니다.
            b.setLineBreakConfig(
                LineBreakConfig.Builder().setLineBreakWordStyle(LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE).build()
            )
        }
        return b.build()
    }

    override fun onDraw(canvas: Canvas) {
        if (items.isEmpty()) return
        // 번역 좌표는 화면 기준이므로, 이 뷰의 화면 위치만큼 되돌려 그립니다.
        getLocationOnScreen(loc)
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val radius = 8 * density
        for (it in items) {
            canvas.drawRoundRect(it.rect, radius, radius, bgPaint)
            canvas.drawRoundRect(it.rect, radius, radius, borderPaint)
            canvas.save()
            canvas.translate(it.rect.left + (it.rect.width() - it.layout.width) / 2, it.textTop)
            it.layout.draw(canvas)
            canvas.restore()
        }
        canvas.restore()
    }
}
