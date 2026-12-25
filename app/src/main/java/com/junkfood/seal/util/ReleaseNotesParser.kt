package com.junkfood.seal.util

import java.net.URI
import java.text.DateFormat
import java.util.GregorianCalendar
import java.util.Locale

sealed interface ReleaseNoteBlock {
    data class Heading(val level: Int, val spans: List<ReleaseNoteSpan>) : ReleaseNoteBlock

    data class BulletItem(val spans: List<ReleaseNoteSpan>, val indentLevel: Int = 0) :
        ReleaseNoteBlock

    data class Paragraph(val spans: List<ReleaseNoteSpan>) : ReleaseNoteBlock

    data object Divider : ReleaseNoteBlock
}

sealed interface ReleaseNoteSpan {
    data class Text(val text: String) : ReleaseNoteSpan

    data class Bold(val text: String) : ReleaseNoteSpan

    data class Italic(val text: String) : ReleaseNoteSpan

    data class Code(val text: String) : ReleaseNoteSpan

    data class Link(val label: String, val url: String) : ReleaseNoteSpan
}

object ReleaseNotesParser {
    private val COMMENT_REGEX = Regex("""<!--.*?-->""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+?)\s*$""")
    private val DIVIDER_REGEX = Regex("""^(?:\*{3,}|-{3,}|_{3,})$""")
    private val BULLET_REGEX = Regex("""^(\s*)(?:[-*•]|\d+[.)])\s+(.+)$""")
    private val VERSION_TOKEN_REGEX = Regex("""v?\d+\.\d+\.\d+(?:[-+][\w.]+)?""", RegexOption.IGNORE_CASE)
    private val ISO_DATE_REGEX = Regex("""^(\d{4})-(\d{2})-(\d{2})""")
    private val LINK_REGEX = Regex("""\[([^\]]+)]\(([^)\s]+)\)""")

    fun parse(markdown: String, dialogTitle: String = ""): List<ReleaseNoteBlock> {
        val cleaned =
            markdown
                .replace(COMMENT_REGEX, "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
        if (cleaned.isBlank()) return emptyList()

        val rawLines = cleaned.lines().dropWhile { it.isBlank() }
        if (rawLines.isEmpty()) return emptyList()

        val lines =
            if (isRedundantTopHeading(rawLines.first(), dialogTitle)) {
                rawLines.drop(1).dropWhile { it.isBlank() }
            } else {
                rawLines
            }

        val blocks = mutableListOf<ReleaseNoteBlock>()
        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            if (DIVIDER_REGEX.matches(trimmed)) {
                blocks.add(ReleaseNoteBlock.Divider)
                i++
                continue
            }

            HEADING_REGEX.matchEntire(trimmed)?.let { match ->
                val level = match.groupValues[1].length.coerceIn(1, 6)
                val content = match.groupValues[2].trim().trimEnd('#').trim()
                if (content.isNotEmpty()) {
                    blocks.add(
                        ReleaseNoteBlock.Heading(
                            level = level,
                            spans = parseInlineSpans(content),
                        )
                    )
                }
                i++
                continue
            }

            BULLET_REGEX.matchEntire(rawLine)?.let { match ->
                val indentLevel = if (match.groupValues[1].length >= 2) 1 else 0
                val buffer = StringBuilder(match.groupValues[2].trim())
                i++
                while (i < lines.size) {
                    val nextRaw = lines[i]
                    val nextTrimmed = nextRaw.trim()
                    if (
                        nextTrimmed.isEmpty() ||
                            DIVIDER_REGEX.matches(nextTrimmed) ||
                            HEADING_REGEX.matches(nextTrimmed) ||
                            BULLET_REGEX.matches(nextRaw)
                    ) {
                        break
                    }
                    buffer.append(' ').append(nextTrimmed)
                    i++
                }
                blocks.add(
                    ReleaseNoteBlock.BulletItem(
                        spans = parseInlineSpans(buffer.toString()),
                        indentLevel = indentLevel,
                    )
                )
                continue
            }

            val paragraphBuffer = StringBuilder(trimmed)
            i++
            while (i < lines.size) {
                val nextRaw = lines[i]
                val nextTrimmed = nextRaw.trim()
                if (
                    nextTrimmed.isEmpty() ||
                        DIVIDER_REGEX.matches(nextTrimmed) ||
                        HEADING_REGEX.matches(nextTrimmed) ||
                        BULLET_REGEX.matches(nextRaw)
                ) {
                    break
                }
                paragraphBuffer.append(' ').append(nextTrimmed)
                i++
            }
            blocks.add(
                ReleaseNoteBlock.Paragraph(
                    spans = parseInlineSpans(paragraphBuffer.toString())
                )
            )
        }
        return blocks
    }

