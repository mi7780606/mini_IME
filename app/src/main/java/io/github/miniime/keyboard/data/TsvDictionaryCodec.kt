package io.github.miniime.keyboard.data

import io.github.miniime.keyboard.engine.UserDictWord
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipInputStream

/**
 * Import/Export codec compatible with Gboard (`.zip` PersonalDictionary export & `dictionary.txt`)
 * and Google Japanese Input TSV user dictionaries.
 *
 * Supported input formats:
 * - Google Japanese Input / Mini IME TSV: `reading<TAB>word<TAB>pos[<TAB>comment]`
 * - Gboard Personal Dictionary (`# Gboard Dictionary version:1` / `.zip`):
 *   `shortcut<TAB>word<TAB>locale[<TAB>pos]`
 */
object TsvDictionaryCodec {

    private const val MAX_IMPORT_BYTES = 16 * 1024 * 1024 // 16 MB safety cap
    internal const val MAX_ZIP_ENTRIES = 64 // Zip-bomb entry count guard
    private val LOCALE_TAG_REGEX = Regex("^(?:all|[a-z]{2,3}(?:[-_][A-Za-z0-9]{2,8})*)$", RegexOption.IGNORE_CASE)

    val standardPosList: List<String> = listOf(
        "名詞",
        "固有名詞",
        "人名",
        "姓",
        "名",
        "組織",
        "地名",
        "短縮よみ",
        "サジェストのみ",
        "名詞サ変",
        "名詞形動",
        "アルファベット",
        "記号",
        "顔文字",
        "副詞",
        "感動詞",
        "形容詞",
        "抑制単語"
    )

    private val standardPosSet: Set<String> = standardPosList.toHashSet()

