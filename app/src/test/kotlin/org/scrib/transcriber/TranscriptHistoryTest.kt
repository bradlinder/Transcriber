package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
