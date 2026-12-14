package com.fit3nav.bridge

import java.text.Normalizer

/** Converts Vietnamese / Unicode text into clean printable ASCII for Fit3's Roboto fonts. */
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
}