    /**
     * Normalizes user dictionary readings for Mozc & candidate matching:
     * - Trims whitespace
     * - Converts full-width Katakana (`ァ..ヶ`) to Hiragana (`ぁ..ゖ`)
     * - Converts full-width ASCII (`！..～`) to half-width lowercase ASCII
     */
    fun normalizeReading(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        for (ch in trimmed) {
            when {
                ch in '\u30A1'..'\u30F6' -> sb.append((ch.code - 0x60).toChar())
                ch in '\uFF01'..'\uFF5E' -> sb.append((ch.code - 0xFEE0).toChar().lowercaseChar())
                ch in 'A'..'Z' -> sb.append(ch.lowercaseChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun parseTsv(inputStream: InputStream): List<UserDictWord> {
        val buffered = BufferedInputStream(inputStream)
        buffered.mark(4)
        val magic = ByteArray(4)
        val readMagic = buffered.read(magic)
        buffered.reset()

        val isZip = readMagic == 4 &&
            magic[0] == 0x50.toByte() && // 'P'
            magic[1] == 0x4B.toByte() && // 'K'
            magic[2] == 0x03.toByte() &&
            magic[3] == 0x04.toByte()

        if (isZip) {
            return parseGboardZip(buffered)
        }
        return parseTextLines(BufferedReader(InputStreamReader(buffered, Charsets.UTF_8)))
    }

    private fun parseGboardZip(inputStream: InputStream): List<UserDictWord> {
        val merged = mutableListOf<UserDictWord>()
        val seen = HashSet<String>()
        var totalBytesRead = 0L
        var entryCount = 0
        ZipInputStream(inputStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw IllegalArgumentException("ZIP内のファイル数が上限（${MAX_ZIP_ENTRIES}件）を超えています")
                }
                try {
                    if (entry.isDirectory) continue
                    val nameLower = entry.name.lowercase()
                    if (!nameLower.endsWith(".txt") && !nameLower.endsWith(".tsv")) continue
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        totalBytesRead += n
                        if (totalBytesRead > MAX_IMPORT_BYTES) {
                            throw IllegalArgumentException("辞書ファイルのサイズが大きすぎます（上限 16MB）")
                        }
                        out.write(buf, 0, n)
                    }
                    val entries = parseTextLines(
                        BufferedReader(InputStreamReader(out.toByteArray().inputStream(), Charsets.UTF_8))
                    )
                    for (item in entries) {
                        if (seen.add("${item.reading}\t${item.word}")) {
                            merged += item
                        }
                    }
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return merged
    }

    private fun parseTextLines(reader: BufferedReader): List<UserDictWord> {
        val result = mutableListOf<UserDictWord>()
        val seen = HashSet<String>()
        var isGboardFormat = false

        reader.useLines { lines ->
            lines.forEachIndexed { idx, rawLine ->
                var line = rawLine
                if (idx == 0 && line.startsWith("\uFEFF")) {
                    line = line.removePrefix("\uFEFF")
                }
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@forEachIndexed
                if (trimmed.startsWith("#")) {
                    if (trimmed.contains("Gboard Dictionary", ignoreCase = true)) {
                        isGboardFormat = true
                    }
                    return@forEachIndexed
                }

                val cols = line.split('\t')
                if (cols.size < 2) return@forEachIndexed

                val rawReading = cols[0].trim()
                val word = cols[1].trim()
                if (word.isEmpty()) return@forEachIndexed

                val col2 = cols.getOrNull(2)?.trim().orEmpty()
                val col3 = cols.getOrNull(3)?.trim().orEmpty()
                val col2IsLocale = col2.isNotEmpty() &&
                    col2 !in standardPosSet &&
                    LOCALE_TAG_REGEX.matches(col2)
                val gboardRow = isGboardFormat || col2IsLocale

                val normalizedReading = if (rawReading.isNotEmpty()) {
                    normalizeReading(rawReading)
                } else if (gboardRow) {
                    deriveFallbackReading(word)
                } else {
                    ""
                }
                if (normalizedReading.isEmpty()) return@forEachIndexed

                val pos: String
                val comment: String
                if (gboardRow) {
                    val candidatePos = col3.substringBefore(":").trim()
                    pos = if (candidatePos in standardPosSet) candidatePos else "名詞"
                    comment = if (candidatePos.isNotEmpty() && candidatePos !in standardPosSet) {
                        col3
                    } else if (col2IsLocale) {
                        ""
                    } else {
                        ""
                    }
                } else {
                    val rawPos = col2.substringBefore(":").trim()
                    pos = rawPos.ifEmpty { "名詞" }
                    comment = col3
                }

                val dedupKey = "$normalizedReading\t$word"
                if (seen.add(dedupKey)) {
                    result += UserDictWord(
                        reading = normalizedReading,
                        word = word,
                        pos = pos,
                        comment = comment
                    )
                }
            }
        }
        return result
    }

    /**
     * Derives a usable reading for shortcut-less Gboard entries when the word itself consists
     * of Kana or ASCII characters (e.g. `Kubernetes` -> `kubernetes`, `メアド` -> `めあど`).
     */
    private fun deriveFallbackReading(word: String): String {
        val candidate = normalizeReading(word)
        if (candidate.isEmpty()) return ""
        val valid = candidate.all { ch ->
            ch in '\u3041'..'\u3096' || ch == 'ー' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-'
        }
        return if (valid) candidate else ""
    }

    fun writeTsv(entries: List<UserDictWord>, outputStream: OutputStream) {
        OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
            writer.write("# Mini IME / Google Japanese Input / Gboard Compatible Dictionary TSV\n")
            for (entry in entries) {
                val safeReading = normalizeReading(sanitizeTsvField(entry.reading))
                val safeWord = sanitizeTsvField(entry.word)
                val safePos = sanitizeTsvField(entry.pos).ifBlank { "名詞" }
                val safeComment = sanitizeTsvField(entry.comment)
                if (safeReading.isEmpty() || safeWord.isEmpty()) continue
                if (safeComment.isNotEmpty()) {
                    writer.write("$safeReading\t$safeWord\t$safePos\t$safeComment\n")
                } else {
                    writer.write("$safeReading\t$safeWord\t$safePos\n")
                }
            }
        }
    }

    private fun sanitizeTsvField(raw: String): String =
        raw.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim()
}
