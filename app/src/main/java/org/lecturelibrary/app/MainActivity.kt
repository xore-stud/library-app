package org.lecturelibrary.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
            setBackgroundColor(Color.rgb(244, 247, 246))
            setPadding(dp(20), dp(14), dp(20), 0)
        }
        // Insets нужны для Android 15 с edge-to-edge и устройств с вырезами.
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(dp(20) + insets.systemWindowInsetLeft, dp(14) + insets.systemWindowInsetTop,
                dp(20) + insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        root.addView(label("БИБЛИОТЕКА ЛЕКЦИЙ", 12, Color.rgb(22, 107, 100)))
        titleView = label("Лекции", 28).apply { setTypeface(typeface, Typeface.BOLD) }
        subtitleView = label("", 14)
        root.addView(titleView)
        root.addView(subtitleView)
        val navigation = LinearLayout(this)
        navigation.addView(action("Назад") { goBack() }, LinearLayout.LayoutParams(0, dp(52), 1f))
        navigation.addView(action("Скачанное") {
            if (busy) return@action
            downloads = true; directionId = null; subjectId = null; resetSearch(); render()
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(navigation)
        search = EditText(this).apply {
            hint = "Поиск в текущем разделе"
            setSingleLine(true)
            textSize = 16f
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    page = 0; renderRows()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(56)))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(4)))
        statusView = label("", 13)
        root.addView(statusView)
        cancelButton = action("Отменить загрузку") { cancelled.set(true); statusView.text = "Отмена…" }.apply { visibility = View.GONE }
        root.addView(cancelButton)
        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this)
        bottom.addView(action("Обновить каталог") { refresh() }, LinearLayout.LayoutParams(0, dp(56), 1f))
        bottom.addView(action("О приложении") { about() }, LinearLayout.LayoutParams(0, dp(56), 1f))
        root.addView(bottom)
    }

    private fun render() {
        val direction = loaded.catalog.directions.find { it.id == directionId }
        if (directionId != null && direction == null) { directionId = null; subjectId = null }
        val subject = direction?.subjects?.find { it.id == subjectId }
        if (subjectId != null && subject == null) subjectId = null
        titleView.text = when { downloads -> "Скачанные PDF"; subject != null -> subject.title; direction != null -> direction.title; else -> "Ваши лекции" }
        subtitleView.text = when {
            downloads -> "На устройстве: ${size(repository.storageBytes())}"
            subject != null -> "${direction?.title}  /  ${subject.title}"
            direction != null -> "Выберите предмет"
            else -> "Выберите направление обучения"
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
                AlertDialog.Builder(this).setTitle("Освободить место?")
                    .setMessage("Удалятся локальные PDF, включая файлы прежних каталогов. Материалы в GitHub останутся.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ ->
                        work("Удаление PDF…", { repository.clearDownloads() }) { render() }
                    }.show()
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
            catalog.directions.sortedWith(compareBy({ it.order }, { it.title })).forEachIndexed { index, item ->
                entries += Row("${index + 1}. ${item.title}", "Предметов: ${item.subjects.size}") {
                    if (!busy) { directionId = item.id; resetSearch(); render() }
                }
            }
        }
        val filtered = entries.filter { "${it.title} ${it.detail}".lowercase(Locale.ROOT).contains(query) }
        val pages = maxOf(1, (filtered.size + pageSize - 1) / pageSize)
        page = page.coerceIn(0, pages - 1)
        if (filtered.isEmpty()) rows.addView(label(if (query.isNotBlank()) "Ничего не найдено" else if (downloads) {
            "В текущем каталоге нет скачанных PDF. Ранее загруженные файлы учитываются в занятом месте и могут быть удалены кнопкой выше."
        } else "Лекции пока не добавлены. После подключения GitHub они появятся здесь.", 16))
        filtered.drop(page * pageSize).take(pageSize).forEach { entry ->
            rows.addView(action("${entry.title}\n${entry.detail}", entry.click), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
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
                AlertDialog.Builder(this).setTitle("PDF сохранён")
                    .setMessage("На телефоне не найден просмотрщик PDF. Установите подходящий просмотрщик и откройте документ повторно из раздела «Скачанное».")
                    .setPositiveButton("Понятно", null).show()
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
        AlertDialog.Builder(this).setTitle("Лекции · ${BuildConfig.VERSION_NAME}")
            .setMessage("Публичная библиотека PDF. Регистрация не требуется.\n\nКаталог: ${loaded.catalog.revision}\n${loaded.catalog.generatedAt}\n\nСкачанное: ${size(repository.storageBytes())}\n\nАдминистраторы добавляют материалы через GitHub. Приватных ключей и прав редактирования в приложении нет.")
            .setPositiveButton("Проверить APK") { _, _ -> checkUpdate() }.setNegativeButton("Закрыть", null).show()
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
                else -> AlertDialog.Builder(this).setTitle("Доступна ${update.versionName}")
                    .setMessage("${size(update.sizeBytes)}\n\n${update.notes}\n\nОткроется официальный GitHub Release в браузере. В этой основе APK скачивается браузером, приложение само не проверяет хеш скачанного APK и не устанавливает его. Установку подтверждаете вы; Android проверяет подпись обновления.")
                    .setNegativeButton("Позже", null).setPositiveButton("Открыть Release") { _, _ ->
                        val uri = Uri.parse(update.apkUrl)
                        val release = "https://github.com/${BuildConfig.UPDATE_REPOSITORY}/releases/tag/${uri.pathSegments[4]}"
                        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release))) }
                        catch (_: ActivityNotFoundException) { message("Нет браузера", "Откройте официальный репозиторий обновлений на другом устройстве.") }
                    }.show()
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
    private fun message(title: String, body: String) { AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("Понятно", null).show() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun label(value: String, fontSize: Int, color: Int = Color.rgb(27, 45, 42)) = TextView(this).apply {
        text = value; textSize = fontSize.toFloat(); setTextColor(color); setPadding(0, dp(6), 0, dp(6))
    }
    private fun action(value: String, click: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; textSize = 15f; minHeight = dp(52)
        setTextColor(Color.rgb(22, 83, 78)); setOnClickListener { click() }
    }
    private fun size(bytes: Long) = String.format(Locale("ru"), "%.1f МиБ", bytes / (1024.0 * 1024.0))
}