    private fun isRedundantTopHeading(line: String, dialogTitle: String): Boolean {
        val match = HEADING_REGEX.matchEntire(line.trim()) ?: return false
        val headingText = match.groupValues[2].trim()
        if (headingText.contains("what's new", ignoreCase = true)) return true

        val normTitle = dialogTitle.trim()
        if (normTitle.isEmpty()) return false
        if (headingText.equals(normTitle, ignoreCase = true)) return true
        if (
            headingText.contains(normTitle, ignoreCase = true) ||
                normTitle.contains(headingText, ignoreCase = true)
        ) {
            return true
        }
        val titleVersion = VERSION_TOKEN_REGEX.find(normTitle)?.value
        val headingVersion = VERSION_TOKEN_REGEX.find(headingText)?.value
        return titleVersion != null &&
            headingVersion != null &&
            titleVersion.removePrefix("v").equals(headingVersion.removePrefix("v"), ignoreCase = true)
    }

    internal fun parseInlineSpans(raw: String): List<ReleaseNoteSpan> {
        if (raw.isEmpty()) return emptyList()
        val spans = mutableListOf<ReleaseNoteSpan>()
        val textBuffer = StringBuilder()

        fun flushText() {
            if (textBuffer.isNotEmpty()) {
                spans.add(ReleaseNoteSpan.Text(textBuffer.toString()))
                textBuffer.setLength(0)
            }
        }

        var i = 0
        while (i < raw.length) {
            when {
                raw[i] == '`' -> {
                    val close = raw.indexOf('`', i + 1)
                    if (close > i + 1) {
                        flushText()
                        spans.add(ReleaseNoteSpan.Code(raw.substring(i + 1, close)))
                        i = close + 1
                    } else {
                        textBuffer.append(raw[i])
                        i++
                    }
                }

                raw[i] == '[' -> {
                    val linkMatch = LINK_REGEX.matchAt(raw, i)
                    if (linkMatch != null) {
                        flushText()
                        val label = linkMatch.groupValues[1].replace("`", "")
                        val url = linkMatch.groupValues[2].trim()
                        if (isSafeHttpUrl(url)) {
                            spans.add(ReleaseNoteSpan.Link(label = label, url = url))
                        } else {
                            spans.add(ReleaseNoteSpan.Text(label))
                        }
                        i = linkMatch.range.last + 1
                    } else {
                        textBuffer.append(raw[i])
                        i++
                    }
                }

                raw.startsWith("**", i) || raw.startsWith("__", i) -> {
                    val delim = raw.substring(i, i + 2)
                    val close = raw.indexOf(delim, i + 2)
                    if (close > i + 2) {
                        flushText()
                        val inner = raw.substring(i + 2, close)
                        appendFormattedBold(inner, spans)
                        i = close + 2
                    } else {
                        textBuffer.append(raw[i])
                        i++
                    }
                }

                raw[i] == '*' -> {
                    val close = findClosingSingleAsterisk(raw, i + 1)
                    if (close > i + 1) {
                        flushText()
                        spans.add(ReleaseNoteSpan.Italic(raw.substring(i + 1, close)))
                        i = close + 1
                    } else {
                        textBuffer.append(raw[i])
                        i++
                    }
                }

                else -> {
                    textBuffer.append(raw[i])
                    i++
                }
            }
        }
        flushText()
        return spans
    }

