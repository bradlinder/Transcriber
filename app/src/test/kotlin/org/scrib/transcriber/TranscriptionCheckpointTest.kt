package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TranscriptionCheckpointTest {

    @Test
    fun jobIdForIsDeterministicAndSensitiveToAllInputs() {
        val base = TranscriptionCheckpoint.jobIdFor("content://a|clip.m4a", "base-q5_1.bin", 160_000, 4)
        val same = TranscriptionCheckpoint.jobIdFor("content://a|clip.m4a", "base-q5_1.bin", 160_000, 4)
        assertEquals(base, same)
        assertNotEquals(base, TranscriptionCheckpoint.jobIdFor("content://b|clip.m4a", "base-q5_1.bin", 160_000, 4))
        assertNotEquals(base, TranscriptionCheckpoint.jobIdFor("content://a|clip.m4a", "small-q5_1.bin", 160_000, 4))
        assertNotEquals(base, TranscriptionCheckpoint.jobIdFor("content://a|clip.m4a", "base-q5_1.bin", 160_001, 4))
        assertNotEquals(base, TranscriptionCheckpoint.jobIdFor("content://a|clip.m4a", "base-q5_1.bin", 160_000, 5))
    }

    @Test
    fun matchesValidatesMetadataAndPartialWindowProgress() {
        val jobId = TranscriptionCheckpoint.jobIdFor("src", "model", 480_000, 6)
        val valid = TranscriptionCheckpoint.CheckpointState(
            jobId = jobId,
            sourceKey = "src",
            modelKey = "model",
            sampleCount = 480_000,
            totalWindows = 6,
            completedWindows = 3
        )
        assertTrue(TranscriptionCheckpoint.matches(valid, "src", "model", 480_000, 6))
        assertFalse(TranscriptionCheckpoint.matches(valid, "other", "model", 480_000, 6))
        assertFalse(TranscriptionCheckpoint.matches(valid, "src", "other-model", 480_000, 6))
        assertFalse(TranscriptionCheckpoint.matches(valid, "src", "model", 480_001, 6))
        assertFalse(TranscriptionCheckpoint.matches(valid, "src", "model", 480_000, 7))
        assertFalse(TranscriptionCheckpoint.matches(valid.copy(completedWindows = 0), "src", "model", 480_000, 6))
        assertFalse(TranscriptionCheckpoint.matches(valid.copy(completedWindows = 6), "src", "model", 480_000, 6))
    }

    @Test
    fun pruneDirectoryDeletesOnlyStaleCheckpointFiles() {
        val dir = Files.createTempDirectory("checkpoints_prune").toFile()
        try {
            val now = 100_000_000L
            val maxAge = 10_000L
            val staleJson = File(dir, "old.json").apply { writeText("{}"); setLastModified(now - 20_000L) }
            val staleTmp = File(dir, "old.json.tmp").apply { writeText("{"); setLastModified(now - 15_000L) }
            val freshJson = File(dir, "fresh.json").apply { writeText("{}"); setLastModified(now - 2_000L) }

            val deleted = TranscriptionCheckpoint.pruneDirectory(dir, nowMs = now, maxAgeMs = maxAge)
            assertEquals(2, deleted)
            assertFalse(staleJson.exists())
            assertFalse(staleTmp.exists())
            assertTrue(freshJson.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun normalizeStatusForRestoreResetsProcessingToQueuedOnly() {
        assertEquals(
            Triple(BatchItemStatus.COMPLETED, 100, null),
            BatchQueueStore.normalizeStatusForRestore(BatchItemStatus.COMPLETED, 100, null)
        )
        assertEquals(
            Triple(BatchItemStatus.QUEUED, 0, null),
            BatchQueueStore.normalizeStatusForRestore(BatchItemStatus.PROCESSING, 45, "interrupted")
        )
        assertEquals(
            Triple(BatchItemStatus.FAILED, 20, "boom"),
            BatchQueueStore.normalizeStatusForRestore(BatchItemStatus.FAILED, 20, "boom")
        )
        assertEquals(
            Triple(BatchItemStatus.QUEUED, 0, null),
            BatchQueueStore.normalizeStatusForRestore(BatchItemStatus.QUEUED, 0, null)
        )
    }
}
