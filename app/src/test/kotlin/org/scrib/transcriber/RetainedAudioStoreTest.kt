package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RetainedAudioStoreTest {

    @Test
    fun pruneDirectoryDeletesOldestFilesWhenExceedingMaxFiles() {
        val dir = Files.createTempDirectory("retained_audio_count").toFile()
        try {
            val f1 = File(dir, "1.m4a").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
            val f2 = File(dir, "2.m4a").apply { writeBytes(ByteArray(100)); setLastModified(2_000L) }
            val f3 = File(dir, "3.m4a").apply { writeBytes(ByteArray(100)); setLastModified(3_000L) }
            val f4 = File(dir, "4.m4a").apply { writeBytes(ByteArray(100)); setLastModified(4_000L) }

            val deleted = RetainedAudioStore.pruneDirectory(dir, maxFiles = 2, maxTotalBytes = 10_000L)
            assertEquals(2, deleted)
            assertFalse(f1.exists())
            assertFalse(f2.exists())
            assertTrue(f3.exists())
            assertTrue(f4.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pruneDirectoryDeletesOldestFilesWhenExceedingMaxBytes() {
        val dir = Files.createTempDirectory("retained_audio_bytes").toFile()
        try {
            val f1 = File(dir, "1.wav").apply { writeBytes(ByteArray(500)); setLastModified(1_000L) }
            val f2 = File(dir, "2.wav").apply { writeBytes(ByteArray(500)); setLastModified(2_000L) }
            val f3 = File(dir, "3.wav").apply { writeBytes(ByteArray(500)); setLastModified(3_000L) }

            val deleted = RetainedAudioStore.pruneDirectory(dir, maxFiles = 10, maxTotalBytes = 900L)
            assertEquals(2, deleted)
            assertFalse(f1.exists())
            assertFalse(f2.exists())
            assertTrue(f3.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pruneDirectoryNeverDeletesProtectedFiles() {
        val dir = Files.createTempDirectory("retained_audio_protected").toFile()
        try {
            val f1 = File(dir, "keep.m4a").apply { writeBytes(ByteArray(500)); setLastModified(1_000L) }
            val f2 = File(dir, "drop.m4a").apply { writeBytes(ByteArray(500)); setLastModified(2_000L) }

            val deleted = RetainedAudioStore.pruneDirectory(
                directory = dir,
                maxFiles = 1,
                maxTotalBytes = 10_000L,
                protectedPaths = setOf(f1.absolutePath)
            )
            assertEquals(1, deleted)
            assertTrue(f1.exists())
            assertFalse(f2.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diarizationSensitivityThresholdForKeyMapsAllValues() {
        assertEquals(0.78f, ModelManager.diarizationSensitivityThresholdForKey("low"), 0.0001f)
        assertEquals(0.68f, ModelManager.diarizationSensitivityThresholdForKey("normal"), 0.0001f)
        assertEquals(0.58f, ModelManager.diarizationSensitivityThresholdForKey("high"), 0.0001f)
        assertEquals(0.48f, ModelManager.diarizationSensitivityThresholdForKey("very_high"), 0.0001f)
        assertEquals(0.38f, ModelManager.diarizationSensitivityThresholdForKey("ultra"), 0.0001f)
        assertEquals(0.68f, ModelManager.diarizationSensitivityThresholdForKey("unknown"), 0.0001f)
    }

    @Test
    fun isPathInsideDirectoryRejectsSiblingPrefixPaths() {
        val parent = Files.createTempDirectory("retained_parent").toFile()
        try {
            val managedDir = File(parent, "retained_audio").apply { mkdirs() }
            val siblingDir = File(parent, "retained_audio_other").apply { mkdirs() }
            val validFile = File(managedDir, "clip.m4a")
            val siblingFile = File(siblingDir, "other.m4a")
            val escapedFile = File(managedDir, "../retained_audio_other/other.m4a")

            assertTrue(RetainedAudioStore.isPathInsideDirectory(validFile.path, managedDir))
            assertFalse(RetainedAudioStore.isPathInsideDirectory(siblingFile.path, managedDir))
            assertFalse(RetainedAudioStore.isPathInsideDirectory(escapedFile.path, managedDir))
        } finally {
            parent.deleteRecursively()
        }
    }
}
