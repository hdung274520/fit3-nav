package com.fit3nav.bridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Live 256:402 Watch Mirror preview matching Fit3's Automotive OLED Cockpit UI.
 */
class WatchPreviewView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private var nav: NavData? = null
    private var transportLabel: String = "SPP"

    private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A313D") }
    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#12161C") }
    private val roadCardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#161B22") }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val pillText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val distPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val roadPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val etaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
        color = Color.parseColor("#9BA7B4")
    }

    private var showMap = true
    private val mapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val tmpRect = RectF()
    private val tmpPath = Path()

    init {
        // Same as on the watch: a tap switches between map and cockpit.
        setOnClickListener { showMap = !showMap; invalidate() }
    }

    fun update(data: NavData?, mode: TransportMode) {
        nav = data
        transportLabel = when (mode) {
            TransportMode.BRIDGE -> "BRIDGE"
            TransportMode.RFCOMM -> "SPP"
            TransportMode.BOTH -> "SPP"
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxH = (resources.displayMetrics.density * 300f).toInt()
        val desiredW = (maxH * 256f / 402f).toInt()
        val w = resolveSize(desiredW, widthMeasureSpec)
        val h = (w * 402f / 256f).toInt().coerceAtMost(maxH)
        setMeasuredDimension((h * 256f / 402f).toInt(), h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w / 256f, h / 402f)

        // Outer bezel
        tmpRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(tmpRect, 34f * s, 34f * s, bezelPaint)
        tmpRect.set(4f * s, 4f * s, w - 4f * s, h - 4f * s)
        canvas.drawRoundRect(tmpRect, 30f * s, 30f * s, screenPaint)

        val d = nav
        val active = d != null && d.active
        val arrow = if (active) d!!.arrow else ArrowType.NONE

        val accent: Int
        val pillBg: Int
        val distColor: Int
        when {
            !active -> {
                accent = Color.parseColor("#242A33")
                pillBg = Color.parseColor("#161B22")
                distColor = Color.parseColor("#9BA7B4")
            }
            arrow == ArrowType.ARRIVE || arrow == ArrowType.ROUNDABOUT -> {
                accent = Color.parseColor("#29B6F6")
                pillBg = Color.parseColor("#0C4270")
                distColor = accent
            }
            d!!.urgent -> {
                accent = Color.parseColor("#FFC107")
                pillBg = Color.parseColor("#3D2800")
                distColor = accent
            }
            else -> {
                accent = Color.parseColor("#00E676")
                pillBg = Color.parseColor("#0A3D28")
                distColor = Color.WHITE
            }
        }

        val map = NavBus.map
        if (map != null && showMap) {
            drawMapPage(canvas, s, map, d, arrow, accent, distColor)
            return
        }

        // Top pills
        pillPaint.color = pillBg
        tmpRect.set(8f * s, 10f * s, 90f * s, 34f * s)
        canvas.drawRoundRect(tmpRect, 99f * s, 99f * s, pillPaint)
        pillText.textSize = 14f * s
        pillText.color = if (active) accent else Color.parseColor("#9BA7B4")
        canvas.drawText(if (active) transportLabel else "WAIT", 49f * s, 27f * s, pillText)

        pillPaint.color = Color.parseColor("#3D2800")
        tmpRect.set(166f * s, 10f * s, 248f * s, 34f * s)
        canvas.drawRoundRect(tmpRect, 99f * s, 99f * s, pillPaint)
        pillText.color = Color.parseColor("#FFC107")
        canvas.drawText("AWAKE", 207f * s, 27f * s, pillText)

        // Hero card with accent glow ring
        tmpRect.set(8f * s, 42f * s, 248f * s, 190f * s)
        canvas.drawRoundRect(tmpRect, 26f * s, 26f * s, cardPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 3.5f * s
        canvas.drawRoundRect(tmpRect, 26f * s, 26f * s, strokePaint)

        // Draw crisp vector arrow inside hero card
        val arrowColor = if (active) accent else Color.parseColor("#6B7785")
        drawVectorArrow(canvas, arrow, 128f * s, 104f * s, s, arrowColor)

        pillText.textSize = 14f * s
        pillText.color = if (active) accent else Color.parseColor("#9BA7B4")
        canvas.drawText(hintFor(arrow, active), 128f * s, 174f * s, pillText)

        // Distance (auto-fit width inside bezel)
        val distText = if (active && d!!.distance.isNotEmpty()) d.distance else "--"
        distPaint.color = distColor
        var dSize = if (distText.length > 8) 32f * s else 44f * s
        distPaint.textSize = dSize
        val maxDistW = 224f * s
        while (dSize > 18f * s && distPaint.measureText(distText) > maxDistW) {
            dSize -= 2f * s
            distPaint.textSize = dSize
        }
        canvas.drawText(distText, 128f * s, 236f * s, distPaint)

        // Road box
        tmpRect.set(10f * s, 254f * s, 246f * s, 354f * s)
        canvas.drawRoundRect(tmpRect, 18f * s, 18f * s, roadCardPaint)

        val roadText = if (active) d!!.road else "Chọn điểm đến"
        roadPaint.color = if (active) Color.WHITE else Color.parseColor("#9BA7B4")
        roadPaint.textSize = 24f * s
        val sl = StaticLayout.Builder.obtain(roadText, 0, roadText.length, roadPaint, (224f * s).toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
        canvas.save()
        val textY = 304f * s - sl.height / 2f
        canvas.translate(16f * s, textY)
        sl.draw(canvas)
        canvas.restore()

        // ETA footer
        val etaText = if (active) d!!.eta else "trên điện thoại"
        etaPaint.textSize = 16f * s
        canvas.drawText(etaText, 128f * s, 380f * s, etaPaint)
    }

    /** Map page of the watch: turn 0..92, map 92..332, street 332..402. */
    private fun drawMapPage(c: Canvas, s: Float, map: ByteArray, d: NavData?, arrow: ArrowType, accent: Int, distColor: Int) {
        val active = d != null && d.active
        drawVectorArrow(c, arrow, 38f * s, 48f * s, s * 0.6f, if (active) accent else Color.parseColor("#6B7785"))
        distPaint.textAlign = Paint.Align.LEFT
        distPaint.color = if (active) distColor else Color.WHITE
        distPaint.textSize = (if ((d?.distance?.length ?: 0) > 6) 36f else 48f) * s
        c.drawText(d?.distance.orEmpty(), 66f * s, 50f * s, distPaint)
        distPaint.textAlign = Paint.Align.CENTER
        roadPaint.textSize = 22f * s
        roadPaint.color = Color.parseColor("#9BA7B4")
        c.drawText(if (active) d!!.eta else "Chưa dẫn đường", 66f * s, 80f * s, roadPaint)

        c.save()
        c.translate(0f, 92f * s)
        c.clipRect(4f * s, 0f, (MapBlock.W - 4) * s, MapBlock.H * s)
        val k = if (MapBlock.isNear(map)) 2f else 1f
        fun px(v: Int, centre: Int) = (centre + (v - centre) * k) * s
        val lines = mutableListOf<Pair<Int, IntArray>>()
        MapBlock.forEachLine(map) { cls, p -> lines += cls to p }
        for ((cls, p) in lines.asReversed()) { // least important first
            mapPaint.color = MAP_COLORS[cls - 1]
            mapPaint.strokeWidth = MAP_WIDTHS[cls - 1] * s
            tmpPath.reset()
            tmpPath.moveTo(px(p[0], MapBlock.POS_X), px(p[1], MapBlock.POS_Y))
            for (i in 2 until p.size step 2) tmpPath.lineTo(px(p[i], MapBlock.POS_X), px(p[i + 1], MapBlock.POS_Y))
            c.drawPath(tmpPath, mapPaint)
        }
        val x = MapBlock.POS_X * s
        val y = MapBlock.POS_Y * s
        tmpPath.reset()
        tmpPath.moveTo(x, y - 14f * s)
        tmpPath.lineTo(x + 12f * s, y + 10f * s)
        tmpPath.lineTo(x, y + 5f * s)
        tmpPath.lineTo(x - 12f * s, y + 10f * s)
        tmpPath.close()
        mapPaint.color = Color.BLACK
        mapPaint.strokeWidth = 6f * s
        c.drawPath(tmpPath, mapPaint)
        arrowFill.color = Color.WHITE
        c.drawPath(tmpPath, arrowFill)
        c.restore()

        roadPaint.color = Color.WHITE
        val road = d?.road.orEmpty()
        val sl = StaticLayout.Builder.obtain(road, 0, road.length, roadPaint, (228f * s).toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
        c.save()
        c.translate(14f * s, 338f * s)
        sl.draw(c)
        c.restore()
    }

    private companion object {
        // Colours and widths of watch/nav_map.h
        val MAP_COLORS = intArrayOf(0xFF4A5666.toInt(), 0xFF7D8A9A.toInt(), 0xFFC4CFDA.toInt(), 0xFF29B6F6.toInt())
        val MAP_WIDTHS = floatArrayOf(3.1f, 4.7f, 5.9f, 8.6f)
    }

    private fun hintFor(a: ArrowType, active: Boolean): String = if (!active) "READY" else when (a) {
        ArrowType.NONE -> "READY"
        ArrowType.STRAIGHT -> "GO STRAIGHT"
        ArrowType.LEFT -> "TURN LEFT"
        ArrowType.RIGHT -> "TURN RIGHT"
        ArrowType.SLIGHT_LEFT -> "SLIGHT LEFT"
        ArrowType.SLIGHT_RIGHT -> "SLIGHT RIGHT"
        ArrowType.SHARP_LEFT -> "SHARP LEFT"
        ArrowType.SHARP_RIGHT -> "SHARP RIGHT"
        ArrowType.UTURN_LEFT -> "U-TURN LEFT"
        ArrowType.UTURN_RIGHT -> "U-TURN RIGHT"
        ArrowType.ROUNDABOUT -> "ROUNDABOUT"
        ArrowType.ARRIVE -> "ARRIVED"
    }

    private fun drawVectorArrow(c: Canvas, a: ArrowType, cx: Float, cy: Float, s: Float, color: Int) {
        arrowPaint.color = color
        arrowPaint.strokeWidth = 10f * s
        arrowFill.color = color

        when (a) {
            ArrowType.NONE -> {
                tmpPath.reset()
                tmpPath.moveTo(cx, cy - 30f * s)
                tmpPath.lineTo(cx + 24f * s, cy + 26f * s)
                tmpPath.lineTo(cx, cy + 14f * s)
                tmpPath.lineTo(cx - 24f * s, cy + 26f * s)
                tmpPath.close()
                c.drawPath(tmpPath, arrowFill)
            }
            ArrowType.STRAIGHT -> {
                c.drawLine(cx, cy + 32f * s, cx, cy - 16f * s, arrowPaint)
                drawHead(c, cx, cy - 34f * s, -90f, s)
            }
            ArrowType.LEFT, ArrowType.RIGHT -> {
                val dir = if (a == ArrowType.LEFT) -1f else 1f
                tmpPath.reset()
                tmpPath.moveTo(cx - dir * 14f * s, cy + 32f * s)
                tmpPath.lineTo(cx - dir * 14f * s, cy - 6f * s)
                tmpPath.quadTo(cx - dir * 14f * s, cy - 18f * s, cx, cy - 18f * s)
                tmpPath.lineTo(cx + dir * 16f * s, cy - 18f * s)
                c.drawPath(tmpPath, arrowPaint)
                drawHead(c, cx + dir * 32f * s, cy - 18f * s, if (dir < 0) 180f else 0f, s)
            }
            ArrowType.SLIGHT_LEFT, ArrowType.SLIGHT_RIGHT -> {
                val dir = if (a == ArrowType.SLIGHT_LEFT) -1f else 1f
                tmpPath.reset()
                tmpPath.moveTo(cx - dir * 10f * s, cy + 32f * s)
                tmpPath.lineTo(cx - dir * 10f * s, cy + 2f * s)
                tmpPath.lineTo(cx + dir * 14f * s, cy - 22f * s)
                c.drawPath(tmpPath, arrowPaint)
                drawHead(c, cx + dir * 26f * s, cy - 34f * s, if (dir < 0) -135f else -45f, s)
            }
            ArrowType.SHARP_LEFT, ArrowType.SHARP_RIGHT -> {
                val dir = if (a == ArrowType.SHARP_LEFT) -1f else 1f
                tmpPath.reset()
                tmpPath.moveTo(cx - dir * 16f * s, cy + 32f * s)
                tmpPath.lineTo(cx - dir * 16f * s, cy - 18f * s)
                tmpPath.lineTo(cx + dir * 16f * s, cy + 8f * s)
                c.drawPath(tmpPath, arrowPaint)
                drawHead(c, cx + dir * 28f * s, cy + 18f * s, if (dir < 0) 138f else 42f, s)
            }
            ArrowType.UTURN_LEFT, ArrowType.UTURN_RIGHT -> {
                val dir = if (a == ArrowType.UTURN_LEFT) -1f else 1f
                tmpPath.reset()
                tmpPath.moveTo(cx - dir * 18f * s, cy + 32f * s)
                tmpPath.lineTo(cx - dir * 18f * s, cy - 10f * s)
                tmpRect.set(cx - 18f * s, cy - 28f * s, cx + 18f * s, cy + 8f * s)
                tmpPath.arcTo(tmpRect, if (dir < 0) 0f else 180f, if (dir < 0) -180f else 180f)
                tmpPath.lineTo(cx + dir * 18f * s, cy + 14f * s)
                c.drawPath(tmpPath, arrowPaint)
                drawHead(c, cx + dir * 18f * s, cy + 32f * s, 90f, s)
            }
            ArrowType.ROUNDABOUT -> {
                arrowPaint.strokeWidth = 7f * s
                c.drawCircle(cx, cy, 18f * s, arrowPaint)
                c.drawLine(cx, cy + 34f * s, cx, cy + 18f * s, arrowPaint)
                c.drawLine(cx, cy - 18f * s, cx, cy - 26f * s, arrowPaint)
                drawHead(c, cx, cy - 38f * s, -90f, s * 0.8f)
            }
            ArrowType.ARRIVE -> {
                c.drawCircle(cx, cy - 10f * s, 20f * s, arrowFill)
                tmpPath.reset()
                tmpPath.moveTo(cx - 18f * s, cy - 2f * s)
                tmpPath.lineTo(cx + 18f * s, cy - 2f * s)
                tmpPath.lineTo(cx, cy + 32f * s)
                tmpPath.close()
                c.drawPath(tmpPath, arrowFill)
                arrowFill.color = Color.parseColor("#12161C")
                c.drawCircle(cx, cy - 10f * s, 8f * s, arrowFill)
            }
        }
    }

    private fun drawHead(c: Canvas, tipX: Float, tipY: Float, deg: Float, s: Float) {
        val r = Math.toRadians(deg.toDouble())
        val len = 22f * s
        val hw = 18f * s
        val bx = tipX - cos(r).toFloat() * len
        val by = tipY - sin(r).toFloat() * len
        val px = -sin(r).toFloat() * hw
        val py = cos(r).toFloat() * hw
        tmpPath.reset()
        tmpPath.moveTo(tipX, tipY)
        tmpPath.lineTo(bx + px, by + py)
        tmpPath.lineTo(bx - px, by - py)
        tmpPath.close()
        c.drawPath(tmpPath, arrowFill)
    }
}
