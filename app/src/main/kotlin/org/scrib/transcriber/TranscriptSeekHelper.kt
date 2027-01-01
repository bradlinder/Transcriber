package org.scrib.transcriber

/**
 * Pure timestamp lookup for tap-to-seek inside a rendered [TranscriptTurnBlock].
 * Strictly grounded in persisted neural [AcousticAligner.TimedWord] and sentence timestamps.
 */
internal object TranscriptSeekHelper {

    fun seekTimestampForOffset(block: TranscriptTurnBlock, charOffset: Int): Long {
        if (block.sentences.isEmpty() || charOffset <= 0) {
            return block.startMs.coerceAtLeast(0L)
        }
        var cursor = 0
        for (i in block.sentences.indices) {
            val sentence = block.sentences[i]
            val sentenceEnd = cursor + sentence.text.length
            if (charOffset <= sentenceEnd || i == block.sentences.lastIndex) {
                val localOffset = (charOffset - cursor).coerceIn(0, sentence.text.length)
                return seekTimestampInSentence(sentence, localOffset)
            }
            // Turn block text joins sentences with a single space.
            cursor = sentenceEnd + 1
        }
        return block.startMs.coerceAtLeast(0L)
    }

    internal fun seekTimestampInSentence(sentence: TranscriptSentenceUnit, localOffset: Int): Long {
        val fallback = sentence.startMs.coerceAtLeast(0L)
        if (sentence.words.isEmpty() || localOffset <= 0) {
            return fallback
        }
        val text = sentence.text
        var searchPos = 0
        var bestTimestamp = fallback
        var matchedAny = false

        for (timedWord in sentence.words) {
            val token = timedWord.word.trim()
            if (token.isEmpty()) continue
            val idx = text.indexOf(token, startIndex = searchPos, ignoreCase = true)
            if (idx < 0) continue
            val wordStartMs = timedWord.startMs.coerceAtLeast(0L)
            val tokenEnd = idx + token.length

            if (localOffset < idx) {
                return if (matchedAny) bestTimestamp else wordStartMs
            }
            bestTimestamp = wordStartMs
            matchedAny = true
            if (localOffset <= tokenEnd) {
                return wordStartMs
            }
            searchPos = tokenEnd
        }
        return bestTimestamp
    }
}
