package com.ricardo.jarvis

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/** Esfera holográfica dourada com filamentos, anéis orbitais e impulsos de luz. */
class BrainView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 179, 0); style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 255, 160, 0); style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 213, 79); style = Paint.Style.FILL }
    private val nodes = List(90) { Triple(Random.nextDouble(-1.0, 1.0), Random.nextDouble(-1.0, 1.0), Random.nextDouble(-1.0, 1.0)) }
        .map { val n = sqrt(it.first*it.first + it.second*it.second + it.third*it.third).coerceAtLeast(0.001)
               Triple(it.first/n, it.second/n, it.third/n) }
    private var angle = 0f
    var intensity: Float = 0.6f // 0..1, sobe quando ela pesquisa
    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }
    var mode: Mode = Mode.IDLE
        set(value) { field = value; intensity = when(value){ Mode.THINKING->1f; Mode.SPEAKING->0.85f; Mode.LISTENING->0.55f; Mode.IDLE->0.6f } }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f; val r = min(width, height) / 2.2f
        angle += 0.01f + intensity * 0.02f
        val cosA = cos(angle); val sinA = sin(angle)
        val projected = nodes.map { (x, y, z) ->
            val xr = x * cosA - z * sinA; val zr = x * sinA + z * cosA
            val scale = 1.0 / (1.6 - zr * 0.5)
            Triple(cx + (xr * r * scale).toFloat(), cy + (y * r * scale).toFloat(), zr)
        }
        // filamentos
        for (i in projected.indices) for (j in i + 1 until projected.size) {
            val a = projected[i]; val b = projected[j]
            val d = hypot(a.first - b.first, a.second - b.second)
            if (d < r * 0.55f) {
                glow.alpha = (70 * (1 - d / (r * 0.55f))).toInt().coerceIn(0, 90)
                canvas.drawLine(a.first, a.second, b.first, b.second, glow)
            }
        }
        // anéis orbitais
        gold.alpha = 160; gold.strokeWidth = 2f
        for (k in 0..2) {
            val rect = RectF(cx - r * 1.05f, cy - r * 0.35f, cx + r * 1.05f, cy + r * 0.35f)
            canvas.save(); canvas.rotate(angle * 40 + k * 60, cx, cy)
            canvas.drawOval(rect, gold); canvas.restore()
        }
        // nós + impulsos
        val t = System.currentTimeMillis() / 1000.0
        projected.forEachIndexed { i, p ->
            val pulse = (sin(t * (2 + intensity * 6) + i) * 0.5 + 0.5).toFloat()
            dot.alpha = (120 + 135 * pulse).toInt()
            canvas.drawCircle(p.first, p.second, 2f + 3f * pulse * intensity, dot)
        }
        // núcleo pulsante
        val corePulse = when(mode){ Mode.SPEAKING->0.28f; Mode.THINKING->0.22f; Mode.LISTENING->0.10f; Mode.IDLE->0.15f }
        val coreSpeed = when(mode){ Mode.SPEAKING->9.0; Mode.THINKING->7.0; Mode.LISTENING->2.5; Mode.IDLE->4.0 }
        val coreR = r * 0.16f * (1f + corePulse * sin(t * coreSpeed).toFloat())
        dot.alpha = 255; canvas.drawCircle(cx, cy, coreR, dot)
        gold.alpha = 220; canvas.drawCircle(cx, cy, coreR * 1.8f, gold)
        postInvalidateDelayed(33) // ~30fps
    }
}
