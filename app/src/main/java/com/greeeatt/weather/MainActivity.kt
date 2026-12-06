package com.greeeatt.weather

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.greeeatt.weather.data.AirQuality
import com.greeeatt.weather.data.City
import com.greeeatt.weather.data.DailyWeather
import com.greeeatt.weather.data.HourlyWeather
import com.greeeatt.weather.data.OpenMeteoRepository
import com.greeeatt.weather.data.WeatherData
import com.greeeatt.weather.data.WeatherText
import com.greeeatt.weather.data.WeatherUnits
import com.greeeatt.weather.ui.WeatherChartView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.PI

class MainActivity : Activity() {
    private val repository = OpenMeteoRepository()
    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var preferences: SharedPreferences
    private lateinit var root: LinearLayout
    private var contentScroll: ScrollView? = null
    private var selectedCity: City? = null
    private var weather: WeatherData? = null
    private var favorites = mutableListOf<City>()
    private var cityResults = emptyList<City>()
    private var selectedSection = "overview"
    private var chartMode = WeatherChartView.Mode.TEMPERATURE
    private var searchQuery = ""
    private var statusText = "Ожидание данных"
    private var isLoading = false
    private var isSearching = false
    private var lastFocusedTag: String? = null
    private var lastRequestAt = 0L

    private val autoRefresh = object : Runnable {
        override fun run() {
            val city = selectedCity
            if (city != null && !isFinishing) refreshWeather(false)
            mainHandler.postDelayed(this, AUTO_REFRESH_MS)
        }
    }

