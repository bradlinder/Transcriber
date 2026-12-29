package org.scrib.transcriber

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class DiarizationSessionCacheTest {

    @After
    fun tearDown() {
        DiarizationSessionCache.release()
    }

    @Test
    fun testScratchBufferNormalizationAndFbankMatchExactSliceBitForBit() {
        val sampleRate = 16000
        val exactLen = 40000 // 2.5 seconds
        val exactSlice = FloatArray(exactLen) { i ->
            val carrier = sin(2.0 * PI * 220.0 * i / sampleRate) + 0.4 * sin(2.0 * PI * 660.0 * i / sampleRate)
            // Syllabic envelope modulation (4 Hz)
            val env = if ((i / 2000) % 2 == 0) 0.5 else 0.02
            (carrier * env).toFloat()
        }

        // Oversized scratch buffers filled with non-zero sentinel garbage beyond exactLen
        val rawScratch = FloatArray(exactLen + 12345) { 0.99f }
        System.arraycopy(exactSlice, 0, rawScratch, 0, exactLen)
        val normScratch = FloatArray(exactLen + 12345) { -0.88f }

        val hp = DiarizationEngine.HighpassFilter85Hz()
        val expectedNorm = DiarizationEngine.prepareAudioChunk(exactSlice, hp)
        val written = DiarizationEngine.prepareAudioChunkInto(rawScratch, exactLen, hp, normScratch)

        assertEquals(exactLen, written)
        for (i in 0 until exactLen) {
            assertEquals("Normalized sample mismatch at $i", expectedNorm[i], normScratch[i], 0.0f)
        }

        // Verify computeFbank with length bound produces bit-for-bit identical Mel filterbanks
        val expectedFbank = DiarizationEngine.computeFbank(expectedNorm)
        val scratchFbank = DiarizationEngine.computeFbank(normScratch, exactLen)
        assertEquals(expectedFbank.size, scratchFbank.size)
        for (f in expectedFbank.indices) {
            assertArrayEquals("Fbank frame $f mismatch", expectedFbank[f], scratchFbank[f], 0.0f)
        }

        // Verify vocal syllabic modulation check ignores trailing scratch garbage
        assertEquals(
            DiarizationEngine.hasVocalSyllabicModulation(exactSlice, sampleRate),
            DiarizationEngine.hasVocalSyllabicModulation(rawScratch, sampleRate, exactLen)
        )
    }

    @Test
    fun testDecodedAudioReadSliceScratchMatchesGetSlice() {
        val total = 48000
        val buf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
        val fb = buf.asFloatBuffer()
        for (i in 0 until total) {
            fb.put((sin(2.0 * PI * 300.0 * i / 16000.0) * 0.4).toFloat())
        }
        val decoded = DecodedAudio(buf, total)
        val hp = DiarizationEngine.HighpassFilter85Hz()

        val start = 8000
        val len = 24000
        val viaGetSlice = DiarizationEngine.prepareAudioChunk(decoded.getSlice(start, len), hp)

        val rawScratch = FloatArray(32000) { 0.77f }
        val normScratch = FloatArray(32000) { -0.77f }
        val readLen = decoded.readSlice(start, len, rawScratch)
        assertEquals(len, readLen)
        val normLen = DiarizationEngine.prepareAudioChunkInto(rawScratch, readLen, hp, normScratch)
        assertEquals(len, normLen)

        for (i in 0 until len) {
            assertEquals(viaGetSlice[i], normScratch[i], 0.0f)
        }
    }

    @Test
    fun testPreferredThreadCountIsAtLeastTwo() {
        val threads = DiarizationSessionCache.preferredThreadCount()
        assertTrue("Adaptive thread count must be >= 2, got $threads", threads >= 2)
    }

    @Test
    fun testOnnxSessionCachingReuseReleaseAndIdenticalEmbeddings() {
        val modelFile = File("src/main/assets/models/diarization/wespeaker_en_voxceleb_CAM++.onnx")
        if (!modelFile.exists()) {
            println("WeSpeaker model not present at ${modelFile.absolutePath}, skipping ONNX cache test")
            return
        }

        val modelPath = modelFile.absolutePath
        DiarizationSessionCache.release()
        assertFalse(DiarizationSessionCache.isCachedFor(modelPath))

        // 1. Same model + same thread count must reuse the exact same OrtSession instance
        var firstSession: OrtSession? = null
        var secondSession: OrtSession? = null
        DiarizationSessionCache.withSession(modelPath, intraOpThreads = 2) { s, _ ->
            firstSession = s
        }
        assertTrue(DiarizationSessionCache.isCachedFor(modelPath))
        assertEquals(2, DiarizationSessionCache.cachedThreadCount())

        DiarizationSessionCache.withSession(modelPath, intraOpThreads = 2) { s, _ ->
            secondSession = s
        }
        assertSame("Expected cached OrtSession reuse on identical key", firstSession, secondSession)

        // 2. Changing thread count must cleanly replace the cached session
        var thirdSession: OrtSession? = null
        DiarizationSessionCache.withSession(modelPath, intraOpThreads = 3) { s, _ ->
            thirdSession = s
        }
        assertNotSame("Expected new OrtSession when thread count changes", firstSession, thirdSession)
        assertEquals(3, DiarizationSessionCache.cachedThreadCount())

        // 3. Deferred release during active inference must close once the block exits
        DiarizationSessionCache.withSession(modelPath, intraOpThreads = 3) { s, _ ->
            assertSame(thirdSession, s)
            DiarizationSessionCache.release()
            assertTrue("Session must remain open until active inference finishes", DiarizationSessionCache.isCachedFor(modelPath))
        }
        assertFalse("Session must close immediately once active inference completes", DiarizationSessionCache.isCachedFor(modelPath))

        // 4. Cached session + reusable scratch buffers must produce identical embeddings to fresh uncached session
        val sampleRate = 16000
        val audioLen = 40000 // 2.5s triggers 1.5s / 0.75s multi-window extractSegmentEmbedding
        val raw = FloatArray(audioLen) { i ->
            (0.35 * sin(2.0 * PI * 180.0 * i / sampleRate) + 0.2 * sin(2.0 * PI * 540.0 * i / sampleRate)).toFloat()
        }
        val hp = DiarizationEngine.HighpassFilter85Hz()
        val exactNorm = DiarizationEngine.prepareAudioChunk(raw, hp)

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        val freshSession = env.createSession(modelPath, opts)
        val expectedEmb = try {
            DiarizationEngine.extractSegmentEmbedding(freshSession, env, exactNorm, sampleRate)!!
        } finally {
            freshSession.close()
            opts.close()
        }

        val rawScratch = FloatArray(audioLen + 4096) { 0.5f }
        System.arraycopy(raw, 0, rawScratch, 0, audioLen)
        val normScratch = FloatArray(audioLen + 4096) { -0.5f }
        val subScratch = FloatArray((1.5f * sampleRate).toInt()) { 0.25f }
        val normLen = DiarizationEngine.prepareAudioChunkInto(rawScratch, audioLen, hp, normScratch)

        val cachedEmb = DiarizationSessionCache.withSession(modelPath, intraOpThreads = 2) { session, cachedEnv ->
            DiarizationEngine.extractSegmentEmbedding(session, cachedEnv, normScratch, sampleRate, normLen, subScratch)!!
        }

        assertEquals(expectedEmb.size, cachedEmb.size)
        for (i in expectedEmb.indices) {
            assertEquals("Embedding dim $i diverged", expectedEmb[i], cachedEmb[i], 1e-5f)
        }
    }
}
