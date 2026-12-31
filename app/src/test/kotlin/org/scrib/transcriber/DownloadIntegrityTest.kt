package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DownloadIntegrityTest {

    private val sha256HexRegex = Regex("^[0-9a-f]{64}$")

    @Test
    fun sha256HexComputesKnownDigest() {
        val temp = Files.createTempFile("download_integrity_", ".bin").toFile()
        try {
            temp.writeBytes("hello world".toByteArray(Charsets.UTF_8))
            assertEquals(
                "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
                DownloadIntegrity.sha256Hex(temp)
            )
        } finally {
            temp.delete()
        }
    }

    @Test
    fun verifySha256HandlesOptionalCaseInsensitiveAndMismatch() {
        val valid = "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9"
        assertTrue(DownloadIntegrity.verifySha256(valid, null))
        assertTrue(DownloadIntegrity.verifySha256(valid, "   "))
        assertTrue(DownloadIntegrity.verifySha256(valid, valid.uppercase()))
        assertFalse(DownloadIntegrity.verifySha256(valid, "0".repeat(64)))
    }

    @Test
    fun everyCatalogModelAndVadHasValidSha256() {
        assertTrue("MODELS must not be empty", ModelCatalog.MODELS.isNotEmpty())
        for (model in ModelCatalog.MODELS) {
            val digest = model.sha256
            assertTrue(
                "Missing or invalid sha256 for ${model.fileName}: $digest",
                digest != null && sha256HexRegex.matches(digest)
            )
        }
        assertTrue(sha256HexRegex.matches(ModelCatalog.VAD_SHA256))
        assertTrue(sha256HexRegex.matches(ModelCatalog.SHERPA_VAD_SHA256))
    }

    @Test
    fun sanitizeModelFileNameStripsPathTraversalAndEnforcesExtension() {
        assertEquals("evil.gguf", ModelManager.sanitizeModelFileName("../../evil.gguf"))
        assertEquals("model.bin", ModelManager.sanitizeModelFileName("dir\\sub\\model.bin"))
        assertEquals("imported-model.gguf", ModelManager.sanitizeModelFileName(null))
        assertEquals("imported-model.gguf", ModelManager.sanitizeModelFileName("..."))
        assertEquals("custom_name.gguf", ModelManager.sanitizeModelFileName("custom name"))
    }
}