    companion object {
        private const val PREFS = "aether_weather_settings"
        private const val AUTO_REFRESH_MS = 30L * 60L * 1000L
        private const val CACHE_TTL_MS = 30L * 60L * 1000L
        private const val MAX_FAVORITES = 8
        private const val BG = 0xFF07111F.toInt()
        private const val CARD = 0xFF122137.toInt()
        private const val CARD_ALT = 0xFF172A43.toInt()
        private const val TEXT = 0xFFF2F7FC.toInt()
        private const val MUTED = 0xFFA8B8CB.toInt()
        private const val ACCENT = 0xFF67D6E6.toInt()
        private const val GOLD = 0xFFFFCB79.toInt()
        private const val RED = 0xFFFF8C83.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        favorites = loadFavorites()
        selectedCity = loadCity(preferences.getString("selected_city", null))
        selectedCity?.let { city ->
            if (favorites.none { it.stableKey() == city.stableKey() }) {
                favorites.add(0, city)
                saveFavorites()
            }
            weather = loadCachedWeather(city)
            if (weather != null) statusText = "Кэш · ${formatReceived(weather!!.receivedAtMillis)}"
        }
        buildRoot()
        render()
        if (selectedCity != null) refreshWeather(false)
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(autoRefresh)
        mainHandler.postDelayed(autoRefresh, AUTO_REFRESH_MS)
        val city = selectedCity
        if (city != null && System.currentTimeMillis() - lastRequestAt > CACHE_TTL_MS) {
            refreshWeather(false)
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(autoRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        contentScroll = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            selectedCity != null &&
            (selectedSection == "overview" || selectedSection == "days")
        ) {
            val scroll = contentScroll
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                KeyEvent.KEYCODE_DPAD_UP -> -1
                else -> 0
            }
            if (scroll != null && direction != 0 && scroll.canScrollVertically(direction)) {
                val distance = maxOf(dp(140), (scroll.height * 0.62f).toInt())
                scroll.smoothScrollBy(0, direction * distance)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Android API, retained for Android TV Back compatibility")
    override fun onBackPressed() {
        when {
            selectedSection != "overview" -> {
                selectedSection = "overview"
                render()
            }
            selectedCity == null -> super.onBackPressed()
            else -> super.onBackPressed()
        }
    }

    private fun buildRoot() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(34), dp(24), dp(34), dp(20))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(BG, 0xFF0B1B2E.toInt(), 0xFF091728.toInt())
            )
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFocusable = false
        }
        setContentView(root)
    }

    private fun render() {
        if (!::root.isInitialized) return
        val focusTag = lastFocusedTag
        root.removeAllViews()
        root.addView(buildHeader(), LinearLayout.LayoutParams(-1, dp(76)))

        if (selectedCity != null) {
            root.addView(buildNavigation(), LinearLayout.LayoutParams(-1, dp(54)).apply {
                topMargin = dp(7)
                bottomMargin = dp(9)
            })
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            isFocusable = false
        }
        contentScroll = scroll
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(20))
            isFocusable = false
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        if (selectedCity == null) {
            buildWelcome(body)
        } else {
            when (selectedSection) {
                "overview" -> buildOverview(body)
                "hours" -> buildHourly(body)
                "days" -> buildDaily(body)
                "details" -> buildDetails(body)
                "cities" -> buildCities(body)
                else -> buildOverview(body)
            }
            addFooter(body)
        }

        if (focusTag != null) {
            root.post {
                val candidate = findByTag(root, focusTag)
                if (candidate != null && candidate.isFocusable) candidate.requestFocus()
                else firstFocusable(root)?.requestFocus()
            }
        } else {
            root.post { firstFocusable(root)?.requestFocus() }
        }
    }

    private fun buildHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandName = label("AETHER", 21f, TEXT, true)
        brandName.letterSpacing = 0.16f
        brand.addView(brandName)
        val brandCaption = label("ПРОГНОЗ ПОГОДЫ", 10f, MUTED, true)
        brandCaption.letterSpacing = 0.16f
        brand.addView(brandCaption)
        header.addView(brand, LinearLayout.LayoutParams(dp(185), -2))

        val cityInfo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val city = selectedCity
        cityInfo.addView(label(city?.name ?: "Ваш погодный экран", 23f, TEXT, true))
        val sub = if (city == null) "Выберите город для начала" else {
            val date = cityLocalDateTime(city, "EEEE, d MMMM · HH:mm")
            val sourceStatus = when {
                isLoading -> "обновление…"
                weather != null -> "модельный прогноз · $statusText"
                else -> statusText
            }
            "$date  ·  $sourceStatus"
        }
        cityInfo.addView(label(sub, 11f, MUTED, false).apply { maxLines = 1 })
        header.addView(cityInfo, LinearLayout.LayoutParams(0, -2, 1f))

        if (city != null) {
            header.addView(actionButton("ГОРОДА", "header_cities", false) {
                selectedSection = "cities"
                render()
            }, LinearLayout.LayoutParams(dp(112), dp(42)).apply { rightMargin = dp(9) })
            header.addView(actionButton(if (isLoading) "ОБНОВЛЕНИЕ" else "ОБНОВИТЬ", "header_refresh", false) {
                refreshWeather(true)
            }, LinearLayout.LayoutParams(dp(136), dp(42)))
        }
        return header
    }

    private fun buildNavigation(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tabs = listOf(
            "overview" to "ОБЗОР",
            "hours" to "24–48 ЧАСОВ",
            "days" to "14 ДНЕЙ",
            "details" to "ПОКАЗАТЕЛИ",
            "cities" to "ГОРОДА"
        )
        tabs.forEach { (key, title) ->
            row.addView(actionButton(title, "tab_$key", selectedSection == key) {
                selectedSection = key
                render()
            }, LinearLayout.LayoutParams(if (key == "hours") dp(160) else dp(138), dp(42)).apply {
                rightMargin = dp(8)
            })
        }
        return row
    }

    private fun buildWelcome(body: LinearLayout) {
        addGap(body, 36)
        val card = panel(CARD, 28).apply { orientation = LinearLayout.VERTICAL }
        card.addView(label("ПОГОДА НА БОЛЬШОМ ЭКРАНЕ", 13f, ACCENT, true))
        addGap(card, 8)
        card.addView(label("Выберите город", 38f, TEXT, true))
        addGap(card, 4)
        card.addView(label("Без геолокации и регистрации. Данные прогноза будут загружаться из Open‑Meteo.", 17f, MUTED, false))
        addGap(card, 22)
        val suggestions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Москва" to "Москва", "Санкт-Петербург" to "Санкт-Петербург", "Казань" to "Казань", "Екатеринбург" to "Екатеринбург", "Новосибирск" to "Новосибирск").forEach { (ru, query) ->
            suggestions.addView(actionButton(ru, "welcome_$query", false) { searchAndSelect(query) }, LinearLayout.LayoutParams(-2, dp(48)).apply { rightMargin = dp(9) })
        }
        card.addView(suggestions)
        addGap(card, 20)
        card.addView(actionButton("НАЙТИ ДРУГОЙ ГОРОД", "welcome_search", true) {
            selectedSection = "cities"
            render()
            root.post { findByTag(root, "city_search_input")?.requestFocus() }
        }, LinearLayout.LayoutParams(dp(250), dp(48)))
        body.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildOverview(body: LinearLayout) {
        val data = weather
        if (data == null || data.current == null) {
            addLoadingOrError(body)
            return
        }
        val current = data.current
        val heroRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val hero = panel(0xFF152A44.toInt(), 24).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF193A58.toInt(), 0xFF12243B.toInt(), 0xFF102238.toInt())
            ).apply { cornerRadius = dp(24).toFloat() }
        }
        hero.addView(label("ТЕКУЩАЯ ОЦЕНКА · МОДЕЛЬНЫЕ ДАННЫЕ", 11f, ACCENT, true))
        addGap(hero, 10)
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tempColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tempColumn.addView(label(current.temperature?.let { formatTemperature(it) } ?: "—", 70f, TEXT, true))
        tempColumn.addView(label(WeatherText.description(current.weatherCode), 21f, TEXT, true))
        tempColumn.addView(label("Ощущается как ${current.feelsLike?.let { formatTemperature(it) } ?: "—"}", 15f, MUTED, false))
        main.addView(tempColumn, LinearLayout.LayoutParams(0, -2, 1f))
        main.addView(label(WeatherText.icon(current.weatherCode, current.isDay != false), 64f, GOLD, true), LinearLayout.LayoutParams(dp(104), dp(92)))
        hero.addView(main)
        addGap(hero, 14)
        val today = data.daily.firstOrNull()
        hero.addView(label(
            "Сегодня  ·  ${today?.minimum?.let { "${formatTemperature(it)}" } ?: "—"}   /   ${today?.maximum?.let { formatTemperature(it) } ?: "—"}",
            15f, MUTED, false
        ))
        heroRow.addView(hero, LinearLayout.LayoutParams(0, dp(248), 1.34f).apply { rightMargin = dp(12) })

        val summary = panel(CARD, 20).apply { orientation = LinearLayout.VERTICAL }
        summary.addView(label("ПОКАЗАТЕЛИ СЕЙЧАС", 12f, ACCENT, true))
        addGap(summary, 10)
        val summaryRows = listOf(
            Triple("ВЕТЕР", "${formatWindSpeed(current.windSpeed)} ${WeatherText.windDirection(current.windDirection)}", "Порывы ${formatWindSpeed(current.windGusts)}"),
            Triple("ВЛАЖНОСТЬ", current.humidity?.let { "${formatNumber(it)}%" } ?: "—", "Облачность ${current.cloudCover?.let { "${formatNumber(it)}%" } ?: "—"}"),
            Triple("ОСАДКИ", current.precipitation?.let { "${formatNumber(it)} мм" } ?: "—", "Вероятность ${nextHour()?.precipitationProbability?.let { "${formatNumber(it)}%" } ?: "—"}"),
            Triple("ДАВЛЕНИЕ", formatPressure(current.pressure), "У моря · модельное")
        )
        summaryRows.forEachIndexed { index, triple ->
            if (index > 0) addLine(summary)
            val line = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            line.addView(label(triple.first, 10f, MUTED, true))
            line.addView(label(triple.second, 19f, TEXT, true))
            line.addView(label(triple.third, 11f, MUTED, false))
            summary.addView(line, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        heroRow.addView(summary, LinearLayout.LayoutParams(0, dp(248), 1f))
        body.addView(heroRow)

        sectionHeading(body, "БЛИЖАЙШИЕ ЧАСЫ", "Температура и вероятность осадков")
        addHourlyStrip(body, 12)
        sectionHeading(body, "ТЕМПЕРАТУРНЫЙ ТРЕНД", "Почасовой прогноз на ближайшие 24 часа")
        addChartPanel(body, data.hourly.take(24))
        sectionHeading(body, "ПРОГНОЗ НА 7 ДНЕЙ", "Полный прогноз на 14 дней — в отдельном разделе")
        addDailyStrip(body, data.daily.take(7))
        addWarningAboutAlerts(body)
    }

    private fun buildHourly(body: LinearLayout) {
        val data = weather
        if (data == null || data.hourly.isEmpty()) {
            addLoadingOrError(body)
            return
        }
        sectionHeading(body, "ПОЧАСОВОЙ ПРОГНОЗ", "Температура, осадки, ветер и атмосферные условия · горизонт 48 часов")
        chartSelector(body)
        addChartPanel(body, data.hourly.take(48))
        sectionHeading(body, "ВРЕМЕННАЯ ШКАЛА", "Каждый час · значения прогноза, не станционные наблюдения")
        data.hourly.take(48).chunked(6).forEach { chunk ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { point -> row.addView(hourCard(point, true), LinearLayout.LayoutParams(0, dp(148), 1f).apply { rightMargin = dp(7) }) }
            while (chunk.size < 6 && row.childCount < 6) row.addView(View(this), LinearLayout.LayoutParams(0, dp(148), 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, dp(148)).apply { bottomMargin = dp(8) })
        }
    }

    private fun buildDaily(body: LinearLayout) {
        val data = weather
        if (data == null || data.daily.isEmpty()) {
            addLoadingOrError(body)
            return
        }
        sectionHeading(body, "ПРОГНОЗ НА 14 ДНЕЙ", "Дальний прогноз менее определённый, чем прогноз на ближайшие сутки")
        data.daily.forEachIndexed { index, day ->
            val row = panel(if (index % 2 == 0) CARD else CARD_ALT, 15).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(label(dayLabel(day.date), 17f, TEXT, true), LinearLayout.LayoutParams(dp(176), -2))
            row.addView(label(WeatherText.icon(day.weatherCode), 28f, GOLD, true), LinearLayout.LayoutParams(dp(50), -2))
            row.addView(label(WeatherText.description(day.weatherCode), 14f, MUTED, false), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("${day.minimum?.let { formatTemperature(it) } ?: "—"}   /   ${day.maximum?.let { formatTemperature(it) } ?: "—"}", 17f, TEXT, true), LinearLayout.LayoutParams(dp(170), -2))
            val rainText = day.precipitation?.let { "${formatNumber(it)} мм" } ?: "—"
            row.addView(label("$rainText\n${day.precipitationProbability?.let { "${formatNumber(it)}%" } ?: "—"}", 13f, ACCENT, true), LinearLayout.LayoutParams(dp(86), -2))
            row.addView(label("${formatWindSpeed(day.windMaximum)}\nУФ ${day.uvMaximum?.let { formatNumber(it) } ?: "—"}", 12f, MUTED, false), LinearLayout.LayoutParams(dp(112), -2))
            body.addView(row, LinearLayout.LayoutParams(-1, dp(78)).apply { bottomMargin = dp(7) })
        }
    }

    private fun buildDetails(body: LinearLayout) {
        val data = weather
        val current = data?.current
        if (data == null || current == null) {
            addLoadingOrError(body)
            return
        }
        val hour = nextHour()
        sectionHeading(body, "МЕТЕОРОЛОГИЧЕСКИЕ ПОКАЗАТЕЛИ", "Недоступные значения не подменяются расчётными")
        val metrics = listOf(
            "Ощущаемая температура" to current.feelsLike?.let { "${formatTemperature(it)}" },
            "Относительная влажность" to current.humidity?.let { "${formatNumber(it)}%" },
            "Точка росы" to hour?.dewPoint?.let { "${formatTemperature(it)}" },
            "Атмосферное давление" to current.pressure?.let { formatPressure(it) },
            "Давление у поверхности" to current.surfacePressure?.let { formatPressure(it) },
            "Ветер" to current.windSpeed?.let { "${formatWindSpeed(it)} · ${WeatherText.windDirectionLong(current.windDirection)}" },
            "Порывы ветра" to current.windGusts?.let { formatWindSpeed(it) },
            "Облачность" to current.cloudCover?.let { "${formatNumber(it)}%" },
            "Осадки сейчас" to current.precipitation?.let { "${formatNumber(it)} мм" },
            "Вероятность осадков · час" to hour?.precipitationProbability?.let { "${formatNumber(it)}%" },
            "Видимость" to hour?.visibility?.let { "${formatNumber(it)} км" },
            "УФ-индекс" to hour?.uvIndex?.let { formatNumber(it) }
        )
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        metrics.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { (name, value) -> row.addView(metricCard(name, value), LinearLayout.LayoutParams(0, dp(108), 1f).apply { rightMargin = dp(9) }) }
            while (row.childCount < 3) row.addView(View(this), LinearLayout.LayoutParams(0, dp(108), 1f))
            grid.addView(row, LinearLayout.LayoutParams(-1, dp(108)).apply { bottomMargin = dp(9) })
        }
        body.addView(grid)

        sectionHeading(body, "СОЛНЦЕ И ЛУНА", "Астрономическая оценка фазы Луны рассчитывается локально")
        val sunRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val today = data.daily.firstOrNull()
        val daylight = today?.daylightSeconds?.let { durationLabel(it) }
        val sun = listOf(
            "ВОСХОД" to (today?.sunrise?.takeLast(5) ?: "—"),
            "ЗАКАТ" to (today?.sunset?.takeLast(5) ?: "—"),
            "ДОЛГОТА ДНЯ" to (daylight ?: "—"),
            "УФ-МАКСИМУМ" to (today?.uvMaximum?.let { formatNumber(it) } ?: "—")
        )
        sun.forEach { (title, value) ->
            sunRow.addView(metricCard(title, value), LinearLayout.LayoutParams(0, dp(100), 1f).apply { rightMargin = dp(9) })
        }
        val moon = moonPhase(System.currentTimeMillis())
        sunRow.addView(metricCard("ФАЗА ЛУНЫ", "${moon.first}\n${moon.second}%"), LinearLayout.LayoutParams(0, dp(100), 1f))
        body.addView(sunRow)

        data.airQuality?.let { air ->
            sectionHeading(body, "КАЧЕСТВО ВОЗДУХА", "Модель CAMS · индекс и концентрации, если источник их вернул")
            buildAirQuality(body, air)
        }

        sectionHeading(body, "ГРАФИКИ ПОГОДЫ", "Выберите параметр для просмотра динамики на сутки")
        chartSelector(body)
        addChartPanel(body, data.hourly.take(24))
        addWarningAboutAlerts(body)
    }

    private fun buildAirQuality(body: LinearLayout, air: AirQuality) {
        val values = listOf(
            "ЕВРОПЕЙСКИЙ AQI" to air.europeanAqi?.let { "${formatNumber(it)} · ${WeatherText.airQualityLabel(it)}" },
            "PM2.5" to air.pm25?.let { "${formatNumber(it)} мкг/м³" },
            "PM10" to air.pm10?.let { "${formatNumber(it)} мкг/м³" },
            "ОЗОН" to air.ozone?.let { "${formatNumber(it)} мкг/м³" },
            "ДИОКСИД АЗОТА" to air.nitrogenDioxide?.let { "${formatNumber(it)} мкг/м³" },
            "ДИОКСИД СЕРЫ" to air.sulphurDioxide?.let { "${formatNumber(it)} мкг/м³" }
        )
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        values.forEach { (title, value) ->
            row.addView(metricCard(title, value), LinearLayout.LayoutParams(0, dp(104), 1f).apply { rightMargin = dp(8) })
        }
        body.addView(row)
    }

    private fun buildCities(body: LinearLayout) {
        sectionHeading(body, "ВАШИ ГОРОДА", "Избранное сохраняется на телевизоре · максимум $MAX_FAVORITES городов")
        val searchPanel = panel(CARD, 20).apply { orientation = LinearLayout.VERTICAL }
        searchPanel.addView(label("ПОИСК НАСЕЛЁННОГО ПУНКТА", 11f, ACCENT, true))
        addGap(searchPanel, 10)
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditText(this).apply {
            tag = "city_search_input"
            setSingleLine(true)
            hint = "Введите город или населённый пункт"
            setHintTextColor(0xFF71859D.toInt())
            setTextColor(TEXT)
            textSize = 17f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = roundedBackground(0xFF0B1728.toInt(), 12)
            setText(searchQuery)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnFocusChangeListener { _, hasFocus ->
                lastFocusedTag = if (hasFocus) "city_search_input" else lastFocusedTag
                background = if (hasFocus) roundedBackground(0xFF142A41.toInt(), 12, ACCENT, 2)
                    else roundedBackground(0xFF0B1728.toInt(), 12)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    searchQuery = text.toString()
                    searchCity(searchQuery)
                    hideKeyboard(this)
                    true
                } else false
            }
            this@MainActivity.addTextChangedListenerSimple(this) { value -> searchQuery = value }
        }
        searchRow.addView(input, LinearLayout.LayoutParams(0, dp(54), 1f).apply { rightMargin = dp(10) })
        searchRow.addView(actionButton(if (isSearching) "ПОИСК…" else "НАЙТИ", "city_search_button", true) {
            searchQuery = input.text.toString()
            hideKeyboard(input)
            searchCity(searchQuery)
        }, LinearLayout.LayoutParams(dp(138), dp(52)))
        searchPanel.addView(searchRow)
        body.addView(searchPanel)

        if (cityResults.isNotEmpty()) {
            sectionHeading(body, "РЕЗУЛЬТАТЫ ПОИСКА", "Выберите точку из географического справочника")
            cityResults.forEachIndexed { index, city ->
                body.addView(cityResultRow(city, "result_$index"), LinearLayout.LayoutParams(-1, dp(66)).apply { bottomMargin = dp(7) })
            }
        } else if (searchQuery.isNotBlank() && !isSearching) {
            addInfoPanel(body, "Совпадений пока нет", "Проверьте написание или попробуйте название на русском либо английском.")
        }

        sectionHeading(body, "БЫСТРЫЙ ВЫБОР", "Часто используемые города России")
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Москва" to "Москва", "Санкт-Петербург" to "Санкт-Петербург", "Казань" to "Казань", "Екатеринбург" to "Екатеринбург", "Новосибирск" to "Новосибирск", "Владивосток" to "Владивосток").forEach { (name, query) ->
            quickRow.addView(actionButton(name, "quick_$query", false) { searchAndSelect(query) }, LinearLayout.LayoutParams(-2, dp(46)).apply { rightMargin = dp(8) })
        }
        body.addView(horizontal(quickRow))

        sectionHeading(body, "ИЗБРАННОЕ И СРАВНЕНИЕ", "Сравнение использует последнее сохранённое значение для каждого города")
        if (favorites.isEmpty()) {
            addInfoPanel(body, "Список пока пуст", "Найдите город выше — он автоматически сохранится в избранном.")
        } else {
            val currentKey = selectedCity?.stableKey()
            favorites.forEachIndexed { index, city ->
                val cached = if (city.stableKey() == currentKey) weather else loadCachedWeather(city)
                val current = cached?.current
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBackground(if (city.stableKey() == currentKey) 0xFF1D3E5A.toInt() else CARD, 15)
                    setPadding(dp(16), dp(8), dp(12), dp(8))
                }
                val nameColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                nameColumn.addView(label(city.name, 17f, TEXT, true))
                nameColumn.addView(label(city.subtitle.ifBlank { city.timezone }, 11f, MUTED, false))
                row.addView(nameColumn, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(label(current?.let { WeatherText.icon(it.weatherCode, it.isDay != false) } ?: "◌", 26f, GOLD, true), LinearLayout.LayoutParams(dp(48), -2))
                row.addView(label(current?.temperature?.let { formatTemperature(it) } ?: "Нет кэша", 20f, TEXT, true), LinearLayout.LayoutParams(dp(130), -2))
                row.addView(label(cached?.let { formatReceived(it.receivedAtMillis) } ?: "Нет данных", 10f, MUTED, false), LinearLayout.LayoutParams(dp(130), -2))
                val open = actionButton("ОТКРЫТЬ", "favorite_$index", false) { selectCity(city) }
                row.addView(open, LinearLayout.LayoutParams(dp(112), dp(42)).apply { leftMargin = dp(10) })
                row.isFocusable = false
                body.addView(row, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(7) })
            }
        }
        addInfoPanel(body, "О модели данных", "Температура и параметры в сравнении — прогнозная модельная оценка. Последнее обновление каждого города показано отдельно; устаревшие данные не выдаются за текущие.")
    }

    private fun buildChartSelectorFallback() = Unit

    private fun addChartPanel(body: LinearLayout, points: List<HourlyWeather>) {
        val panel = panel(CARD, 18).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(label("${chartMode.label.uppercase(Locale.getDefault())} · ${chartMode.unit}", 11f, MUTED, true))
        addGap(panel, 4)
        val chart = WeatherChartView(this).apply {
            setData(points, chartMode)
            layoutParams = LinearLayout.LayoutParams(-1, dp(190))
        }
        panel.addView(chart)
        body.addView(panel, LinearLayout.LayoutParams(-1, dp(246)))
    }

    private fun chartSelector(body: LinearLayout) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        WeatherChartView.Mode.values().forEach { mode ->
            row.addView(actionButton(mode.label.uppercase(Locale.getDefault()), "chart_${mode.name}", chartMode == mode) {
                chartMode = mode
                render()
            }, LinearLayout.LayoutParams(-2, dp(40)).apply { rightMargin = dp(8) })
        }
        body.addView(row, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(9) })
    }

    private fun addHourlyStrip(body: LinearLayout, count: Int) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val points = nextHours(count)
        if (points.isEmpty()) {
            addInfoPanel(body, "Почасовой прогноз недоступен", "Источник пока не вернул почасовые значения для этого места.")
            return
        }
        points.forEachIndexed { index, point ->
            row.addView(hourCard(point, false), LinearLayout.LayoutParams(dp(132), dp(132)).apply { rightMargin = dp(8) })
        }
        body.addView(horizontal(row), LinearLayout.LayoutParams(-1, dp(144)))
    }

    private fun addDailyStrip(body: LinearLayout, days: List<DailyWeather>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        days.forEach { day ->
            val card = panel(CARD, 15).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(10), dp(12), dp(10), dp(12)) }
            card.addView(label(dayLabelShort(day.date), 12f, MUTED, true))
            card.addView(label(WeatherText.icon(day.weatherCode), 26f, GOLD, true))
            card.addView(label(day.maximum?.let { formatTemperature(it) } ?: "—", 19f, TEXT, true))
            card.addView(label(day.minimum?.let { formatTemperature(it) } ?: "—", 13f, MUTED, false))
            card.addView(label(day.precipitationProbability?.let { "${formatNumber(it)}%" } ?: "—", 11f, ACCENT, true))
            row.addView(card, LinearLayout.LayoutParams(0, dp(132), 1f).apply { rightMargin = dp(8) })
        }
        body.addView(row, LinearLayout.LayoutParams(-1, dp(132)))
    }

    private fun hourCard(point: HourlyWeather, detailed: Boolean): View {
        val card = panel(CARD, 14).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(9), dp(8), dp(8))
        }
        card.addView(label(point.time.takeLast(5), 12f, MUTED, true))
        card.addView(label(WeatherText.icon(point.weatherCode), 26f, GOLD, true))
        card.addView(label(point.temperature?.let { formatTemperature(it) } ?: "—", 18f, TEXT, true))
        card.addView(label(point.precipitationProbability?.let { "${formatNumber(it)}% осадки" } ?: "—", 10f, ACCENT, true))
        if (detailed) {
            card.addView(label("Ощущ. ${point.feelsLike?.let { formatTemperature(it) } ?: "—"}", 10f, MUTED, false))
            card.addView(label("Ветер ${formatWindSpeed(point.windSpeed)}", 10f, MUTED, false))
            card.addView(label("Влажн. ${point.humidity?.let { "${formatNumber(it)}%" } ?: "—"}", 10f, MUTED, false))
            card.addView(label("Порывы ${formatWindSpeed(point.windGusts)}", 10f, MUTED, false))
            card.addView(label("Давл. ${point.pressure?.let { formatPressure(it) } ?: "—"}", 10f, MUTED, false))
            card.addView(label("УФ ${point.uvIndex?.let { formatNumber(it) } ?: "—"} · Видимость ${point.visibility?.let { "${formatNumber(it)} км" } ?: "—"}", 9f, MUTED, false))
            card.addView(label("Облачность ${point.cloudCover?.let { "${formatNumber(it)}%" } ?: "—"} · Осадки ${point.precipitation?.let { "${formatNumber(it)} мм" } ?: "—"}", 9f, MUTED, false))
        }
        return card
    }

    private fun metricCard(title: String, value: String?): View {
        val card = panel(CARD, 14).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(11), dp(14), dp(11)) }
        card.addView(label(title, 10f, MUTED, true))
        card.addView(label(value ?: "Недоступно", 16f, if (value == null) MUTED else TEXT, true))
        return card
    }

    private fun cityResultRow(city: City, tagName: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBackground(CARD, 14)
            setPadding(dp(16), dp(7), dp(12), dp(7))
        }
        val name = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        name.addView(label(city.name, 17f, TEXT, true))
        name.addView(label(city.subtitle.ifBlank { "${city.latitude}, ${city.longitude}" }, 11f, MUTED, false))
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label(city.countryCode.uppercase(Locale.getDefault()), 12f, MUTED, true), LinearLayout.LayoutParams(dp(58), -2))
        row.addView(actionButton("ВЫБРАТЬ", tagName, true) { selectCity(city) }, LinearLayout.LayoutParams(dp(120), dp(44)))
        return row
    }

    private fun addWarningAboutAlerts(body: LinearLayout) {
        addInfoPanel(body, "Погодные предупреждения", "Выбранный бесплатный источник не предоставляет официальный поток штормовых предупреждений для всех стран. Поэтому приложение не показывает выдуманные предупреждения и не заменяет сообщения национальных метеослужб.")
    }

    private fun addLoadingOrError(body: LinearLayout) {
        val panel = panel(CARD, 22).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(label(if (isLoading) "ЗАГРУЖАЕМ ПРОГНОЗ" else "ПОГОДНЫЕ ДАННЫЕ НЕДОСТУПНЫ", 13f, ACCENT, true))
        addGap(panel, 8)
        panel.addView(label(statusText, 18f, TEXT, true))
        addGap(panel, 12)
        panel.addView(actionButton("ПОВТОРИТЬ ЗАПРОС", "retry", true) { refreshWeather(true) }, LinearLayout.LayoutParams(dp(220), dp(48)))
        body.addView(panel)
    }

    private fun addInfoPanel(body: LinearLayout, title: String, description: String) {
        val panel = panel(CARD, 16).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(label(title, 14f, TEXT, true))
        addGap(panel, 4)
        panel.addView(label(description, 12f, MUTED, false))
        body.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun addFooter(body: LinearLayout) {
        addGap(body, 16)
        val footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        footer.addView(label("ДАННЫЕ ПОГОДЫ: OPEN‑METEO  ·  CC BY 4.0", 10f, MUTED, true))
        footer.addView(label("Модельный прогноз · не является показанием локальной метеостанции", 10f, MUTED, false))
        body.addView(footer)
    }

    private fun sectionHeading(body: LinearLayout, title: String, subtitle: String) {
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(17), dp(2), dp(9))
        }
        heading.addView(label(title, 13f, ACCENT, true).apply { letterSpacing = 0.12f })
        heading.addView(label(subtitle, 11f, MUTED, false))
        body.addView(heading, LinearLayout.LayoutParams(-1, -2))
    }

    private fun panel(color: Int, padding: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        background = roundedBackground(color, 20)
        isFocusable = false
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
        includeFontPadding = true
        gravity = Gravity.CENTER_VERTICAL
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun actionButton(title: String, tagName: String, selected: Boolean, action: () -> Unit): TextView {
        val button = TextView(this).apply {
            text = title
            tag = tagName
            textSize = 11f
            letterSpacing = 0.035f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(if (selected) BG else TEXT)
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            background = roundedBackground(if (selected) ACCENT else CARD_ALT, 13)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) {
                    view.background = roundedBackground(if (selected) 0xFF9BEAF2.toInt() else 0xFF1C3B59.toInt(), 13, ACCENT, 2)
                    (view as TextView).setTextColor(TEXT)
                    view.scaleX = 1.025f
                    view.scaleY = 1.025f
                    lastFocusedTag = tagName
                } else {
                    view.background = roundedBackground(if (selected) ACCENT else CARD_ALT, 13)
                    (view as TextView).setTextColor(if (selected) BG else TEXT)
                    view.scaleX = 1f
                    view.scaleY = 1f
                }
            }
            setOnClickListener { action() }
        }
        return button
    }

    private fun roundedBackground(color: Int, radius: Int, strokeColor: Int? = null, strokeWidth: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (strokeColor != null && strokeWidth > 0) setStroke(dp(strokeWidth), strokeColor)
        }

    private fun addGap(parent: LinearLayout, height: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun addLine(parent: LinearLayout) {
        val line = View(this).apply { setBackgroundColor(0x304F6B84) }
        parent.addView(line, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(5); bottomMargin = dp(5) })
    }

    private fun horizontal(child: View): HorizontalScrollView = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isFocusable = false
        addView(child)
    }

    private fun findByTag(parent: ViewGroup, key: String): View? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.tag == key) return child
            if (child is ViewGroup) findByTag(child, key)?.let { return it }
        }
        return null
    }

    private fun firstFocusable(parent: ViewGroup): View? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.isFocusable && child.visibility == View.VISIBLE) return child
            if (child is ViewGroup) firstFocusable(child)?.let { return it }
        }
        return null
    }

    private fun searchAndSelect(query: String) {
        searchQuery = query
        searchCity(query, autoSelectFirst = true)
    }

    private fun searchCity(query: String, autoSelectFirst: Boolean = false) {
        val clean = query.trim()
        parseCoordinates(clean)?.let { coordinates ->
            if (isSearching) return
            selectCity(coordinates)
            return
        }
        if (clean.length < 2 || isSearching) {
            if (clean.length < 2) {
                statusText = "Введите не менее двух символов"
                render()
            }
            return
        }
        isSearching = true
        cityResults = emptyList()
        statusText = "Поиск города…"
        if (selectedCity != null) render()
        io.execute {
            val result = runCatching { repository.searchCities(clean) }
            mainHandler.post {
                isSearching = false
                result.onSuccess { results ->
                    cityResults = results
                    if (autoSelectFirst && results.isNotEmpty()) {
                        val best = results.firstOrNull { it.name.equals(clean, true) } ?: results.first()
                        selectCity(best)
                    } else {
                        statusText = if (results.isEmpty()) "Ничего не найдено" else "Найдено: ${results.size}"
                        render()
                    }
                }.onFailure {
                    statusText = "Поиск недоступен: ${it.message ?: "ошибка сети"}"
                    render()
                }
            }
        }
    }

    private fun parseCoordinates(query: String): City? {
        val match = Regex("^\\s*(-?\\d{1,2}(?:[.,]\\d+)?)\\s*[,;]\\s*(-?\\d{1,3}(?:[.,]\\d+)?)\\s*$").matchEntire(query) ?: return null
        val lat = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].replace(',', '.').toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            statusText = "Координаты вне допустимого диапазона"
            render()
            return null
        }
        return City(
            name = "Точка ${String.format(Locale.US, "%.4f", lat)}, ${String.format(Locale.US, "%.4f", lon)}",
            country = "Координаты",
            region = "Пользовательская точка",
            latitude = lat,
            longitude = lon,
            timezone = "UTC",
            countryCode = ""
        )
    }

    private fun selectCity(city: City) {
        selectedCity = city
        weather = loadCachedWeather(city)
        selectedSection = "overview"
        cityResults = emptyList()
        searchQuery = ""
        if (favorites.none { it.stableKey() == city.stableKey() }) {
            favorites.add(0, city)
            if (favorites.size > MAX_FAVORITES) favorites = favorites.take(MAX_FAVORITES).toMutableList()
        }
        saveCity("selected_city", city)
        saveFavorites()
        if (weather != null) statusText = "Кэш · ${formatReceived(weather!!.receivedAtMillis)}" else statusText = "Загрузка погодных данных…"
        render()
        refreshWeather(false)
    }

    private fun refreshWeather(force: Boolean) {
        val city = selectedCity ?: return
        val now = System.currentTimeMillis()
        if (isLoading) return
        if (!force && now - lastRequestAt < CACHE_TTL_MS && weather != null) return
        if (force && now - lastRequestAt < 25_000 && weather != null) {
            statusText = "Недавно обновлено · повторите чуть позже"
            render()
            return
        }
        isLoading = true
        lastRequestAt = now
        statusText = if (weather == null) "Подключение к погодному сервису…" else "Обновление · сохранённый прогноз остаётся на экране"
        render()
        io.execute {
            val result = runCatching {
                val (forecastJson, airJson) = repository.downloadWeather(city)
                val received = System.currentTimeMillis()
                val envelope = repository.makeCacheEnvelope(forecastJson, airJson)
                val parsed = repository.parseCached(city, envelope, received)
                Triple(parsed, envelope, received)
            }
            mainHandler.post {
                if (selectedCity?.stableKey() == city.stableKey()) {
                    isLoading = false
                    result.onSuccess { (data, cache, received) ->
                        val resolvedCity = city.copy(timezone = data.timezone)
                        selectedCity = resolvedCity
                        favorites = favorites.map { favorite ->
                            if (favorite.stableKey() == city.stableKey()) resolvedCity else favorite
                        }.toMutableList()
                        weather = data.copy(city = resolvedCity)
                        saveCity("selected_city", resolvedCity)
                        saveFavorites()
                        statusText = "Получено ${formatReceived(received)}"
                        preferences.edit().putString(cacheKey(resolvedCity), cache).putLong(cacheTimeKey(resolvedCity), received).apply()
                    }.onFailure { error ->
                        statusText = when {
                            weather != null -> "Нет связи · показан кэш от ${formatReceived(weather!!.receivedAtMillis)}"
                            else -> error.message ?: "Не удалось получить прогноз"
                        }
                    }
                    render()
                }
            }
        }
    }

    private fun loadCachedWeather(city: City): WeatherData? {
        val cache = preferences.getString(cacheKey(city), null) ?: return null
        val received = preferences.getLong(cacheTimeKey(city), 0L).takeIf { it > 0 } ?: return null
        return runCatching { repository.parseCached(city, cache, received) }.getOrNull()
    }

    private fun cacheKey(city: City) = "weather_cache_${city.stableKey()}"
    private fun cacheTimeKey(city: City) = "weather_cache_time_${city.stableKey()}"

    private fun loadFavorites(): MutableList<City> {
        val raw = preferencesOrNull()?.getString("favorites", null) ?: return mutableListOf()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return mutableListOf()
        return (0 until array.length()).mapNotNull { loadCity(array.optJSONObject(it)?.toString()) }
            .distinctBy { it.stableKey() }.take(MAX_FAVORITES).toMutableList()
    }

    private fun preferencesOrNull(): SharedPreferences? = if (::preferences.isInitialized) preferences else null

    private fun saveFavorites() {
        val array = JSONArray()
        favorites.forEach { array.put(cityJson(it)) }
        preferences.edit().putString("favorites", array.toString()).apply()
    }

    private fun saveCity(key: String, city: City) {
        preferences.edit().putString(key, cityJson(city).toString()).apply()
    }

    private fun cityJson(city: City): JSONObject = JSONObject()
        .put("name", city.name)
        .put("country", city.country)
        .put("region", city.region)
        .put("latitude", city.latitude)
        .put("longitude", city.longitude)
        .put("timezone", city.timezone)
        .put("countryCode", city.countryCode)

    private fun loadCity(raw: String?): City? = runCatching {
        if (raw.isNullOrBlank()) return@runCatching null
        val json = JSONObject(raw)
        City(
            name = json.optString("name"),
            country = json.optString("country"),
            region = json.optString("region"),
            latitude = json.getDouble("latitude"),
            longitude = json.getDouble("longitude"),
            timezone = json.optString("timezone", "UTC"),
            countryCode = json.optString("countryCode", "")
        )
    }.getOrNull()

    private fun nextHour(): HourlyWeather? = nextHours(1).firstOrNull()

    private fun nextHours(count: Int): List<HourlyWeather> {
        val data = weather ?: return emptyList()
        val start = data.current?.time?.let { currentTime -> data.hourly.indexOfFirst { it.time >= currentTime }.takeIf { it >= 0 } } ?: 0
        return data.hourly.drop(start).take(count)
    }

    private fun formatWindSpeed(value: Double?): String = value?.let {
        "${formatNumber(WeatherUnits.metersPerSecond(it))} м/с"
    } ?: "—"

    private fun formatPressure(value: Double?): String = value?.let {
        "${formatNumber(WeatherUnits.millimetersOfMercury(it))} мм рт. ст."
    } ?: "—"

    private fun formatTemperature(value: Double): String = "${if (value > 0) "+" else ""}${formatNumber(value)}°"
    private fun formatNumber(value: Double): String = if (value.isFinite()) {
        if (kotlin.math.abs(value - value.toInt()) < 0.05) value.toInt().toString()
        else String.format(Locale.getDefault(), "%.1f", value)
    } else "—"

    private fun formatReceived(millis: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))

    private fun cityLocalDateTime(city: City, pattern: String): String = runCatching {
        val formatter = SimpleDateFormat(pattern, Locale("ru"))
        formatter.timeZone = TimeZone.getTimeZone(city.timezone)
        formatter.format(Date())
    }.getOrDefault(SimpleDateFormat(pattern, Locale("ru")).format(Date()))

    private fun dayLabel(date: String): String = runCatching {
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date) ?: return@runCatching date
        SimpleDateFormat("EEEE, d MMM", Locale("ru")).format(parsed).replaceFirstChar { it.uppercase(Locale("ru")) }
    }.getOrDefault(date)

    private fun dayLabelShort(date: String): String = runCatching {
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date) ?: return@runCatching date
        SimpleDateFormat("EE d", Locale("ru")).format(parsed)
    }.getOrDefault(date)

    private fun durationLabel(seconds: Double): String {
        val minutes = (seconds / 60).toInt()
        return "${minutes / 60} ч ${minutes % 60} мин"
    }

    private fun moonPhase(nowMillis: Long): Pair<String, Int> {
        val synodic = 29.530588853
        val newMoonReference = 947182440000.0 // 2000-01-06 18:14 UTC
        val days = (nowMillis - newMoonReference) / 86_400_000.0
        val phase = ((days % synodic) + synodic) % synodic / synodic
        val illumination = ((1.0 - cos(2.0 * PI * phase)) * 50.0).toInt().coerceIn(0, 100)
        val label = when {
            phase < 0.035 || phase > 0.965 -> "Новолуние"
            phase < 0.22 -> "Растущий серп"
            phase < 0.28 -> "Первая четверть"
            phase < 0.47 -> "Растущая Луна"
            phase < 0.53 -> "Полнолуние"
            phase < 0.72 -> "Убывающая Луна"
            phase < 0.78 -> "Последняя четверть"
            else -> "Убывающий серп"
        }
        return label to illumination
    }

    private fun hideKeyboard(view: View) {
        runCatching {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun addTextChangedListenerSimple(editText: EditText, callback: (String) -> Unit) {
        editText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { callback(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
    }
}
