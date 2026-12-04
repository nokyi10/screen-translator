package com.example.screentranslator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private fun Context.dp(v: Float) = v * resources.displayMetrics.density
private fun Context.sp(v: Float) = v * resources.displayMetrics.scaledDensity

/** 만화 모드: 원래 말풍선 자리 위에 번역문을 그린다. (터치는 아래 앱으로 통과) */
class MangaOverlayView(context: Context) : View(context) {

    private class Item(val rect: RectF, val layout: StaticLayout, val pad: Float)

    private val items = ArrayList<Item>()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33000000"); style = Paint.Style.STROKE; strokeWidth = context.dp(1f)
    }

    /** bubbles: 화면 좌표로 변환된 말풍선 목록 */
    fun setBubbles(bubbles: List<Bubble>, screenW: Int, screenH: Int) {
        items.clear()
        val pad = context.dp(4f)
        val minW = context.dp(70f)
        val maxSize = context.sp(16f)
        val minSize = context.sp(9f)
        for (b in bubbles) {
            val r = RectF(b.box)
            if (r.width() < minW) { val cx = r.centerX(); r.left = cx - minW / 2; r.right = cx + minW / 2 }
            if (r.left < 0) r.offset(-r.left, 0f)
            if (r.right > screenW) r.offset(screenW - r.right, 0f)

            val innerW = (r.width() - pad * 2).toInt().coerceAtLeast(1)
            var size = maxSize
            var layout: StaticLayout
            while (true) {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK; textSize = size; typeface = Typeface.DEFAULT_BOLD
                }
                layout = StaticLayout.Builder.obtain(b.text, 0, b.text.length, paint, innerW)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setLineSpacing(0f, 1.05f)
                    .build()
                if (layout.height <= r.height() - pad * 2 || size <= minSize) break
                size -= context.sp(1f)
            }
            // 글자가 넘치면 상자를 세로로 늘림
            val need = layout.height + pad * 2
            if (need > r.height()) {
                val cy = r.centerY()
                r.top = cy - need / 2; r.bottom = cy + need / 2
                if (r.top < 0) r.offset(0f, -r.top)
                if (r.bottom > screenH) r.offset(0f, screenH - r.bottom)
            }
            items += Item(r, layout, pad)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = context.dp(10f)
        for (it in items) {
            canvas.drawRoundRect(it.rect, radius, radius, bgPaint)
            canvas.drawRoundRect(it.rect, radius, radius, borderPaint)
            canvas.save()
            canvas.translate(it.rect.left + it.pad, it.rect.top + (it.rect.height() - it.layout.height) / 2)
            it.layout.draw(canvas)
            canvas.restore()
        }
    }
}

/** 소설 모드: 화면 아래쪽 스크롤 패널 */
@SuppressLint("SetTextI18n")
class NovelPanelView(context: Context, onClose: () -> Unit) : LinearLayout(context) {

    private val body = TextView(context).apply {
        setTextColor(Color.parseColor("#EEEEEE"))
        textSize = 16f
        setLineSpacing(0f, 1.4f)
        setTextIsSelectable(false)
    }
    private val scroll = ScrollView(context).apply { addView(body) }

    init {
        orientation = VERTICAL
        val p = context.dp(14f).toInt()
        setPadding(p, p / 2, p, p)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#F0202124"))
            cornerRadii = FloatArray(8) { i -> if (i < 4) context.dp(16f) else 0f }
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = "번역"; setTextColor(Color.parseColor("#FFC107")); textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply {
                text = "닫기"; setOnClickListener { onClose() }
            })
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setText(text: String) {
        body.text = text
        scroll.scrollTo(0, 0)
    }
}

/** 떠 있는 '번역' 버튼 */
class FloatingButton(context: Context) : TextView(context) {
    enum class State { IDLE, WORKING }

    var auto = false
        set(v) { field = v; refresh() }
    var state = State.IDLE
        set(v) { field = v; refresh() }

    private val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL }

    init {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        background = bg
        elevation = context.dp(6f)
        refresh()
    }

    private fun refresh() {
        val color = when {
            state == State.WORKING -> "#FF9800"
            auto -> "#2E7D32"
            else -> "#3F51B5"
        }
        bg.setColor(Color.parseColor(color))
        bg.setStroke(context.dp(2f).toInt(), Color.WHITE)
        text = when {
            state == State.WORKING -> "···"
            auto -> "자동"
            else -> "번역"
        }
        alpha = 0.9f
    }
}
