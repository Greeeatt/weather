package com.greeeatt.weather.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.greeeatt.weather.data.HourlyWeather
import com.greeeatt.weather.data.WeatherUnits
import kotlin.math.max
import kotlin.math.min

class WeatherChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    enum class Mode(val label: String, val unit: String) {
        TEMPERATURE("Температура", "°"),
        PRECIPITATION("Осадки", "мм"),
        WIND("Ветер", "м/с"),
        PRESSURE("Давление", "мм рт. ст.")
    }

    private var values: List<HourlyWeather> = emptyList()
    private var mode: Mode = Mode.TEMPERATURE
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x294B6682
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF68DCEB.toInt()
        strokeWidth = dp(3f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3368DCEB
        style = Paint.Style.FILL
    }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFCE7A.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFA8B9CC.toInt()
        textSize = sp(12f)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4FBCD1.toInt()
        style = Paint.Style.FILL
    }

    init {
        setWillNotDraw(false)
        contentDescription = "График погодного прогноза"
    }

    fun setData(points: List<HourlyWeather>, selectedMode: Mode) {
        values = points
        mode = selectedMode
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val data = values.take(48)
        if (data.size < 2) {
            textPaint.textSize = sp(16f)
            canvas.drawText("Недостаточно данных для графика", dp(12f), height / 2f, textPaint)
            textPaint.textSize = sp(12f)
            return
        }
        val left = dp(42f)
        val right = width - dp(14f)
        val top = dp(18f)
        val bottom = height - dp(34f)
        if (right <= left || bottom <= top) return

        for (i in 0..3) {
            val y = top + (bottom - top) * i / 3f
            canvas.drawLine(left, y, right, y, gridPaint)
        }

        val raw = data.map { point ->
            when (mode) {
                Mode.TEMPERATURE -> point.temperature
                Mode.PRECIPITATION -> point.precipitation
                Mode.WIND -> point.windSpeed?.let { WeatherUnits.metersPerSecond(it) }
                Mode.PRESSURE -> point.pressure?.let { WeatherUnits.millimetersOfMercury(it) }
            }
        }
        val usable = raw.filterNotNull().filter { it.isFinite() }
        if (usable.isEmpty()) {
            canvas.drawText("Показатель недоступен", left, height / 2f, textPaint)
            return
        }
        var low = usable.minOrNull() ?: 0.0
        var high = usable.maxOrNull() ?: 1.0
        if (mode == Mode.TEMPERATURE) {
            low -= 2.0
            high += 2.0
        } else if (high - low < 0.1) {
            low = min(0.0, low - 1.0)
            high += 1.0
        } else {
            val pad = (high - low) * 0.12
            low -= pad
            high += pad
        }
        val range = max(0.1, high - low)
        val stepX = (right - left) / (data.size - 1).toFloat()
        val path = Path()
        val area = Path()
        var started = false
        data.forEachIndexed { index, point ->
            val value = raw[index] ?: return@forEachIndexed
            if (!value.isFinite()) return@forEachIndexed
            val x = left + index * stepX
            val y = bottom - ((value - low) / range * (bottom - top)).toFloat()
            if (!started) {
                path.moveTo(x, y)
                area.moveTo(x, bottom)
                area.lineTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
                area.lineTo(x, y)
            }
            if (mode == Mode.PRECIPITATION) {
                val barTop = y
                canvas.drawRoundRect(x - dp(5f), barTop, x + dp(5f), bottom, dp(4f), dp(4f), barPaint)
            }
        }
        if (started && mode != Mode.PRECIPITATION) {
            area.lineTo(left + (data.size - 1) * stepX, bottom)
            area.close()
            canvas.drawPath(area, fillPaint)
            canvas.drawPath(path, linePaint)
            data.forEachIndexed { index, point ->
                val value = raw[index] ?: return@forEachIndexed
                if (!value.isFinite()) return@forEachIndexed
                if (index % 6 == 0 || index == data.lastIndex) {
                    val x = left + index * stepX
                    val y = bottom - ((value - low) / range * (bottom - top)).toFloat()
                    canvas.drawCircle(x, y, dp(3.5f), pointPaint)
                }
            }
        }

        val labels = listOf(high, low + range * 0.66, low + range * 0.33, low)
        labels.forEachIndexed { index, value ->
            val label = when (mode) {
                Mode.PRESSURE, Mode.WIND -> String.format(java.util.Locale.getDefault(), "%.1f", value)
                Mode.PRECIPITATION -> String.format(java.util.Locale.getDefault(), "%.1f", value)
                else -> String.format(java.util.Locale.getDefault(), "%.0f", value)
            }
            val y = top + (bottom - top) * index / 3f + dp(4f)
            canvas.drawText(label, dp(4f), y, textPaint)
        }

        val labelIndices = listOf(0, data.size / 4, data.size / 2, data.size * 3 / 4, data.lastIndex).distinct()
        labelIndices.forEach { index ->
            val time = data[index].time.takeLast(5)
            val x = left + index * stepX
            val tw = textPaint.measureText(time)
            canvas.drawText(time, (x - tw / 2f).coerceIn(left, right - tw), height - dp(7f), textPaint)
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
    private fun sp(value: Float): Float = value * resources.displayMetrics.scaledDensity
}
