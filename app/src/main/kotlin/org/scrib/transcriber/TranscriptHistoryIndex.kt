package org.scrib.transcriber

import java.io.File

internal object TranscriptHistoryIndex {

    data class ReconcileResult(
        val summaries: List<TranscriptHistory.Summary>,
        val changed: Boolean
    )

    fun reconcile(
        existing: Map<String, TranscriptHistory.Summary>,
        files: List<File>,
        idForFile: (File) -> String,
        reader: (File) -> TranscriptHistory.Summary?
    ): ReconcileResult {
        val seenIds = HashSet<String>(files.size)
        val result = ArrayList<TranscriptHistory.Summary>(files.size)
        var changed = false

        for (file in files) {
            val fileId = idForFile(file)
            val cached = existing[fileId]
            val lastMod = file.lastModified()
            val size = file.length()
            if (cached != null && cached.fileLastModified == lastMod && cached.fileSize == size) {
                seenIds.add(cached.id)
                result.add(cached)
            } else {
                changed = true
                val rebuilt = reader(file)
                if (rebuilt != null) {
                    seenIds.add(rebuilt.id)
                    result.add(rebuilt)
                }
            }
        }

        if (existing.keys.any { it !in seenIds }) {
            changed = true
        }

        result.sortByDescending { it.savedAtMs }
        return ReconcileResult(summaries = result, changed = changed)
    }

    fun extractSnippet(text: String, query: String, maxChars: Int = 160): String? {
        val q = query.trim()
        if (q.isEmpty() || text.isEmpty()) return null

        val normalized = text.replace(WHITESPACE_REGEX, " ").trim()
        val matchIdx = normalized.indexOf(q, ignoreCase = true)
        if (matchIdx < 0) return null

        if (normalized.length <= maxChars) return normalized

        val halfWindow = ((maxChars - q.length).coerceAtLeast(0)) / 2
        var start = (matchIdx - halfWindow).coerceAtLeast(0)
        var end = (start + maxChars).coerceAtMost(normalized.length)
        if (end - start < maxChars && start > 0) {
            start = (end - maxChars).coerceAtLeast(0)
        }

        val prefix = if (start > 0) "\u2026" else ""
        val suffix = if (end < normalized.length) "\u2026" else ""
        return prefix + normalized.substring(start, end).trim() + suffix
    }

    fun searchSummaries(
        summaries: List<TranscriptHistory.Summary>,
        query: String,
        textReader: (String) -> String?
    ): List<TranscriptHistory.SearchMatch> {
        val q = query.trim()
        if (q.isEmpty()) {
            return summaries.map { TranscriptHistory.SearchMatch(it, null) }
        }

        val matches = ArrayList<TranscriptHistory.SearchMatch>()
        for (summary in summaries) {
            val previewSnippet = extractSnippet(summary.preview, q)
            if (previewSnippet != null) {
                matches.add(TranscriptHistory.SearchMatch(summary, previewSnippet))
                continue
            }
            if (summary.fileName.contains(q, ignoreCase = true)) {
                matches.add(TranscriptHistory.SearchMatch(summary, null))
                continue
            }
            val fullText = textReader(summary.id) ?: continue
            val bodySnippet = extractSnippet(fullText, q)
            if (bodySnippet != null) {
                matches.add(TranscriptHistory.SearchMatch(summary, bodySnippet))
            }
        }
        return matches
    }

    private val WHITESPACE_REGEX = Regex("""\s+""")
}
