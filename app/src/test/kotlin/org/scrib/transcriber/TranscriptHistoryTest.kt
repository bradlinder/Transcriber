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
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
    }
}
