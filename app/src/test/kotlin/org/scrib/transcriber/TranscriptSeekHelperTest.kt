package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptSeekHelperTest {

    @Test
    fun seekTimestampResolvesExactWordTimestampAcrossMultipleSentences() {
        val sentence1Words = listOf(
            AcousticAligner.TimedWord("Hello", 1_000L, 1_400L),
            AcousticAligner.TimedWord("everyone.", 1_450L, 2_000L)
        )
        val sentence2Words = listOf(
            AcousticAligner.TimedWord("Today", 2_500L, 2_900L),
            AcousticAligner.TimedWord("we", 2_950L, 3_100L),
            AcousticAligner.TimedWord("discuss", 3_150L, 3_700L),
            AcousticAligner.TimedWord("solar.", 3_750L, 4_200L)
        )
        val block = TranscriptTurnBlock(
            segmentIndex = 0,
            startMs = 1_000L,
            speaker = "Host",
            text = "Hello everyone. Today we discuss solar.",
            sentences = listOf(
                TranscriptSentenceUnit(1_000L, 2_000L, "Hello everyone.", "Host", sentence1Words),
                TranscriptSentenceUnit(2_500L, 4_200L, "Today we discuss solar.", "Host", sentence2Words)
            )
        )

        // Offset 0 -> block/first word start
        assertEquals(1_000L, TranscriptSeekHelper.seekTimestampForOffset(block, 0))

        // Inside "everyone." (starts at index 6)
        assertEquals(1_450L, TranscriptSeekHelper.seekTimestampForOffset(block, 8))

        // Inside "discuss" in second sentence ("Hello everyone. Today we discuss solar.")
        val discussIdx = block.text.indexOf("discuss")
        assertEquals(3_150L, TranscriptSeekHelper.seekTimestampForOffset(block, discussIdx + 2))

        // Inside "solar." at end of block
        val solarIdx = block.text.indexOf("solar")
        assertEquals(3_750L, TranscriptSeekHelper.seekTimestampForOffset(block, solarIdx + 1))

        // Past end of string falls back gracefully to last matched word in final sentence
        assertEquals(3_750L, TranscriptSeekHelper.seekTimestampForOffset(block, block.text.length + 10))
    }

    @Test
    fun seekTimestampFallsBackToSentenceOrBlockStartWhenWordsAbsent() {
        val block = TranscriptTurnBlock(
            segmentIndex = 1,
            startMs = 10_000L,
            speaker = "Guest",
            text = "First sentence here. Second sentence follows.",
            sentences = listOf(
                TranscriptSentenceUnit(10_000L, 13_000L, "First sentence here.", "Guest"),
                TranscriptSentenceUnit(13_500L, 17_000L, "Second sentence follows.", "Guest")
            )
        )

        assertEquals(10_000L, TranscriptSeekHelper.seekTimestampForOffset(block, 4))
        val secondIdx = block.text.indexOf("Second")
        assertEquals(13_500L, TranscriptSeekHelper.seekTimestampForOffset(block, secondIdx + 3))

        val noSentencesBlock = TranscriptTurnBlock(
            segmentIndex = 2,
            startMs = 22_000L,
            speaker = "Guest",
            text = "Unstructured block text."
        )
        assertEquals(22_000L, TranscriptSeekHelper.seekTimestampForOffset(noSentencesBlock, 12))
    }

    @Test
    fun toTurnBlocksPreservesTimedWordsForTapToSeek() {
        val words = listOf(
            AcousticAligner.TimedWord("Breaking", 5_000L, 5_400L),
            AcousticAligner.TimedWord("news", 5_450L, 5_800L),
            AcousticAligner.TimedWord("tonight.", 5_850L, 6_300L)
        )
        val segments = listOf(
            TranscriptSegment(
                startMs = 5_000L,
                endMs = 6_300L,
                text = "Breaking news tonight.",
                speaker = "Anchor",
                words = words
            )
        )

        val blocks = segments.toTurnBlocks()
        assertEquals(1, blocks.size)
        val tonightIdx = blocks[0].text.indexOf("tonight")
        assertEquals(5_850L, TranscriptSeekHelper.seekTimestampForOffset(blocks[0], tonightIdx + 1))
    }
}
