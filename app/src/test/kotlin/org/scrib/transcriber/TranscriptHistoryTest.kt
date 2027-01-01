package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TranscriptHistoryTest {

    @Test
    fun atomicWriteReplacesContentWithoutLeavingTempFiles() {
        val tempDir = Files.createTempDirectory("transcript_history_atomic").toFile()
        try {
            val target = File(tempDir, "entry-1.json")
            TranscriptHistory.writeFileAtomically(target, "{\"v\":1}")
            assertEquals("{\"v\":1}", target.readText())

            TranscriptHistory.writeFileAtomically(target, "{\"v\":2,\"text\":\"updated\"}")
            assertEquals("{\"v\":2,\"text\":\"updated\"}", target.readText())

            val leftoverTemps = tempDir.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
            assertEquals(0, leftoverTemps.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun listHistoryFilesIgnoresTempFilesAndDirectories() {
        val tempDir = Files.createTempDirectory("transcript_history_list").toFile()
        try {
            val validA = TranscriptHistory.fileInDir(tempDir, "older-1")
            val validB = TranscriptHistory.fileInDir(tempDir, "newer-2")
            TranscriptHistory.writeFileAtomically(validA, "{\"id\":\"older-1\"}")
            TranscriptHistory.writeFileAtomically(validB, "{\"id\":\"newer-2\"}")

            // Simulate a crashed mid-write temp file and a nested folder
            File(tempDir, "crashed.json.12345.tmp").writeText("{\"id\":\"crashed\",\"text\":\"partial")
            File(tempDir, "subdir.json").mkdirs()

            val listed = TranscriptHistory.listHistoryFiles(tempDir).map { it.name }.toSet()
            assertEquals(setOf("older-1.json", "newer-2.json"), listed)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fileInDirConfinesUnsafeIdsInsideHistoryDirectory() {
        val tempDir = Files.createTempDirectory("transcript_history_confinement").toFile()
        try {
            val resolved = TranscriptHistory.fileInDir(tempDir, "../../outside/secret")
            assertEquals(tempDir.canonicalFile, resolved.parentFile.canonicalFile)
            assertFalse(resolved.name.contains('/'))
            assertTrue(resolved.name.endsWith(".json"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun reconcileReusesUnchangedEntriesAndRebuildsOnlyChangedOrNew() {
        val tempDir = Files.createTempDirectory("transcript_history_reconcile").toFile()
        try {
            val fileA = File(tempDir, "a.json").apply { writeText("aaa") }
            val fileB = File(tempDir, "b.json").apply { writeText("bbb") }
            val cachedA = TranscriptHistory.Summary(
                id = "a",
                savedAtMs = 100L,
                fileName = "Alpha",
                modelName = "base",
                preview = "Alpha preview",
                speakerCount = 2,
                fileLastModified = fileA.lastModified(),
                fileSize = fileA.length()
            )
            val cachedB = TranscriptHistory.Summary(
                id = "b",
                savedAtMs = 200L,
                fileName = "Beta",
                modelName = "base",
                preview = "Old beta",
                speakerCount = 1,
                fileLastModified = fileB.lastModified(),
                fileSize = fileB.length() + 10 // stale size forces rebuild
            )
            val deleted = TranscriptHistory.Summary(
                id = "deleted",
                savedAtMs = 50L,
                fileName = "Gone",
                modelName = null,
                preview = "Removed",
                speakerCount = 0
            )
            val fileC = File(tempDir, "c.json").apply { writeText("ccc") }

            val readIds = mutableListOf<String>()
            val result = TranscriptHistoryIndex.reconcile(
                existing = mapOf("a" to cachedA, "b" to cachedB, "deleted" to deleted),
                files = listOf(fileA, fileB, fileC),
                idForFile = { it.nameWithoutExtension },
                reader = { file ->
                    readIds.add(file.nameWithoutExtension)
                    TranscriptHistory.Summary(
                        id = file.nameWithoutExtension,
                        savedAtMs = if (file.nameWithoutExtension == "c") 300L else 250L,
                        fileName = file.nameWithoutExtension.uppercase(),
                        modelName = "base",
                        preview = "Rebuilt ${file.nameWithoutExtension}",
                        speakerCount = 1,
                        fileLastModified = file.lastModified(),
                        fileSize = file.length()
                    )
                }
            )

            assertTrue(result.changed)
            assertEquals(setOf("b", "c"), readIds.toSet())
            assertEquals(listOf("c", "b", "a"), result.summaries.map { it.id })

            // Second reconcile with unchanged cache must not call reader at all
            val readIdsSecond = mutableListOf<String>()
            val second = TranscriptHistoryIndex.reconcile(
                existing = result.summaries.associateBy { it.id },
                files = listOf(fileA, fileB, fileC),
                idForFile = { it.nameWithoutExtension },
                reader = { file ->
                    readIdsSecond.add(file.nameWithoutExtension)
                    null
                }
            )
            assertFalse(second.changed)
            assertTrue(readIdsSecond.isEmpty())
            assertEquals(listOf("c", "b", "a"), second.summaries.map { it.id })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun searchSummariesSkipsDiskReadForTitleAndPreviewMatches() {
        val s1 = TranscriptHistory.Summary("1", 300L, "Budget Meeting", null, "Quarterly numbers reviewed", 2)
        val s2 = TranscriptHistory.Summary("2", 200L, "Field Interview", null, "We talked about weather today", 2)
        val s3 = TranscriptHistory.Summary("3", 100L, "Notes", null, "Opening remarks only", 1)

        val diskReads = mutableListOf<String>()
        val bodies = mapOf(
            "1" to "Quarterly numbers reviewed in detail.",
            "2" to "We talked about weather today and then discussed solar energy storage options for rural homes.",
            "3" to "Nothing related here."
        )

        // Blank query returns all summaries without disk reads
        val blankMatches = TranscriptHistoryIndex.searchSummaries(listOf(s1, s2, s3), "   ") { id ->
            diskReads.add(id)
            bodies[id]
        }
        assertEquals(3, blankMatches.size)
        assertTrue(diskReads.isEmpty())

        // Title match skips disk read
        val titleMatches = TranscriptHistoryIndex.searchSummaries(listOf(s1, s2, s3), "budget") { id ->
            diskReads.add(id)
            bodies[id]
        }
        assertEquals(listOf("1"), titleMatches.map { it.summary.id })
        assertNull(titleMatches.first().snippet)
        assertFalse("1" in diskReads)

        // Body match reads disk only for non-preview/non-title matches and returns snippet
        diskReads.clear()
        val bodyMatches = TranscriptHistoryIndex.searchSummaries(listOf(s1, s2, s3), "solar energy") { id ->
            diskReads.add(id)
            bodies[id]
        }
        assertEquals(listOf("2"), bodyMatches.map { it.summary.id })
        assertTrue(bodyMatches.first().snippet!!.contains("solar energy", ignoreCase = true))
        assertEquals(setOf("1", "2", "3"), diskReads.toSet())
    }

    @Test
    fun extractSnippetCentersMatchAndAddsEllipsis() {
        val longText = "A".repeat(120) + " needle target " + "B".repeat(120)
        val snippet = TranscriptHistoryIndex.extractSnippet(longText, "needle target", maxChars = 60)
        assertTrue(snippet != null)
        assertTrue(snippet!!.contains("needle target"))
        assertTrue(snippet.startsWith("\u2026"))
        assertTrue(snippet.endsWith("\u2026"))
    }

    @Test
    fun createEntryReusesExistingOrTranscriptHistoryIdAndBuildsSummary() {
        val segments = listOf(
            TranscriptSegment(0L, 1500L, "Welcome back everyone.", speaker = "Host"),
            TranscriptSegment(1600L, 3200L, "Thanks for having me.", speaker = "Guest"),
            TranscriptSegment(3300L, 4800L, "Let's dive right in.", speaker = "Host")
        )
        val ui = TranscribeUi(
            fileName = "Morning Brief.mp3",
            text = "Host: Welcome back everyone.\n\nGuest: Thanks for having me.",
            running = false,
            error = null,
            modelName = "ggml-base-q5_1.bin",
            segments = segments,
            colorizeSpeakerLabels = true,
            historyId = "existing-42"
        )

        val fromUiId = TranscriptHistory.createEntry(ui, savedAtMs = 1000L)
        assertEquals("existing-42", fromUiId.id)
        assertEquals(1000L, fromUiId.savedAtMs)
        assertEquals("Morning Brief.mp3", fromUiId.fileName)
        assertEquals(true, fromUiId.colorizeSpeakerLabels)

        val overrideId = TranscriptHistory.createEntry(ui, existingId = "explicit-99", savedAtMs = 2000L)
        assertEquals("explicit-99", overrideId.id)

        val summary = TranscriptHistory.summaryOf(fromUiId, fileLastModified = 555L, fileSize = 1234L)
        assertEquals("existing-42", summary.id)
        assertEquals(2, summary.speakerCount)
        assertEquals(555L, summary.fileLastModified)
        assertEquals(1234L, summary.fileSize)
        assertTrue(summary.preview.contains("Welcome back everyone."))
    }

    @Test
    fun inMemorySummaryHelpersUpsertRenameUpdateAndRemoveDeterministically() {
        val older = TranscriptHistory.Summary("id-1", 100L, "Old Clip", "base", "First preview", 1, false)
        val newer = TranscriptHistory.Summary("id-2", 200L, "New Clip", "base", "Second preview", 2, true)

        // Upsert orders newest-first and deduplicates by ID
        val initial = TranscriptHistory.upsertSummaryInList(listOf(older), newer)
        assertEquals(listOf("id-2", "id-1"), initial.map { it.id })

        val updatedOlder = older.copy(fileName = "Old Clip Edited", preview = "Updated preview")
        val deduped = TranscriptHistory.upsertSummaryInList(initial, updatedOlder)
        assertEquals(2, deduped.size)
        assertEquals("Old Clip Edited", deduped.first { it.id == "id-1" }.fileName)

        // Rename trims whitespace and ignores blank names
        val renamed = TranscriptHistory.renameSummaryInList(deduped, "id-2", "  Morning Show  ")
        assertEquals("Morning Show", renamed.first { it.id == "id-2" }.fileName)
        val blankIgnored = TranscriptHistory.renameSummaryInList(renamed, "id-2", "   ")
        assertEquals("Morning Show", blankIgnored.first { it.id == "id-2" }.fileName)

        // Updating segments refreshes preview and speaker count in memory
        val editedSegments = listOf(
            TranscriptSegment(0L, 1000L, "Opening remarks.", speaker = "Anchor"),
            TranscriptSegment(1100L, 2000L, "Field report.", speaker = "Reporter"),
            TranscriptSegment(2100L, 3000L, "Studio response.", speaker = "Panelist")
        )
        val updatedSegmentsList = TranscriptHistory.updateSummarySegmentsInList(blankIgnored, "id-1", editedSegments)
        val id1Summary = updatedSegmentsList.first { it.id == "id-1" }
        assertEquals(3, id1Summary.speakerCount)
        assertTrue(id1Summary.preview.contains("Opening remarks."))

        // Colorize update affects only target summary
        val colorized = TranscriptHistory.updateSummaryColorizeInList(updatedSegmentsList, "id-1", true)
        assertEquals(true, colorized.first { it.id == "id-1" }.colorizeSpeakerLabels)
        assertEquals(true, colorized.first { it.id == "id-2" }.colorizeSpeakerLabels)

        // Remove drops matching IDs
        val afterDelete = TranscriptHistory.removeSummariesFromList(colorized, setOf("id-2"))
        assertEquals(listOf("id-1"), afterDelete.map { it.id })
    }

    @Test
    fun historyEntryPreservesOptionalSourceUriAndNullDefault() {
        val ui = TranscribeUi(
            fileName = "Interview.m4a",
            text = "Hello world.",
            running = false,
            error = null,
            segments = listOf(TranscriptSegment(0L, 1200L, "Hello world.", speaker = "Host")),
            historyId = "entry-audio-1"
        )
        val created = TranscriptHistory.createEntry(ui, savedAtMs = 5000L)
        assertNull(created.sourceUri)

        val linked = created.copy(sourceUri = "content://com.android.externalstorage.documents/document/primary%3ARecordings%2FInterview.m4a")
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3ARecordings%2FInterview.m4a",
            linked.sourceUri
        )
    }
}
