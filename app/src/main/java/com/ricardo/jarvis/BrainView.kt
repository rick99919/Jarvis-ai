package com.ricardo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Orb flutuante dourado (cérebro dela) — v1.2.2 ultra-seguro.
 *
 * Desenho propositalmente simples e conservador para NÃO derrubar o app em
 * nenhum aparelho: sem gradientes (Shader), sem clipPath, sem Path orgânico,
 * sem alocações por frame. Só círculos com alpha em camadas (halo + corpo +
 * núcleo), linhas e pontos pré-calculados e um anel oval.
 * Loop moderado (~20fps via postInvalidateDelayed), para ao sair da tela e
 * qualquer falha de desenho (Throwable) vira uma esfera simples estática.
 */
class BrainView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    var intensity: Float = 0.6f
        set(value) { field = value.coerceIn(0f, 1f) }

    var mode: Mode = Mode.IDLE
        set(value) {
            field = value
            intensity = when (value) {
                Mode.THINKING -> 1f; Mode.SPEAKING -> 0.9f
                Mode.LISTENING -> 0.55f; Mode.IDLE -> 0.6f
            }
        }

    private var amp = 0.02f
    private var speed = 1.2f
    private var angle = 0f
    private var attached = false
    private var drawFailed = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ovalRect = RectF()

    private val nodeCount = 40
    private val nx = FloatArray(nodeCount)
    private val ny = FloatArray(nodeCount)
    private val nz = FloatArray(nodeCount)
    private val px = FloatArray(nodeCount)
    private val py = FloatArray(nodeCount)
    private val edges: IntArray

    init {
        // Camada de software: evita crashes de GPU/hardware-acceleration em
        // aparelhos fracos. A view é pequena, o custo é desprezível.
        try { setLayerType(LAYER_TYPE_SOFTWARE, null) } catch (t: Throwable) { }
        for (i in 0 until nodeCount) {
            var x = Random.nextDouble(-1.0, 1.0)
            var y = Random.nextDouble(-1.0, 1.0)
            var z = Random.nextDouble(-1.0, 1.0)
            val n = sqrt(x * x + y * y + z * z).coerceAtLeast(0.001)
            x /= n; y /= n; z /= n
            nx[i] = x.toFloat(); ny[i] = y.toFloat(); nz[i] = z.toFloat()
        }
        val list = ArrayList<Int>()
        for (i in 0 until nodeCount) for (j in i + 1 until nodeCount) {
            val dx = nx[i] - nx[j]; val dy = ny[i] - ny[j]; val dz = nz[i] - nz[j]
            if (dx * dx + dy * dy + dz * dz < 0.60f) { list.add(i); list.add(j) }
        }
        edges = list.toIntArray()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        drawFailed = false
        try { postInvalidateDelayed(50) } catch (t: Throwable) { }
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        try {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            if (drawFailed) {
                drawSimple(canvas)
                return
            }
            drawOrb(canvas)
        } catch (t: Throwable) {
            // Nunca derruba o app por causa do desenho.
            drawFailed = true
            try { drawSimple(canvas) } catch (ignored: Throwable) { }
            return
        }
        if (attached && visibility == VISIBLE) {
            try { postInvalidateDelayed(50) } catch (t: Throwable) { } // ~20fps, leve
        }
    }

    private fun drawSimple(canvas: Canvas) {
        fill.color = Color.rgb(232, 184, 75)
        canvas.drawCircle(width / 2f, height / 2f, min(width, height) * 0.28f, fill)
    }

    private fun drawOrb(canvas: Canvas) {
        val cx = width / 2f
        val t = System.currentTimeMillis() / 1000.0

        val targetAmp: Float
        val targetSpeed: Float
        when (mode) {
            Mode.IDLE -> { targetAmp = 0.018f; targetSpeed = 1.1f }
            Mode.LISTENING -> { targetAmp = 0.030f; targetSpeed = 1.8f }
            Mode.THINKING -> { targetAmp = 0.045f; targetSpeed = 3.2f }
            Mode.SPEAKING -> { targetAmp = 0.070f; targetSpeed = 5.0f }
        }
        amp += (targetAmp - amp) * 0.08f
        speed += (targetSpeed - speed) * 0.08f

        val floatY = (sin(t * 0.9) * height * 0.012).toFloat()
        val cy = height / 2f + floatY
        val breathe = 1f + amp * sin(t * speed).toFloat()
        val baseR = (min(width, height) * 0.30f * breathe).coerceAtLeast(1f)

        // Halo: círculos translúcidos em camadas (sem gradiente/Shader).
        val haloPulse = 1f + amp * 1.6f * sin(t * speed).toFloat()
        fill.color = Color.argb(18, 255, 183, 77)
        canvas.drawCircle(cx, cy, baseR * 1.85f * haloPulse, fill)
        fill.color = Color.argb(26, 255, 183, 77)
        canvas.drawCircle(cx, cy, baseR * 1.55f * haloPulse, fill)
        fill.color = Color.argb(38, 245, 200, 100)
        canvas.drawCircle(cx, cy, baseR * 1.28f * haloPulse, fill)

        // Corpo da esfera: camadas sólidas do escuro ao claro (volume sem Shader).
        fill.color = Color.rgb(122, 84, 20)
        canvas.drawCircle(cx, cy, baseR, fill)
        fill.color = Color.rgb(190, 138, 42)
        canvas.drawCircle(cx - baseR * 0.08f, cy - baseR * 0.10f, baseR * 0.92f, fill)
        fill.color = Color.rgb(232, 184, 75)
        canvas.drawCircle(cx - baseR * 0.16f, cy - baseR * 0.20f, baseR * 0.78f, fill)
        fill.color = Color.rgb(245, 214, 123)
        canvas.drawCircle(cx - baseR * 0.24f, cy - baseR * 0.30f, baseR * 0.58f, fill)

        // Filamentos/nós dentro da esfera (só o que está dentro do raio).
        angle += 0.008f + intensity * 0.016f
        val cosA = cos(angle.toDouble()).toFloat()
        val sinA = sin(angle.toDouble()).toFloat()
        for (i in 0 until nodeCount) {
            val xr = nx[i] * cosA - nz[i] * sinA
            val zr = nx[i] * sinA + nz[i] * cosA
            val scale = 1f / (1.7f - zr * 0.45f)
            px[i] = cx + xr * baseR * 1.12f * scale
            py[i] = cy + ny[i] * baseR * 1.12f * scale
        }
        val inside2 = (baseR * 0.92f) * (baseR * 0.92f)
        stroke.strokeWidth = 1.2f
        stroke.color = Color.argb(70, 90, 58, 8)
        var e = 0
        while (e + 1 < edges.size) {
            val i = edges[e]; val j = edges[e + 1]; e += 2
            val dxi = px[i] - cx; val dyi = py[i] - cy
            if (dxi * dxi + dyi * dyi > inside2) continue
            val dxj = px[j] - cx; val dyj = py[j] - cy
            if (dxj * dxj + dyj * dyj > inside2) continue
            canvas.drawLine(px[i], py[i], px[j], py[j], stroke)
        }
        for (i in 0 until nodeCount) {
            val dx = px[i] - cx; val dy = py[i] - cy
            if (dx * dx + dy * dy > inside2) continue
            val pulse = (sin(t * (2 + intensity * 5) + i) * 0.5 + 0.5).toFloat()
            fill.color = Color.argb((100 + 140 * pulse).toInt().coerceIn(0, 255), 255, 248, 220)
            canvas.drawCircle(px[i], py[i], 1.6f + 2.2f * pulse * intensity, fill)
        }

        // Núcleo pulsante + brilho especular simples.
        val corePulse = 1f + amp * 2.2f * sin(t * speed * 1.4).toFloat()
        fill.color = Color.argb(200, 255, 240, 199)
        canvas.drawCircle(cx, cy, baseR * 0.20f * corePulse, fill)
        fill.color = Color.argb(110, 255, 255, 245)
        canvas.drawCircle(cx - baseR * 0.36f, cy - baseR * 0.42f, baseR * 0.22f, fill)

        // Borda luminosa fina.
        stroke.color = Color.argb(170, 255, 224, 150)
        stroke.strokeWidth = 2f
        canvas.drawCircle(cx, cy, baseR, stroke)

        // Anel orbital discreto.
        stroke.color = Color.argb(64, 245, 214, 123)
        stroke.strokeWidth = 1.4f
        ovalRect.set(cx - baseR * 1.36f, cy - baseR * 0.45f, cx + baseR * 1.36f, cy + baseR * 0.45f)
        canvas.save()
        canvas.rotate(((t * 12) % 360).toFloat(), cx, cy)
        canvas.drawOval(ovalRect, stroke)
        canvas.restore()
    }
}