    private fun findClosingSingleAsterisk(raw: String, start: Int): Int {
        var idx = start
        while (idx < raw.length) {
            if (raw[idx] == '*') {
                val isDouble = idx + 1 < raw.length && raw[idx + 1] == '*'
                val prevWasDouble = idx > 0 && raw[idx - 1] == '*'
                if (!isDouble && !prevWasDouble) {
                    val inner = raw.substring(start, idx)
                    if (inner.isNotBlank() && !inner.startsWith(' ') && !inner.endsWith(' ')) {
                        return idx
                    }
                }
            }
            idx++
        }
        return -1
    }

    private fun appendFormattedBold(inner: String, out: MutableList<ReleaseNoteSpan>) {
        if ('`' !in inner && '[' !in inner) {
            out.add(ReleaseNoteSpan.Bold(inner))
            return
        }
        val buf = StringBuilder()
        fun flushBold() {
            if (buf.isNotEmpty()) {
                out.add(ReleaseNoteSpan.Bold(buf.toString()))
                buf.setLength(0)
            }
        }
        var j = 0
        while (j < inner.length) {
            if (inner[j] == '`') {
                val close = inner.indexOf('`', j + 1)
                if (close > j + 1) {
                    flushBold()
                    out.add(ReleaseNoteSpan.Code(inner.substring(j + 1, close)))
                    j = close + 1
                    continue
                }
            }
            if (inner[j] == '[') {
                val linkMatch = LINK_REGEX.matchAt(inner, j)
                if (linkMatch != null) {
                    flushBold()
                    val label = linkMatch.groupValues[1].replace("`", "")
                    val url = linkMatch.groupValues[2].trim()
                    if (isSafeHttpUrl(url)) {
                        out.add(ReleaseNoteSpan.Link(label = label, url = url))
                    } else {
                        out.add(ReleaseNoteSpan.Bold(label))
                    }
                    j = linkMatch.range.last + 1
                    continue
                }
            }
            buf.append(inner[j])
            j++
        }
        flushBold()
    }

    internal fun isSafeHttpUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    fun formatReleaseDate(isoTimestamp: String?): String? {
        val match = isoTimestamp?.trim()?.let { ISO_DATE_REGEX.find(it) } ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        return runCatching {
            val cal =
                GregorianCalendar(year, month - 1, day).apply { isLenient = false }
            val date = cal.time
            DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(date)
        }.getOrNull()
    }

    fun formatApkSize(bytes: Long?): String? {
        if (bytes == null || bytes <= 0L) return null
        val oneMb = 1024.0 * 1024.0
        return if (bytes < 1024L * 1024L) {
            val kb = (bytes / 1024.0).coerceAtLeast(1.0)
            String.format(Locale.US, "%.0f KB", kb)
        } else {
            String.format(Locale.US, "%.1f MB", bytes / oneMb)
        }
    }

    fun formatVersionTransition(currentVersionName: String?, targetTagName: String?): String? {
        val current =
            currentVersionName?.trim()?.removePrefix("v")?.removePrefix("V")?.takeIf {
                it.isNotEmpty()
            } ?: return null
        val target =
            targetTagName?.trim()?.removePrefix("v")?.removePrefix("V")?.takeIf {
                it.isNotEmpty()
            } ?: return null
        if (current.equals(target, ignoreCase = true)) return null
        return "v$current \u2192 v$target"
    }

    fun splitHeaderTitleAndBadge(title: String, versionTag: String?): Pair<String, String?> {
        val cleanTitle = title.trim()
        val tag = versionTag?.trim()?.takeIf { it.isNotEmpty() } ?: return cleanTitle to null
        val bareTag = tag.removePrefix("v").removePrefix("V")
        val normalizedTag = "v$bareTag"
        if (cleanTitle.equals(tag, ignoreCase = true) || cleanTitle.equals(bareTag, ignoreCase = true)) {
            return normalizedTag to null
        }
        val stripped =
            cleanTitle
                .replace(Regex("""(?i)\s+v?${Regex.escape(bareTag)}\b"""), "")
                .trim()
                .takeIf { it.isNotEmpty() }
        return (stripped ?: cleanTitle) to normalizedTag
    }
}
