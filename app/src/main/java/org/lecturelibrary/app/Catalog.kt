package org.lecturelibrary.app

import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Опубликованный контракт, одинаковый для сборщика и Android. Не исходники репозиториев. */
@Serializable
data class Catalog(
    @SerialName("schema_version") val schemaVersion: Int,
    val revision: String,
    @SerialName("generated_at") val generatedAt: String,
    val directions: List<Direction>,
    val collections: List<LectureCollection>,
)

@Serializable
data class Direction(val id: String, val title: String, val order: Int, val subjects: List<Subject>)

@Serializable
data class Subject(
    val id: String,
    val title: String,
    val order: Int,
    @SerialName("source_id") val sourceId: String,
    @SerialName("collection_id") val collectionId: String,
    val category: String? = null,
)

@Serializable
data class LectureCollection(
    @SerialName("source_id") val sourceId: String,
    val id: String,
    val title: String,
    val lectures: List<Lecture>,
)

@Serializable
data class Lecture(
    val number: Int,
    val title: String = "",
    val url: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String,
)

@Serializable
data class CatalogPointer(
    @SerialName("schema_version") val schemaVersion: Int,
    val revision: String,
    @SerialName("catalog_url") val catalogUrl: String,
    val sha256: String,
)

@Serializable
data class AppUpdate(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("version_code") val versionCode: Int = 0,
    @SerialName("version_name") val versionName: String = "",
    @SerialName("min_android_api") val minAndroidApi: Int = 26,
    @SerialName("apk_url") val apkUrl: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val sha256: String = "",
    val notes: String = "",
    val published: Boolean = true,
)

object CatalogCodec {
    val json = Json { ignoreUnknownKeys = true; isLenient = false; coerceInputValues = false }
    const val MAX_CATALOG_BYTES = 2 * 1024 * 1024
    const val MAX_PDF_BYTES = 100L * 1024 * 1024
    private val slug = Regex("^[a-z][a-z0-9-]{0,47}$")
    private val hash = Regex("^[0-9a-f]{64}$")

    fun decode(bytes: ByteArray): Catalog {
        require(bytes.size <= MAX_CATALOG_BYTES) { "Каталог слишком большой" }
        return json.decodeFromString<Catalog>(bytes.toString(Charsets.UTF_8)).also(::validate)
    }

    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun validHash(value: String) = hash.matches(value)

