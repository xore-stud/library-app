package org.lecturelibrary.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.view.Gravity
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Небольшой нативный экран без WebView и секретов. Нет доступа к записи в GitHub. */
class MainActivity : Activity() {
    private lateinit var repository: LibraryRepository
    private lateinit var loaded: LoadedCatalog
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var statusView: TextView
    private lateinit var rows: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var cancelButton: Button
    private lateinit var search: EditText
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    private var busy = false
    private var directionId: String? = null
    private var subjectId: String? = null
    private var downloads = false
    private var page = 0
    private val pageSize = 30
    private val ink = Color.rgb(24, 35, 55)
    private val muted = Color.rgb(101, 114, 137)
    private val accent = Color.rgb(55, 91, 218)
    private val pale = Color.rgb(235, 240, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repository = LibraryRepository(applicationContext)
        loaded = repository.local()
        directionId = savedInstanceState?.getString("direction")
        subjectId = savedInstanceState?.getString("subject")
        downloads = savedInstanceState?.getBoolean("downloads") ?: false
        buildLayout()
        render()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBack() }
        }
        if (BuildConfig.CATALOG_VERSION_URL.isNotBlank()) refresh()
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(237, 242, 255), Color.rgb(248, 249, 253)))
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        // Insets нужны для Android 15 с edge-to-edge и устройств с вырезами.
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(dp(20) + insets.systemWindowInsetLeft, dp(12) + insets.systemWindowInsetTop,
                dp(20) + insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        val brand = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        brand.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_library)
            background = surface(accent, 14)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        brand.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(label("LECTURE LIBRARY", 10, muted).apply { letterSpacing = 0.14f; setPadding(0, 0, 0, dp(2)) })
            addView(label("Учебные лекции", 17).apply { setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, 0, 0) })
        })
        root.addView(brand)
        root.addView(label("БИБЛИОТЕКА МАТЕРИАЛОВ", 10, accent).apply { letterSpacing = 0.12f })
        titleView = label("Лекции", 25).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            accessibilityHeadingCompat()
        }
        subtitleView = label("", 14, muted)
        root.addView(titleView)
        root.addView(subtitleView)
        val navigation = LinearLayout(this).apply { setPadding(0, dp(6), 0, dp(10)) }
        navigation.addView(action("←  Назад") { goBack() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        navigation.addView(action("Скачанное") {
            if (busy) return@action
            downloads = true; directionId = null; subjectId = null; resetSearch(); render()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(navigation)
        search = EditText(this).apply {
            hint = "Поиск в текущем разделе"
            setSingleLine(true)
            textSize = 16f
            setTextColor(ink)
            setHintTextColor(muted)
            background = surface(Color.WHITE, 16, Color.rgb(219, 226, 240))
            backgroundTintList = null
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    page = 0; renderRows()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(52)))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(accent)
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(4)))
        statusView = label("", 12, muted).apply { setPadding(dp(2), dp(10), dp(2), dp(10)) }
        statusView.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        root.addView(statusView)
        cancelButton = action("Отменить загрузку") { cancelled.set(true); statusView.text = "Отмена…" }.apply { visibility = View.GONE }
        root.addView(cancelButton)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(1), 0, dp(1), dp(8)) }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply { setPadding(0, dp(10), 0, dp(12)); gravity = Gravity.CENTER_VERTICAL }
        bottom.addView(action("Обновить каталог", primary = true) { refresh() }, LinearLayout.LayoutParams(0, -2, 1.25f).apply { marginEnd = dp(8) })
        bottom.addView(action("О приложении") { about() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bottom)
    }

    private fun render() {
        val direction = loaded.catalog.directions.find { it.id == directionId }
        if (directionId != null && direction == null) { directionId = null; subjectId = null }
        val subject = direction?.subjects?.find { it.id == subjectId }
        if (subjectId != null && subject == null) subjectId = null
        titleView.text = when { downloads -> "Скачанные PDF"; subject != null -> subject.title; direction != null -> direction.title; else -> "Выберите направление" }
        subtitleView.text = when {
            downloads -> "На устройстве: ${size(repository.storageBytes())}"
            subject != null -> "${direction?.title}  /  ${subject.title}"
            direction != null -> "Выберите предмет"
             else -> "Все материалы под рукой. Начните со своего направления."
        }
        if (!busy) statusView.text = loaded.origin
        renderRows()
    }

    private data class Row(val title: String, val detail: String, val click: () -> Unit)

    private fun renderRows() {
        if (!::rows.isInitialized || !::search.isInitialized) return
        rows.removeAllViews()
        val query = search.text.toString().trim().lowercase(Locale.ROOT)
        val catalog = loaded.catalog
        val direction = catalog.directions.find { it.id == directionId }
        val subject = direction?.subjects?.find { it.id == subjectId }
        val entries = mutableListOf<Row>()
        if (downloads) {
            val seen = mutableSetOf<String>()
            catalog.collections.forEach { collection -> collection.lectures.sortedBy { it.number }.forEach { lecture ->
                if (repository.isDownloaded(lecture) && seen.add(lecture.sha256)) {
                    entries += Row("Лекция ${lecture.number} · ${collection.title}", "${lecture.title} · ${size(lecture.sizeBytes)}") { openLecture(lecture) }
                }
            } }
            rows.addView(action("Удалить все скачанные PDF") {
                if (busy) return@action
                showDialog("Освободить место?",
                    "Удалятся локальные PDF, включая файлы прежних каталогов. Материалы в GitHub останутся.",
                    positive = "Удалить", negative = "Отмена", destructive = true) {
                    work("Удаление PDF…", { repository.clearDownloads() }) { render() }
                }
            })
        } else if (subject != null) {
            catalog.collections.find { it.sourceId == subject.sourceId && it.id == subject.collectionId }
                ?.lectures?.sortedBy { it.number }?.forEach { lecture ->
                    val local = if (repository.isDownloaded(lecture)) " · на устройстве" else ""
                    entries += Row("Лекция ${lecture.number}", "${lecture.title.ifBlank { "PDF-документ" }} · ${size(lecture.sizeBytes)}$local") { openLecture(lecture) }
                }
        } else if (direction != null) {
            direction.subjects.sortedWith(compareBy({ it.order }, { it.title })).forEach { item ->
                val count = catalog.collections.find { it.sourceId == item.sourceId && it.id == item.collectionId }?.lectures?.size ?: 0
                entries += Row(item.title, "${item.category?.let { "$it · " } ?: ""}Лекций: $count") {
                    if (!busy) { subjectId = item.id; resetSearch(); render() }
                }
            }
        } else {
            catalog.directions.sortedWith(compareBy({ it.order }, { it.title })).forEach { item ->
                entries += Row(item.title, "Предметов: ${item.subjects.size}") {
                    if (!busy) { directionId = item.id; resetSearch(); render() }
                }
            }
        }
        val filtered = entries.filter { "${it.title} ${it.detail}".lowercase(Locale.ROOT).contains(query) }
        val pages = maxOf(1, (filtered.size + pageSize - 1) / pageSize)
        page = page.coerceIn(0, pages - 1)
        if (filtered.isEmpty()) rows.addView(label(if (query.isNotBlank()) "Ничего не найдено. Попробуйте другой запрос." else if (downloads) {
            "В текущем каталоге нет скачанных PDF. Ранее загруженные файлы учитываются в занятом месте и могут быть удалены кнопкой выше."
        } else "Лекции пока не добавлены. Обновите каталог после публикации материалов.", 15, muted).apply {
            background = surface(Color.WHITE, 20)
            setPadding(dp(20), dp(24), dp(20), dp(24))
        })
        filtered.drop(page * pageSize).take(pageSize).forEach { entry ->
            rows.addView(card(entry, subject != null || downloads), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        if (pages > 1) {
            rows.addView(label("Страница ${page + 1} / $pages", 14))
            if (page > 0) rows.addView(action("← Предыдущая") { page--; renderRows() })
            if (page + 1 < pages) rows.addView(action("Следующая →") { page++; renderRows() })
        }
    }

    private fun openLecture(lecture: Lecture) {
        work("Загрузка / проверка PDF (${size(lecture.sizeBytes)})…", { repository.obtain(lecture) { cancelled.get() } }) { file ->
            render()
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try { startActivity(intent) } catch (_: ActivityNotFoundException) {
                message("PDF сохранён", "На телефоне не найден просмотрщик PDF. Установите подходящий просмотрщик и откройте документ повторно из раздела «Скачанное».")
            }
        }
    }

    private fun refresh() {
        if (BuildConfig.CATALOG_VERSION_URL.isBlank()) {
            message("Демо-режим", "Репозитории ещё не подключены. Сейчас доступны все исходные направления и предметы без выдуманных PDF. Настройка адресов описана в README проекта.")
            return
        }
        work("Обновление каталога…", { repository.refresh(BuildConfig.CATALOG_VERSION_URL) { cancelled.get() } }) {
            loaded = it; resetSearch(); render()
        }
    }

    private fun about() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(16))
        }
        content.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_library)
            background = surface(accent, 16)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(12) })
        content.addView(label("О приложении", 23).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            accessibilityHeadingCompat()
        })
        content.addView(label("Учебные лекции · ${BuildConfig.VERSION_NAME}", 14, accent))
        content.addView(label("Библиотека PDF-лекций без регистрации. Скачивайте материалы и открывайте сохранённые документы без интернета.", 14, muted))
        fun info(title: String, value: String) {
            content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = surface(pale, 14)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                addView(label(title, 12, muted))
                addView(label(value, 14).apply { setTextIsSelectable(true) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        info("Каталог", "${loaded.origin}\nОбновлён: ${loaded.catalog.generatedAt}")
        info("Скачано на устройство", size(repository.storageBytes()))
        info("Авторство и права", "© 2026 xore-stud — создатель и правообладатель\nHarutoArai — помощник проекта")
        content.addView(label("Код приложения — MIT. Права на PDF-лекции принадлежат их авторам и правообладателям. Сторонние компоненты распространяются по собственным лицензиям.", 12, muted))
        content.addView(action("Лицензия MIT") {
            val license = assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
            showDialog("Лицензия MIT", license, positive = "Закрыть", selectable = true)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        content.addView(action("Сторонние компоненты") {
            val notices = listOf("THIRD_PARTY_NOTICES.txt", "APACHE-2.0.txt").joinToString("\n\n") { path ->
                assets.open(path).bufferedReader().use { it.readText() }
            }
            showDialog("Сторонние компоненты", notices, positive = "Закрыть", selectable = true)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        content.addView(label("Материалы публикуются через GitHub. Каталог обновляется отдельно от приложения. Для открытия PDF нужен установленный просмотрщик.", 12, muted).apply {
            setPadding(0, dp(16), 0, dp(8))
        })
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this).setView(scroll).create()
        content.addView(action("Проверить обновления", primary = true) { dialog.dismiss(); checkUpdate() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        content.addView(action("Закрыть") { dialog.dismiss() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        dialog.show()
        dialog.window?.setBackgroundDrawable(surface(Color.WHITE, 24))
    }

    private fun checkUpdate() {
        if (BuildConfig.UPDATE_MANIFEST_URL.isBlank() || BuildConfig.UPDATE_REPOSITORY.isBlank()) {
            message("Обновления ещё не подключены", "Адрес официального репозитория будет добавлен после его создания.")
            return
        }
        work("Проверка версии APK…", {
            CatalogCodec.update(HttpBytes.read(BuildConfig.UPDATE_MANIFEST_URL, 64 * 1024) { cancelled.get() }, BuildConfig.UPDATE_REPOSITORY)
        }) { update ->
            when {
                !update.published -> message("Первый выпуск ещё готовится", update.notes.ifBlank { "Официальный APK пока не опубликован. Эта установленная версия остаётся рабочей." })
                update.versionCode <= BuildConfig.VERSION_CODE -> message("Обновлений нет", "У вас актуальная версия приложения.")
                update.minAndroidApi > Build.VERSION.SDK_INT -> message("Требуется более новый Android", "Эта версия недоступна для вашего устройства.")
                else -> showDialog("Доступна ${update.versionName}",
                    "${size(update.sizeBytes)}\n\n${update.notes}\n\nОткроется официальный GitHub Release в браузере. В этой основе APK скачивается браузером, приложение само не проверяет хеш скачанного APK и не устанавливает его. Установку подтверждаете вы; Android проверяет подпись обновления.",
                    positive = "Открыть Release", negative = "Позже") {
                        val uri = Uri.parse(update.apkUrl)
                        val release = "https://github.com/${BuildConfig.UPDATE_REPOSITORY}/releases/tag/${uri.pathSegments[4]}"
                        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release))) }
                        catch (_: ActivityNotFoundException) { message("Нет браузера", "Откройте официальный репозиторий обновлений на другом устройстве.") }
                    }
            }
        }
    }

    private fun <T> work(label: String, task: () -> T, complete: (T) -> Unit) {
        if (busy) return
        busy = true; cancelled.set(false)
        progress.visibility = View.VISIBLE; cancelButton.visibility = View.VISIBLE; statusView.text = label
        executor.execute {
            val result = runCatching(task)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false; progress.visibility = View.GONE; cancelButton.visibility = View.GONE
                render()
                if (cancelled.get()) { statusView.text = "Операция отменена"; return@runOnUiThread }
                result.fold(complete) {
                    message("Не удалось выполнить операцию", (it.message ?: "Ошибка соединения или данных") + "\n\nПоследний рабочий каталог и ранее сохранённые PDF остаются на устройстве.")
                }
            }
        }
    }

    private fun goBack() {
        if (busy) { cancelled.set(true); return }
        when {
            downloads -> downloads = false
            subjectId != null -> subjectId = null
            directionId != null -> directionId = null
            else -> { finish(); return }
        }
        resetSearch(); render()
    }

    @Deprecated("Совместимость с Android 8–12", ReplaceWith("goBack()"))
    override fun onBackPressed() { goBack() }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("direction", directionId); outState.putString("subject", subjectId)
        outState.putBoolean("downloads", downloads)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        cancelled.set(true); executor.shutdownNow()
        super.onDestroy()
    }

    private fun resetSearch() { page = 0; search.setText("") }
    private fun message(title: String, body: String) { showDialog(title, body) }

    /** Единое оформление уведомлений, подтверждений и длинных лицензий. */
    private fun showDialog(
        title: String,
        body: String,
        positive: String = "Понятно",
        negative: String? = null,
        selectable: Boolean = false,
        destructive: Boolean = false,
        onPositive: () -> Unit = {}
    ) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        content.addView(label(title, 22).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            accessibilityHeadingCompat()
        })
        // Кнопки остаются видимыми даже у длинных сообщений и лицензий.
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (resources.displayMetrics.heightPixels * 0.45f).toInt()
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    limit
                } else minOf(limit, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            addView(label(body, if (selectable) 13 else 15, muted).apply {
                setPadding(0, dp(8), 0, dp(16))
                setTextIsSelectable(selectable)
            })
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(this).setView(content).create()
        content.addView(action(positive, primary = true) { dialog.dismiss(); onPositive() }.apply {
            if (destructive) background = touchSurface(Color.rgb(180, 42, 54), 14)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (negative != null) {
            content.addView(action(negative) { dialog.dismiss() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        dialog.show()
        dialog.window?.setBackgroundDrawable(surface(Color.WHITE, 24))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun label(value: String, fontSize: Int, color: Int = ink) = TextView(this).apply {
        text = value; textSize = fontSize.toFloat(); setTextColor(color); setPadding(0, dp(6), 0, dp(6))
    }
    private fun surface(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun touchSurface(color: Int, radius: Int, stroke: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(35, 55, 91, 218)), surface(color, radius, stroke), surface(Color.WHITE, radius))

    private fun View.accessibilityHeadingCompat() {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun card(entry: Row, pdf: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(96)
        setPadding(dp(16), dp(18), dp(14), dp(18))
        background = touchSurface(Color.WHITE, 22, Color.rgb(231, 235, 245))
        elevation = dp(2).toFloat()
        isClickable = true; isFocusable = true
        contentDescription = "${entry.title}. ${entry.detail}"
        setOnClickListener { entry.click() }
        val badge = if (pdf) "PDF" else when (entry.title) {
            "Химическая технология" -> "ХТ"
            "Биотехнология" -> "БТ"
            "МАХП" -> "МХ"
            else -> entry.title.take(2).uppercase(Locale.ROOT)
        }
        addView(label(badge, if (pdf) 12 else 17, accent).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, 0)
            background = surface(pale, 15)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(label(entry.title, 17).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, 0, 0, dp(4))
            })
            addView(label(entry.detail, 12, muted).apply { setPadding(0, 0, 0, 0) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(label("›", 24, accent).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(36)))
    }

    private fun action(value: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = dp(48); minimumHeight = dp(48)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        backgroundTintList = null
        background = touchSurface(if (primary) accent else pale, 14)
        stateListAnimator = null
        setTextColor(if (primary) Color.WHITE else accent)
        setOnClickListener { click() }
    }
    private fun size(bytes: Long) = String.format(Locale("ru"), "%.1f МиБ", bytes / (1024.0 * 1024.0))
}
