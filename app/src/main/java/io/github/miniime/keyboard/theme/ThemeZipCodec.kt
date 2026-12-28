package io.github.miniime.keyboard.theme

import android.content.Context
import android.net.Uri
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class InstalledCustomTheme(
    val spec: CustomThemeSpec,
    val imageFile: File?
)

/**
 * Manages Mini IME's native theme ZIP format (theme.json + optional background image)
 * and user-selected local background images.
 *
 * Security & performance guarantees:
 * - In-memory cache prevents Main-thread disk scanning on every `onStartInputView()`.
 * - Strict path traversal sanitization on theme IDs and ZIP entry names.
 * - Bounded ZIP extraction limits (entry count, JSON size, image size, total bytes) prevent Zip Bombs / OOM.
 * - Guaranteed temp-dir cleanup and old background-image pruning prevent storage leaks.
 */
class ThemeRepository(private val context: Context) {

    companion object {
        private const val MAX_ZIP_ENTRIES = 32
        private const val MAX_THEME_JSON_BYTES = 256 * 1024L
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024L
        private const val MAX_TOTAL_ZIP_BYTES = 24 * 1024 * 1024L

        internal fun sanitizeThemeId(rawId: String): String {
            val cleaned = rawId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
            if (cleaned.isEmpty() || cleaned.none { it.isLetterOrDigit() }) {
                return "theme_${UUID.randomUUID().toString().take(8)}"
            }
            return cleaned.take(64)
        }
    }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val cacheLock = Any()

    @Volatile
    private var cachedThemes: List<InstalledCustomTheme>? = null

    private fun themesRootDir(): File = File(context.filesDir, "custom_themes").apply { mkdirs() }
    private fun backgroundsDir(): File = File(context.filesDir, "backgrounds").apply { mkdirs() }