    fun https(value: String): URI {
        val uri = URI(value)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.fragment == null) {
            "Нужен безопасный HTTPS-адрес"
        }
        require(uri.port == -1 || uri.port == 443) { "Недопустимый порт" }
        return uri
    }

    /** PDF только из опубликованных GitHub-источников, с неизменяемым commit SHA. */
    fun pdfUrl(value: String) {
        val uri = https(value)
        require(uri.host == "raw.githubusercontent.com" && uri.rawQuery == null)
        val parts = uri.path.split('/').filter(String::isNotEmpty)
        require(parts.size == 7 && parts[2].matches(Regex("[0-9a-f]{40}")))
        require(parts[3] == "collections" && slug.matches(parts[4]) && parts[5] == "lectures")
        require(parts[6].matches(Regex("lecture-[0-9]{4}\\.pdf")))
        require(uri.rawPath == uri.path && parts.none { it == "." || it == ".." })
    }

    fun validate(catalog: Catalog) {
        require(catalog.schemaVersion == 1) { "Неизвестная версия каталога" }
        require(catalog.revision.matches(Regex("[a-zA-Z0-9._-]{1,100}")))
        require(catalog.generatedAt.length in 1..64)
        require(catalog.directions.size in 1..40 && catalog.collections.size <= 1000)
        require(catalog.directions.map { it.id }.distinct().size == catalog.directions.size)
        val keys = catalog.collections.map { it.sourceId to it.id }
        require(keys.distinct().size == keys.size) { "Повтор набора лекций" }
        require(catalog.collections.sumOf { it.lectures.size } <= 5000)
        catalog.collections.forEach { collection ->
            id(collection.sourceId); id(collection.id); name(collection.title)
            require(collection.lectures.map { it.number }.distinct().size == collection.lectures.size)
            collection.lectures.forEach { lecture ->
                require(lecture.number in 1..9999 && lecture.title.length <= 200)
                require(lecture.sizeBytes in 1..MAX_PDF_BYTES && validHash(lecture.sha256))
                pdfUrl(lecture.url)
                require(URI(lecture.url).path.split('/')[5] == collection.id) { "Папка PDF не совпала с набором" }
                require(URI(lecture.url).path.endsWith("/lecture-%04d.pdf".format(Locale.ROOT, lecture.number)))
            }
        }
        catalog.directions.forEach { direction ->
            id(direction.id); name(direction.title)
            require(direction.subjects.size <= 40)
            require(direction.subjects.map { it.id }.distinct().size == direction.subjects.size)
            direction.subjects.forEach { subject ->
                id(subject.id); name(subject.title); id(subject.sourceId); id(subject.collectionId)
                subject.category?.let(::name)
                require((subject.sourceId to subject.collectionId) in keys) { "Нет набора для предмета" }
            }
        }
    }

    private fun id(value: String) = require(slug.matches(value)) { "Некорректный ID" }
    private fun name(value: String) = require(value.isNotBlank() && value.length <= 80 && value.none { it.code < 32 })

    fun pointer(bytes: ByteArray, origin: String): CatalogPointer {
        require(bytes.size <= 16 * 1024)
        val result = json.decodeFromString<CatalogPointer>(bytes.toString(Charsets.UTF_8))
        require(result.schemaVersion == 1 && validHash(result.sha256))
        val base = https(origin)
        val target = https(result.catalogUrl)
        require(base.host == target.host && base.port == target.port) { "Каталог сменил сервер" }
        require(result.revision.matches(Regex("[a-zA-Z0-9._-]{1,100}")))
        return result
    }

    fun update(bytes: ByteArray, repository: String): AppUpdate {
        require(bytes.size <= 64 * 1024)
        require(repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
        val result = json.decodeFromString<AppUpdate>(bytes.toString(Charsets.UTF_8))
        require(result.schemaVersion == 1 && result.notes.length <= 8000)
        if (!result.published) {
            require(result.versionCode == 0 && result.apkUrl.isEmpty() && result.sha256.isEmpty() && result.sizeBytes == 0L) {
                "Неопубликованный канал не должен содержать ссылку на APK"
            }
            return result
        }
        val uri = https(result.apkUrl)
        require(result.schemaVersion == 1 && result.versionCode > 0 && result.minAndroidApi >= 26)
        require(result.versionName.isNotBlank() && result.versionName.length <= 50 && result.notes.length <= 8000)
        require(result.sizeBytes in 1..200L * 1024 * 1024 && validHash(result.sha256))
        require(uri.host == "github.com" && uri.rawQuery == null && uri.rawPath == uri.path)
        val prefix = "/$repository/releases/download/"
        require(uri.path.startsWith(prefix)) { "Обновление не из официального репозитория" }
        val tail = uri.path.removePrefix(prefix).split('/')
        require(tail.size == 2 && tail.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) } && tail[1].endsWith(".apk"))
        return result
    }
}

object PdfIntegrity {
    fun validate(input: java.io.InputStream, lecture: Lecture, cancelled: () -> Boolean = { false }) {
        require(lecture.sizeBytes in 1..CatalogCodec.MAX_PDF_BYTES)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val header = ByteArray(5)
        val buffer = ByteArray(16 * 1024)
        var size = 0L
        while (true) {
            if (cancelled() || Thread.currentThread().isInterrupted) throw java.io.IOException("Загрузка отменена")
            val count = input.read(buffer)
            if (count == -1) break
            require(size + count <= lecture.sizeBytes) { "PDF превышает размер из каталога" }
            if (size < header.size) buffer.copyInto(header, size.toInt(), 0, minOf(count, header.size - size.toInt()))
            digest.update(buffer, 0, count)
            size += count
        }
        require(size == lecture.sizeBytes) { "PDF получен не полностью" }
        require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == lecture.sha256) { "PDF не совпал с каталогом" }
        require(size >= 5 && header.contentEquals("%PDF-".toByteArray())) { "Сервер вернул не PDF" }
    }

    fun validate(bytes: ByteArray, lecture: Lecture) {
        bytes.inputStream().use { validate(it, lecture) }
    }
}
