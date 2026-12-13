package com.ricardo.jarvis

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/**
 * Orb flutuante dourado (cérebro dela) — esfera luminosa que respira,
 * deforma suavemente e pulsa conforme o estado: ouvindo, pensando, falando.
 */
class BrainView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    var intensity: Float = 0.6f
    var mode: Mode = Mode.IDLE
        set(value) {
            field = value
            intensity = when (value) {
                Mode.THINKING -> 1f; Mode.SPEAKING -> 0.9f
                Mode.LISTENING -> 0.55f; Mode.IDLE -> 0.6f
            }
        }

    // amplitude/velocidade atuais (suavizadas a cada frame)
    private var amp = 0.02f
    private var speed = 1.2f
    private var angle = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val nodes = List(70) {
        Triple(Random.nextDouble(-1.0, 1.0), Random.nextDouble(-1.0, 1.0), Random.nextDouble(-1.0, 1.0))
    }.map {
        val n = sqrt(it.first * it.first + it.second * it.second + it.third * it.third).coerceAtLeast(0.001)
        Triple(it.first / n, it.second / n, it.third / n)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val t = System.currentTimeMillis() / 1000.0

        // alvos por modo + suavização (transição fluida, sem trancos)
        val (targetAmp, targetSpeed) = when (mode) {
            Mode.IDLE -> 0.018f to 1.1f
            Mode.LISTENING -> 0.030f to 1.8f
            Mode.THINKING -> 0.045f to 3.2f
            Mode.SPEAKING -> 0.075f to 5.2f
        }
        amp += (targetAmp - amp) * 0.045f
        speed += (targetSpeed - speed) * 0.045f

        // flutuação vertical + respiração
        val floatY = (sin(t * 0.9) * height * 0.012).toFloat()
        val cy = height / 2f + floatY
        val breathe = 1f + amp * 0.9f * sin(t * speed).toFloat()
        val baseR = min(width, height) * 0.30f * breathe

        // halo dourado difuso
        val haloR = baseR * (1.9f + amp * 2.2f * sin(t * speed).toFloat())
        fill.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(
                Color.argb((70 + 60 * intensity).toInt(), 255, 183, 77),
                Color.argb(28, 217, 164, 65),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, fill)
        fill.shader = null

        // contorno orgânico: raio varia com ângulo + tempo (deformação suave)
        fun radiusAt(a: Double): Float {
            val wobble = sin(a * 3 + t * speed * 0.9) * 0.55 +
                sin(a * 5 - t * speed * 0.6) * 0.30 +
                sin(a * 2 + t * speed * 0.45) * 0.45
            return baseR * (1f + amp * wobble.toFloat())
        }
        val blob = Path()
        val steps = 90
        for (i in 0..steps) {
            val a = i * 2.0 * PI / steps
            val r = radiusAt(a)
            val x = cx + (cos(a) * r).toFloat()
            val y = cy + (sin(a) * r).toFloat()
            if (i == 0) blob.moveTo(x, y) else blob.lineTo(x, y)
        }
        blob.close()

        // corpo da esfera: gradiente radial com luz deslocada (volume)
        fill.shader = RadialGradient(
            cx - baseR * 0.35f, cy - baseR * 0.40f, baseR * 1.65f,
            intArrayOf(
                Color.rgb(255, 240, 199),
                Color.rgb(245, 214, 123),
                Color.rgb(217, 164, 65),
                Color.rgb(122, 84, 20)
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(blob, fill)
        fill.shader = null

        // filamentos/nós do cérebro dentro da esfera (recortados pelo blob)
        canvas.save()
        canvas.clipPath(blob)
        angle += 0.004f + intensity * 0.010f
        val cosA = cos(angle); val sinA = sin(angle)
        val projected = nodes.map { (x, y, z) ->
            val xr = x * cosA - z * sinA
            val zr = x * sinA + z * cosA
            val scale = 1.0 / (1.7 - zr * 0.45)
            Triple(
                cx + (xr * baseR * 1.15 * scale).toFloat(),
                cy + (y * baseR * 1.15 * scale).toFloat(), zr
            )
        }
        stroke.color = Color.argb(70, 90, 58, 8); stroke.strokeWidth = 1.2f
        for (i in projected.indices) for (j in i + 1 until projected.size) {
            val a = projected[i]; val b = projected[j]
            val d = hypot(a.first - b.first, a.second - b.second)
            if (d < baseR * 0.52f) {
                stroke.alpha = (80 * (1 - d / (baseR * 0.52f))).toInt().coerceIn(0, 90)
                canvas.drawLine(a.first, a.second, b.first, b.second, stroke)
            }
        }
        projected.forEachIndexed { i, p ->
            val pulse = (sin(t * (2 + intensity * 5) + i) * 0.5 + 0.5).toFloat()
            dot.color = Color.rgb(255, 248, 220)
            dot.alpha = (90 + 150 * pulse).toInt()
            canvas.drawCircle(p.first, p.second, 1.6f + 2.4f * pulse * intensity, dot)
        }
        // brilho especular
        fill.shader = RadialGradient(
            cx - baseR * 0.38f, cy - baseR * 0.44f, baseR * 0.75f,
            intArrayOf(Color.argb(150, 255, 255, 245), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx - baseR * 0.38f, cy - baseR * 0.44f, baseR * 0.75f, fill)
        fill.shader = null
        canvas.restore()

        // borda luminosa fina
        stroke.color = Color.argb(190, 255, 224, 150); stroke.strokeWidth = 2f; stroke.alpha = 190
        canvas.drawPath(blob, stroke)

        // anel orbital único, bem discreto
        stroke.color = Color.argb(70, 245, 214, 123); stroke.strokeWidth = 1.4f; stroke.alpha = 70
        val rect = RectF(cx - baseR * 1.38f, cy - baseR * 0.46f, cx + baseR * 1.38f, cy + baseR * 0.46f)
        canvas.save(); canvas.rotate((t * 14 % 360).toFloat(), cx, cy)
        canvas.drawOval(rect, stroke); canvas.restore()

        postInvalidateDelayed(16) // ~60fps, fluido
    }
}