    private fun resolveSafeChildDir(root: File, rawId: String): File {
        val safeId = sanitizeThemeId(rawId)
        val candidate = File(root, safeId)
        val rootCanonical = root.canonicalPath
        val candCanonical = candidate.canonicalPath
        if (!candCanonical.startsWith(rootCanonical + File.separator)) {
            throw SecurityException("不正なテーマIDです")
        }
        return candidate
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedThemes = null
        }
    }

    fun listInstalledThemes(): List<InstalledCustomTheme> {
        cachedThemes?.let { return it }
        synchronized(cacheLock) {
            cachedThemes?.let { return it }
            val root = themesRootDir()
            val rootCanonical = root.canonicalPath
            val loaded = root.listFiles()
                ?.filter { it.isDirectory }
                ?.mapNotNull { dir ->
                    val specFile = File(dir, "theme.json")
                    if (!specFile.exists()) return@mapNotNull null
                    try {
                        val spec = json.decodeFromString<CustomThemeSpec>(specFile.readText(Charsets.UTF_8))
                        val imgName = spec.backgroundImageFileName?.let { File(it).name }
                        val img = imgName?.let { File(dir, it) }?.takeIf {
                            it.exists() && it.canonicalPath.startsWith(rootCanonical + File.separator)
                        }
                        InstalledCustomTheme(spec, img)
                    } catch (_: Throwable) {
                        null
                    }
                }
                ?.sortedBy { it.spec.name }
                ?: emptyList()
            cachedThemes = loaded
            return loaded
        }
    }

    fun findThemeById(id: String?): InstalledCustomTheme? {
        if (id.isNullOrBlank()) return null
        return listInstalledThemes().firstOrNull { it.spec.id == id }
    }

    fun saveCustomTheme(spec: CustomThemeSpec, sourceImageFile: File? = null): InstalledCustomTheme {
        val root = themesRootDir()
        val safeId = sanitizeThemeId(spec.id)
        val dir = resolveSafeChildDir(root, safeId).apply { mkdirs() }
        var finalImageName = spec.backgroundImageFileName?.let { File(it).name }
        if (sourceImageFile != null && sourceImageFile.exists()) {
            val ext = sourceImageFile.extension.replace(Regex("[^a-zA-Z0-9]"), "").ifBlank { "jpg" }
            finalImageName = "background.$ext"
            val copiedImage = File(dir, finalImageName)
            if (sourceImageFile.canonicalPath != copiedImage.canonicalPath) {
                sourceImageFile.copyTo(copiedImage, overwrite = true)
            }
        }
        val finalSpec = spec.copy(id = safeId, backgroundImageFileName = finalImageName)
        File(dir, "theme.json").writeText(json.encodeToString(finalSpec), Charsets.UTF_8)
        invalidateCache()
        val img = finalImageName?.let { File(dir, it) }?.takeIf { it.exists() }
        return InstalledCustomTheme(finalSpec, img)
    }

    fun deleteTheme(id: String) {
        val root = themesRootDir()
        val dir = try {
            resolveSafeChildDir(root, id)
        } catch (_: SecurityException) {
            return
        }
        if (dir.exists()) {
            dir.deleteRecursively()
            invalidateCache()
        }
    }

    /**
     * Copies a user-selected image Uri into app-internal storage (pruning older orphaned `bg_*.img` files).
     */
    fun copyBackgroundImageFromUri(uri: Uri): File? {
        val dir = backgroundsDir()
        val target = File(dir, "bg_${System.currentTimeMillis()}.img")
        var copied = false
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output ->
                    copyBounded(input, output, MAX_IMAGE_BYTES)
                }
                copied = true
            } ?: return null
            // Prune replaced background image files so multi-MB photos don't accumulate
            dir.listFiles()?.forEach { existing ->
                if (existing != target && existing.name.startsWith("bg_")) {
                    runCatching { existing.delete() }
                }
            }
            target
        } catch (_: Throwable) {
            null
        } finally {
            if (!copied && target.exists()) {
                runCatching { target.delete() }
            }
        }
    }

    fun resolveSafeBackgroundFile(path: String?): File? {
        if (path.isNullOrBlank()) return null
        return try {
            val dirCanonical = backgroundsDir().canonicalPath
            val prefix = if (dirCanonical.endsWith(File.separator)) dirCanonical else dirCanonical + File.separator
            val file = File(path).canonicalFile
            if (file.isFile && file.path.startsWith(prefix)) file else null
        } catch (_: Throwable) {
            null
        }
    }

    fun isSafeBackgroundPath(path: String?): Boolean = resolveSafeBackgroundFile(path) != null

    fun deleteBackgroundImage(path: String?) {
        resolveSafeBackgroundFile(path)?.let { file ->
            runCatching { file.delete() }
        }
    }

    fun exportThemeZip(spec: CustomThemeSpec, imageFile: File?, outputStream: OutputStream) {
        ZipOutputStream(outputStream).use { zos ->
            val exportImageName = if (imageFile != null && imageFile.exists()) {
                val ext = imageFile.extension.replace(Regex("[^a-zA-Z0-9]"), "").ifBlank { "jpg" }
                "background.$ext"
            } else {
                null
            }
            val finalSpec = spec.copy(backgroundImageFileName = exportImageName)
            zos.putNextEntry(ZipEntry("theme.json"))
            zos.write(json.encodeToString(finalSpec).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            if (imageFile != null && imageFile.exists() && exportImageName != null) {
                zos.putNextEntry(ZipEntry(exportImageName))
                FileInputStream(imageFile).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    fun importThemeZip(inputStream: InputStream): InstalledCustomTheme {
        var parsedSpec: CustomThemeSpec? = null
        val root = themesRootDir()
        val tempId = "tmp_theme_${UUID.randomUUID().toString().take(8)}"
        val tempDir = File(root, tempId).apply { mkdirs() }
        val extractedImages = mutableMapOf<String, File>()
        var finalDir: File? = null

        try {
            var entryCount = 0
            var totalBytes = 0L

            ZipInputStream(inputStream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw IllegalArgumentException("ZIP内のファイル数が上限を超えています")
                    }
                    val safeName = File(entry.name).name
                    if (!entry.isDirectory && safeName.isNotEmpty() && safeName != "." && safeName != "..") {
                        if (safeName == "theme.json") {
                            val baos = ByteArrayOutputStream()
                            val written = copyBounded(zis, baos, MAX_THEME_JSON_BYTES)
                            totalBytes += written
                            if (totalBytes > MAX_TOTAL_ZIP_BYTES) {
                                throw IllegalArgumentException("ZIPサイズ上限を超えています")
                            }
                            parsedSpec = json.decodeFromString<CustomThemeSpec>(baos.toString(Charsets.UTF_8.name()))
                        } else if (safeName.endsWith(".png", true) ||
                            safeName.endsWith(".jpg", true) ||
                            safeName.endsWith(".jpeg", true) ||
                            safeName.endsWith(".webp", true) ||
                            safeName.endsWith(".img", true)
                        ) {
                            val outFile = File(tempDir, safeName)
                            val written = FileOutputStream(outFile).use { out ->
                                copyBounded(zis, out, MAX_IMAGE_BYTES)
                            }
                            totalBytes += written
                            if (totalBytes > MAX_TOTAL_ZIP_BYTES) {
                                throw IllegalArgumentException("ZIPサイズ上限を超えています")
                            }
                            extractedImages[safeName] = outFile
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val spec = parsedSpec ?: throw IllegalArgumentException("ZIP内に theme.json が見つかりません")
            val finalId = sanitizeThemeId(spec.id.ifBlank { "theme_${UUID.randomUUID().toString().take(8)}" })
            finalDir = resolveSafeChildDir(root, finalId).apply { mkdirs() }
            val imgName = spec.backgroundImageFileName?.let { File(it).name }
            val matchedImg = imgName?.let { extractedImages[it] } ?: extractedImages.values.firstOrNull()
            val finalImgFile = matchedImg?.let { src ->
                val dst = File(finalDir, src.name)
                src.copyTo(dst, overwrite = true)
                dst
            }
            val finalSpec = spec.copy(id = finalId, backgroundImageFileName = finalImgFile?.name)
            File(finalDir, "theme.json").writeText(json.encodeToString(finalSpec), Charsets.UTF_8)
            invalidateCache()
            return InstalledCustomTheme(finalSpec, finalImgFile)
        } finally {
            if (tempDir.exists() && (finalDir == null || tempDir.canonicalPath != finalDir.canonicalPath)) {
                runCatching { tempDir.deleteRecursively() }
            }
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("ファイルサイズが上限（${maxBytes / (1024 * 1024)}MB）を超えています")
            }
            output.write(buf, 0, read)
        }
        return total
    }
}
