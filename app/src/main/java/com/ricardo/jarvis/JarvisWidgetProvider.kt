package com.ricardo.jarvis

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.widget.RemoteViews
import kotlin.concurrent.thread
import kotlin.math.*
import kotlin.random.Random

class JarvisWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        thread {
            val state = JarvisRepository.fetch()
            ids.forEach { id ->
                val views = RemoteViews(context.packageName, R.layout.widget_jarvis)
                views.setImageViewBitmap(R.id.widget_brain, drawBrainBitmap(240))
                if (state == null) {
                    views.setTextViewText(R.id.widget_status, "Sem conexão")
                    views.setTextViewText(R.id.widget_metrics, "Toque para abrir")
                } else {
                    views.setTextViewText(R.id.widget_status, "${state.state} • Vida ${state.life}%")
                    views.setTextViewText(R.id.widget_metrics,
                        "R$ %.2f • Evo %.1f%%".format(state.balance, state.evolution))
                }
                val intent = Intent(context, MainActivity::class.java)
                val pending = PendingIntent.getActivity(context, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                views.setOnClickPendingIntent(R.id.widget_root, pending)
                manager.updateAppWidget(id, views)
            }
        }
    }

    /** Desenha a esfera dourada como imagem para o widget (widget não anima canvas). */
    private fun drawBrainBitmap(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f; val cy = size / 2f; val r = size / 2.3f
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 255, 160, 0); style = Paint.Style.STROKE; strokeWidth = 1.5f }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 213, 79) }
        val pts = List(70) {
            val a = Random.nextDouble(0.0, 2 * PI); val rr = r * sqrt(Random.nextDouble())
            Pair(cx + (rr * cos(a)).toFloat(), cy + (rr * sin(a)).toFloat())
        }
        for (i in pts.indices) for (j in i + 1 until pts.size) {
            val d = hypot(pts[i].first - pts[j].first, pts[i].second - pts[j].second)
            if (d < r * 0.6f) canvas.drawLine(pts[i].first, pts[i].second, pts[j].first, pts[j].second, line)
        }
        pts.forEach { canvas.drawCircle(it.first, it.second, 3f, dot) }
        canvas.drawCircle(cx, cy, r * 0.18f, dot)
        line.color = Color.rgb(255, 179, 0); line.strokeWidth = 3f
        canvas.drawOval(RectF(cx - r * 1.05f, cy - r * 0.35f, cx + r * 1.05f, cy + r * 0.35f), line)
        return bmp
    }
}
