package com.ricardo.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Orb flutuante dourado (cérebro dela) — esfera luminosa que respira,
 * deforma suavemente e pulsa conforme o estado: ouvindo, pensando, falando.
 *
 * v1.2.1 (correção de crash): sem clipPath (não suportado com aceleração de
 * hardware em vários aparelhos/Android < 28 e causa provável de fechar ao
 * abrir), sem alocações pesadas por frame, ~30fps, para ao sair da tela e
 * qualquer falha de desenho cai para uma esfera simples em vez de derrubar
 * o app.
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
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val blob = Path()
    private val ovalRect = RectF()

    // Nós na esfera unitária + arestas pré-calculadas uma única vez
    // (antes: 70 nós com comparação par a par e alocações a cada frame).
    private val nodeCount = 52
    private val nx = FloatArray(nodeCount)
    private val ny = FloatArray(nodeCount)
    private val nz = FloatArray(nodeCount)
    private val px = FloatArray(nodeCount)
    private val py = FloatArray(nodeCount)
    private val pz = FloatArray(nodeCount)
    private val edges: IntArray

    init {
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
            if (dx * dx + dy * dy + dz * dz < 0.55f) { list.add(i); list.add(j) }
        }
        edges = list.toIntArray()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        drawFailed = false
        postInvalidateDelayed(33)
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        try {
            drawOrb(canvas)
        } catch (e: Exception) {
            // Nunca derruba o app por causa do desenho: esfera simples e para o loop.
            drawFailed = true
            try {
                fill.shader = null
                fill.color = Color.rgb(232, 184, 75)
                canvas.drawCircle(width / 2f, height / 2f, min(width, height) * 0.30f, fill)
            } catch (ignored: Exception) { }
        }
        if (attached && !drawFailed && visibility == VISIBLE) {
            postInvalidateDelayed(33) // ~30fps: fluido e leve em celular fraco
        }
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
            Mode.SPEAKING -> { targetAmp = 0.075f; targetSpeed = 5.2f }
        }
        amp += (targetAmp - amp) * 0.06f
        speed += (targetSpeed - speed) * 0.06f

        val floatY = (sin(t * 0.9) * height * 0.012).toFloat()
        val cy = height / 2f + floatY
        val breathe = 1f + amp * 0.9f * sin(t * speed).toFloat()
        val baseR = (min(width, height) * 0.30f * breathe).coerceAtLeast(1f)

        // halo dourado difuso (raio sempre > 0: RadialGradient exige)
        val haloR = (baseR * (1.9f + amp * 2.2f * sin(t * speed).toFloat())).coerceAtLeast(1f)
        fill.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(
                Color.argb((70 + 60 * intensity).toInt().coerceIn(0, 255), 255, 183, 77),
                Color.argb(28, 217, 164, 65),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, fill)
        fill.shader = null

        // contorno orgânico reutilizando o mesmo Path
        blob.reset()
        val steps = 72
        for (i in 0..steps) {
            val a = i * 2.0 * PI / steps
            val wobble = sin(a * 3 + t * speed * 0.9) * 0.55 +
                sin(a * 5 - t * speed * 0.6) * 0.30 +
                sin(a * 2 + t * speed * 0.45) * 0.45
            val r = baseR * (1f + amp * wobble.toFloat())
            val x = cx + (cos(a) * r).toFloat()
            val y = cy + (sin(a) * r).toFloat()
            if (i == 0) blob.moveTo(x, y) else blob.lineTo(x, y)
        }
        blob.close()

        // corpo da esfera com volume
        fill.shader = RadialGradient(
            cx - baseR * 0.35f, cy - baseR * 0.40f, (baseR * 1.65f).coerceAtLeast(1f),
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

        // filamentos/nós dentro da esfera — SEM clipPath: só desenha o que
        // está dentro do raio (clipPath quebra com aceleração de hardware).
        angle += 0.006f + intensity * 0.014f
        val cosA = cos(angle.toDouble()).toFloat()
        val sinA = sin(angle.toDouble()).toFloat()
        for (i in 0 until nodeCount) {
            val xr = nx[i] * cosA - nz[i] * sinA
            val zr = nx[i] * sinA + nz[i] * cosA
            val scale = 1f / (1.7f - zr * 0.45f)
            px[i] = cx + xr * baseR * 1.15f * scale
            py[i] = cy + ny[i] * baseR * 1.15f * scale
            pz[i] = zr
        }
        val insideR = baseR * 0.94f
        stroke.strokeWidth = 1.2f
        var e = 0
        while (e + 1 < edges.size) {
            val i = edges[e]; val j = edges[e + 1]; e += 2
            if (hypot(px[i] - cx, py[i] - cy) > insideR) continue
            if (hypot(px[j] - cx, py[j] - cy) > insideR) continue
            val d = hypot(px[i] - px[j], py[i] - py[j])
            val maxD = baseR * 0.52f
            if (d < maxD) {
                stroke.color = Color.argb(
                    (80f * (1f - d / maxD)).toInt().coerceIn(0, 90), 90, 58, 8)
                canvas.drawLine(px[i], py[i], px[j], py[j], stroke)
            }
        }
        for (i in 0 until nodeCount) {
            if (hypot(px[i] - cx, py[i] - cy) > insideR) continue
            val pulse = (sin(t * (2 + intensity * 5) + i) * 0.5 + 0.5).toFloat()
            dot.color = Color.argb((90 + 150 * pulse).toInt().coerceIn(0, 255), 255, 248, 220)
            canvas.drawCircle(px[i], py[i], 1.6f + 2.4f * pulse * intensity, dot)
        }

        // brilho especular
        val specR = (baseR * 0.75f).coerceAtLeast(1f)
        fill.shader = RadialGradient(
            cx - baseR * 0.38f, cy - baseR * 0.44f, specR,
            intArrayOf(Color.argb(150, 255, 255, 245), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx - baseR * 0.38f, cy - baseR * 0.44f, specR, fill)
        fill.shader = null

        // borda luminosa fina
        stroke.color = Color.argb(190, 255, 224, 150)
        stroke.strokeWidth = 2f
        canvas.drawPath(blob, stroke)

        // anel orbital discreto
        stroke.color = Color.argb(70, 245, 214, 123)
        stroke.strokeWidth = 1.4f
        ovalRect.set(cx - baseR * 1.38f, cy - baseR * 0.46f, cx + baseR * 1.38f, cy + baseR * 0.46f)
        canvas.save()
        canvas.rotate((t * 14 % 360).toFloat(), cx, cy)
        canvas.drawOval(ovalRect, stroke)
        canvas.restore()
    }
}
