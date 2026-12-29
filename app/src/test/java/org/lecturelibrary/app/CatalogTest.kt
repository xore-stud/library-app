package org.lecturelibrary.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.encodeToString

class CatalogTest {
    private fun demo() = CatalogCodec.decode(File("src/main/assets/demo-catalog.json").readBytes())
    private fun lecture() = Lecture(
        1, "Введение",
        "https://raw.githubusercontent.com/example/lectures-chem/${"a".repeat(40)}/collections/hgs/lectures/lecture-0001.pdf",
        100, "b".repeat(64),
    )
    private fun populated() = demo().let { catalog ->
        catalog.copy(collections = catalog.collections.mapIndexed { index, c ->
            if (index == 0) c.copy(lectures = listOf(lecture())) else c
        })
    }
    private fun rejects(block: () -> Unit) {
        try { block() } catch (_: IllegalArgumentException) { return }
        fail("Ожидался отказ валидации")
    }

    @Test fun demoHasOriginalDirections() {
        assertEquals(listOf("Химическая технология", "Биотехнология", "МАХП"), demo().directions.sortedBy { it.order }.map { it.title })
        assertEquals(listOf(4, 3, 3), demo().directions.map { it.subjects.size })
    }
    @Test fun demoDoesNotInventPdfFiles() { assertTrue(demo().collections.all { it.lectures.isEmpty() }) }
    @Test fun catalogRoundTrip() {
        val value = populated()
        assertEquals(value, CatalogCodec.decode(CatalogCodec.json.encodeToString(value).toByteArray()))
    }
    @Test fun checksumMatchesKnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", CatalogCodec.digest("abc".toByteArray()))
    }
    @Test fun pdfIntegrityChecksSizeHashAndSignature() {
        val bytes = "%PDF-1.4\n%%EOF".toByteArray()
        val item = lecture().copy(sizeBytes = bytes.size.toLong(), sha256 = CatalogCodec.digest(bytes))
        PdfIntegrity.validate(bytes, item)
        rejects { PdfIntegrity.validate(bytes + 0, item) }
        rejects { PdfIntegrity.validate(bytes, item.copy(sha256 = "0".repeat(64))) }
        val html = "<html>error</html>".toByteArray()
        rejects { PdfIntegrity.validate(html, item.copy(sizeBytes = html.size.toLong(), sha256 = CatalogCodec.digest(html))) }
    }
    @Test fun numberingDoesNotDependOnDeviceLocale() {
        val original = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar"))
            CatalogCodec.validate(populated())
        } finally { java.util.Locale.setDefault(original) }
    }
    @Test fun rejectsUnknownSchema() { rejects { CatalogCodec.validate(demo().copy(schemaVersion = 2)) } }
    @Test fun rejectsDuplicateDirections() { rejects { CatalogCodec.validate(demo().let { it.copy(directions = it.directions + it.directions[0]) }) } }
    @Test fun rejectsDuplicateCollections() { rejects { CatalogCodec.validate(demo().let { it.copy(collections = it.collections + it.collections[0]) }) } }
    @Test fun rejectsMissingCollection() { rejects { CatalogCodec.validate(demo().let { it.copy(collections = emptyList()) }) } }
    @Test fun rejectsDuplicateSubjects() {
        rejects { CatalogCodec.validate(demo().let { catalog -> catalog.copy(directions = catalog.directions.mapIndexed { i, d ->
            if (i == 0) d.copy(subjects = d.subjects + d.subjects[0]) else d
        }) }) }
    }
    @Test fun independentAndSharedCollectionsAreExplicit() {
        val catalog = demo()
        assertNotEquals(catalog.directions[0].subjects[2].sourceId, catalog.directions[1].subjects[1].sourceId)
        val shared = catalog.directions[1].subjects[1].copy(sourceId = "chem", collectionId = "colloid-chem")
        CatalogCodec.validate(catalog.copy(directions = catalog.directions.mapIndexed { i, d ->
            if (i == 1) d.copy(subjects = d.subjects.map { if (it.id == "colloid") shared else it }) else d
        }))
    }
    @Test fun rejectsDuplicateLectureNumber() {
        rejects { CatalogCodec.validate(populated().let { catalog -> catalog.copy(collections = catalog.collections.mapIndexed { i, c ->
            if (i == 0) c.copy(lectures = c.lectures + c.lectures[0]) else c
        }) }) }
    }
    @Test fun rejectsMutableBranchPdf() { rejects { CatalogCodec.pdfUrl(lecture().url.replace("a".repeat(40), "main")) } }
    @Test fun rejectsForeignPdfHost() { rejects { CatalogCodec.pdfUrl(lecture().url.replace("raw.githubusercontent.com", "example.org")) } }
    @Test fun rejectsHttp() { rejects { CatalogCodec.https("http://github.com/x") } }
    @Test fun rejectsCredentials() { rejects { CatalogCodec.https("https://user:password@github.com/x") } }
    @Test fun rejectsCustomPort() { rejects { CatalogCodec.https("https://github.com:444/x") } }
    @Test fun rejectsTraversal() { rejects { CatalogCodec.pdfUrl(lecture().url.replace("/hgs/", "/../")) } }
    @Test fun rejectsEncodedPath() { rejects { CatalogCodec.pdfUrl(lecture().url.replace("/hgs/", "/%68gs/")) } }
    @Test fun rejectsOversizedCatalog() { rejects { CatalogCodec.decode(ByteArray(CatalogCodec.MAX_CATALOG_BYTES + 1)) } }
    @Test fun rejectsZeroAndHugePdf() {
        for (size in listOf(0L, CatalogCodec.MAX_PDF_BYTES + 1)) {
            rejects { CatalogCodec.validate(populated().let { catalog -> catalog.copy(collections = catalog.collections.mapIndexed { i, c ->
                if (i == 0) c.copy(lectures = listOf(lecture().copy(sizeBytes = size))) else c
            }) }) }
        }
    }
    @Test fun acceptsPdfAt100MibLimit() {
        assertEquals(100L * 1024 * 1024, CatalogCodec.MAX_PDF_BYTES)
        val catalog = populated()
        CatalogCodec.validate(catalog.copy(collections = catalog.collections.mapIndexed { i, c ->
            if (i == 0) c.copy(lectures = listOf(lecture().copy(sizeBytes = CatalogCodec.MAX_PDF_BYTES))) else c
        }))
    }
    @Test fun streamingPdfValidationHandlesShortReadsAndTruncation() {
        val bytes = "%PDF-1.4\n%%EOF".toByteArray()
        val item = lecture().copy(sizeBytes = bytes.size.toLong(), sha256 = CatalogCodec.digest(bytes))
        val input = object : java.io.ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1))
        }
        input.use { PdfIntegrity.validate(it, item) }
        rejects { bytes.dropLast(1).toByteArray().inputStream().use { PdfIntegrity.validate(it, item) } }
    }
    @Test fun streamingTransferEnforcesLimitAndCancellation() {
        val bytes = ByteArray(40_000) { (it % 256).toByte() }
        val output = java.io.ByteArrayOutputStream()
        HttpBytes.copyLimited(bytes.inputStream(), output, bytes.size) { false }
        assertArrayEquals(bytes, output.toByteArray())
        val limited = java.io.ByteArrayOutputStream()
        try {
            HttpBytes.copyLimited(bytes.inputStream(), limited, 20_000) { false }
            fail("Ожидался отказ при превышении размера")
        } catch (_: java.io.IOException) { assertTrue(limited.size() <= 20_000) }
        val cancelled = java.io.ByteArrayOutputStream()
        try {
            HttpBytes.copyLimited(bytes.inputStream(), cancelled, bytes.size) { true }
            fail("Ожидалась отмена")
        } catch (_: java.io.IOException) { assertEquals(0, cancelled.size()) }
    }
    @Test fun rejectsNumberFileMismatch() {
        rejects { CatalogCodec.validate(populated().let { catalog -> catalog.copy(collections = catalog.collections.mapIndexed { i, c ->
            if (i == 0) c.copy(lectures = listOf(lecture().copy(number = 2))) else c
        }) }) }
    }
    @Test fun pointerRequiresSameHostAndHash() {
        val pointer = CatalogPointer(1, "rev-1", "https://example.github.io/library-registry/catalog.json", "a".repeat(64))
        val bytes = CatalogCodec.json.encodeToString(pointer).toByteArray()
        assertEquals(pointer, CatalogCodec.pointer(bytes, "https://example.github.io/library-registry/version.json"))
        rejects { CatalogCodec.pointer(bytes, "https://attacker.example/version.json") }
        rejects { CatalogCodec.pointer(CatalogCodec.json.encodeToString(pointer.copy(sha256 = "bad")).toByteArray(), "https://example.github.io/version.json") }
    }
    @Test fun updateOnlyFromOfficialRelease() {
        val update = AppUpdate(1, 2, "0.2", 26, "https://github.com/example/library-updates/releases/download/v0.2/app.apk", 1000, "a".repeat(64))
        fun bytes(value: AppUpdate) = CatalogCodec.json.encodeToString(value).toByteArray()
        assertEquals(update, CatalogCodec.update(bytes(update), "example/library-updates"))
        rejects { CatalogCodec.update(bytes(update), "attacker/library-updates") }
        rejects { CatalogCodec.update(bytes(update.copy(apkUrl = update.apkUrl.replace("github.com/", "github.com.evil.example/"))), "example/library-updates") }
        rejects { CatalogCodec.update(bytes(update.copy(apkUrl = update.apkUrl.replace("app.apk", "../app.apk"))), "example/library-updates") }
    }
    @Test fun unpublishedUpdateChannelHasNoInventedApk() {
        val bytes = """{"schema_version":1,"published":false,"notes":"Первый выпуск готовится"}""".toByteArray()
        val update = CatalogCodec.update(bytes, "xore-stud/library-updates")
        assertFalse(update.published)
        assertEquals("", update.apkUrl)
        rejects { CatalogCodec.update("""{"schema_version":1,"published":true}""".toByteArray(), "xore-stud/library-updates") }
    }
    @Test fun unpublishedChannelCannotHideDownloadLink() {
        val update = AppUpdate(1, apkUrl = "https://example.org/fake.apk", published = false)
        rejects { CatalogCodec.update(CatalogCodec.json.encodeToString(update).toByteArray(), "xore-stud/library-updates") }
    }
}
