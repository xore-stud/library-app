package org.lecturelibrary.app

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/** Ограниченная HTTPS-загрузка. Перенаправления не могут увести на другой сервер. */
object HttpBytes {
    fun read(address: String, limit: Int, cancelled: () -> Boolean = { false }): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        transfer(address, limit, output, cancelled)
        return output.toByteArray()
    }

    fun transfer(address: String, limit: Int, output: java.io.OutputStream, cancelled: () -> Boolean) {
        val uri = CatalogCodec.https(address)
        var current = address
        repeat(5) {
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "LectureLibrary/${BuildConfig.VERSION_NAME}")
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: throw IOException("Пустое перенаправление")
                    val target = CatalogCodec.https(URL(URL(current), location).toString())
                    require(target.host == uri.host && target.port == uri.port) { "Смена сервера при загрузке запрещена" }
                    current = target.toString()
                } else {
                    if (status != 200) throw IOException("Сервер вернул HTTP $status")
                    if (connection.contentLengthLong > limit) throw IOException("Файл превышает допустимый размер")
                    connection.inputStream.use { copyLimited(it, output, limit, cancelled) }
                    return
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Слишком много перенаправлений")
    }

    internal fun copyLimited(input: java.io.InputStream, output: java.io.OutputStream, limit: Int, cancelled: () -> Boolean) {
        val buffer = ByteArray(16 * 1024)
        var size = 0L
        while (true) {
            if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("Загрузка отменена")
            val count = input.read(buffer)
            if (count == -1) break
            if (size + count > limit) throw IOException("Файл превышает допустимый размер")
            output.write(buffer, 0, count)
            size += count
        }
    }
}

data class LoadedCatalog(val catalog: Catalog, val origin: String)

class LibraryRepository(private val context: Context) {
    private val cache = AtomicFile(File(context.filesDir, "catalog.json"))
    private val pdfDirectory = File(context.filesDir, "pdf").apply { mkdirs() }

    fun local(): LoadedCatalog {
        if (cache.baseFile.exists() || File(cache.baseFile.path + ".bak").exists()) {
            try {
                val bytes = cache.openRead().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= CatalogCodec.MAX_CATALOG_BYTES)
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                return LoadedCatalog(CatalogCodec.decode(bytes), "Сохранённый каталог · доступен без сети")
            } catch (_: Exception) {
                // Повреждённый кеш не заменяет встроенный рабочий каталог.
            }
        }
        val bytes = context.assets.open("demo-catalog.json").use { it.readBytes() }
        val origin = if (BuildConfig.CATALOG_VERSION_URL.isBlank()) {
            "Демо · реальные репозитории ещё не подключены"
        } else {
            "Встроенный каталог · сетевая версия ещё не сохранена"
        }
        return LoadedCatalog(CatalogCodec.decode(bytes), origin)
    }

    fun refresh(versionUrl: String, cancelled: () -> Boolean): LoadedCatalog {
        require(versionUrl.isNotBlank()) { "Адрес каталога пока не настроен" }
        val pointer = CatalogCodec.pointer(HttpBytes.read(versionUrl, 16 * 1024, cancelled), versionUrl)
        val bytes = HttpBytes.read(pointer.catalogUrl, CatalogCodec.MAX_CATALOG_BYTES, cancelled)
        require(CatalogCodec.digest(bytes) == pointer.sha256) { "Не совпала контрольная сумма каталога" }
        val catalog = CatalogCodec.decode(bytes)
        require(catalog.revision == pointer.revision) { "Ревизия каталога не совпала" }
        // Сеть/валидация завершились до начала записи; старый кеш не теряется при сбое.
        val output = cache.startWrite()
        try {
            output.write(bytes)
            cache.finishWrite(output)
        } catch (error: Exception) {
            cache.failWrite(output)
            throw error
        }
        return LoadedCatalog(catalog, "Каталог обновлён из GitHub")
    }

    fun file(lecture: Lecture) = File(pdfDirectory, "${lecture.sha256}.pdf")

    fun isDownloaded(lecture: Lecture): Boolean = file(lecture).let { it.isFile && it.length() == lecture.sizeBytes }

    fun storageBytes(): Long = pdfDirectory.listFiles()?.filter { it.extension == "pdf" }?.sumOf { it.length() } ?: 0

    fun clearDownloads() {
        pdfDirectory.listFiles()?.filter { it.extension == "pdf" }?.forEach {
            if (!it.delete()) throw IOException("Не удалось удалить один из PDF")
        }
    }

    /** Выполнять вне главного потока. Хеш проверяется также при открытии локальной копии. */
    fun obtain(lecture: Lecture, cancelled: () -> Boolean): File {
        val target = file(lecture)
        if (target.isFile && target.length() == lecture.sizeBytes && digestFile(target) == lecture.sha256) return target
        CatalogCodec.pdfUrl(lecture.url)
        require(lecture.sizeBytes in 1..CatalogCodec.MAX_PDF_BYTES)
        // PDF до 100 МиБ записывается и проверяется потоково, без буфера размером с файл.
        val temporary = File(pdfDirectory, "${UUID.randomUUID()}.part")
        try {
            temporary.outputStream().use { HttpBytes.transfer(lecture.url, lecture.sizeBytes.toInt(), it, cancelled) }
            temporary.inputStream().use { PdfIntegrity.validate(it, lecture, cancelled) }
            if (cancelled()) throw IOException("Загрузка отменена")
            if (!temporary.renameTo(target)) throw IOException("Не удалось сохранить PDF")
        } finally {
            temporary.delete()
        }
        return target
    }

    private fun digestFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
