package com.fit3nav.bridge

import java.text.Normalizer

/**
 * Text sanitization helpers:
 *   - clean(): ASCII transliteration for distance labels (FT_DIST) and keyword matching.
 *   - cleanUtf8(): NFC-normalized Vietnamese UTF-8 safely truncated on codepoint boundaries for Fit3 FONT_VI.
 */
object VietnameseAscii {
    private val COMBINING = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val MULTI_SPACE = Regex("\\s+")

    fun clean(input: String, maxLen: Int): String {
        if (input.isEmpty()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        val noDiacritics = COMBINING.replace(decomposed, "")
            .replace('đ', 'd').replace('Đ', 'D')
            .replace('·', '-').replace('•', '-').replace('–', '-').replace('—', '-')
            .replace('|', '/')
        val sb = StringBuilder(noDiacritics.length)
        for (ch in noDiacritics) {
            sb.append(if (ch.code in 32..126) ch else ' ')
        }
        val collapsed = MULTI_SPACE.replace(sb.toString(), " ").trim()
        return if (collapsed.length <= maxLen) collapsed else collapsed.substring(0, maxLen).trimEnd()
    }

    fun cleanUtf8(input: String, maxBytes: Int): String {
        if (input.isEmpty() || maxBytes <= 0) return ""
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
            .replace('·', '-').replace('•', '-').replace('–', '-').replace('—', '-')
            .replace('|', '/')
        val sb = StringBuilder(nfc.length)
        for (ch in nfc) {
            if (ch.code >= 32 && ch.code != 127) sb.append(ch)
            else sb.append(' ')
        }
        val collapsed = MULTI_SPACE.replace(sb.toString(), " ").trim()
        if (collapsed.toByteArray(Charsets.UTF_8).size <= maxBytes) return collapsed

        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < collapsed.length) {
            val cp = collapsed.codePointAt(i)
            val charCount = Character.charCount(cp)
            val sub = collapsed.substring(i, i + charCount)
            val bLen = sub.toByteArray(Charsets.UTF_8).size
            if (used + bLen > maxBytes) break
            out.append(sub)
            used += bLen
            i += charCount
        }
        return out.toString().trimEnd()
    }
}
