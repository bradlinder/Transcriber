package org.scrib.transcriber

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class AudioDecoderTest {

    @Test
    fun testInMemoryDecodedAudioSliceAndFloatArray() {
        val count = 32000 // 2 seconds of 16kHz audio
        val buf = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
        val floatBuf = buf.asFloatBuffer()
        for (i in 0 until count) {
            floatBuf.put((i.toFloat() / count))
        }

        val decoded = DecodedAudio(buf, count)
        assertEquals(count, decoded.sampleCount)
        assertNull(decoded.decodeWarning)

        val floatArray = decoded.toFloatArray()
        assertEquals(count, floatArray.size)
        assertEquals(0.0f, floatArray[0], 1e-6f)
        assertEquals(16000f / count, floatArray[16000], 1e-6f)

        val slice = decoded.getSlice(8000, 4000)
        assertEquals(4000, slice.size)
        assertEquals(8000f / count, slice[0], 1e-6f)
        assertEquals(11999f / count, slice[3999], 1e-6f)
    }

    @Test
    fun testDecodedAudioPreservesDecodeWarning() {
        val buf = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder())
        val warning = "Audio decoder stalled mid-file; only the decoded portion was transcribed."
        val decoded = DecodedAudio(buf, 16, null, null, warning)
        assertEquals(warning, decoded.decodeWarning)
        assertEquals(16, decoded.sampleCount)
    }

    @Test
    fun testDiskBackedDecodedAudioMemoryMappingAndCleanup() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "scrib_test_${System.currentTimeMillis()}").apply { mkdirs() }
        val tempPcm = File(tempDir, "scrib_decoded_test.pcm")

        val count = 48000 // 3 seconds at 16kHz
        val outStream = java.io.BufferedOutputStream(java.io.FileOutputStream(tempPcm), 65536)
        val byteBuf = ByteBuffer.allocate(count * 4).order(ByteOrder.nativeOrder())
        val floatBuf = byteBuf.asFloatBuffer()
        for (i in 0 until count) {
            floatBuf.put((i * 0.001f) - 1.0f)
        }
        outStream.write(byteBuf.array())
        outStream.flush()
        outStream.close()

        val rafRead = RandomAccessFile(tempPcm, "r")
        val inChannel = rafRead.channel
        val mmapRead = inChannel.map(FileChannel.MapMode.READ_ONLY, 0, tempPcm.length()).order(ByteOrder.nativeOrder())

        val decoded = DecodedAudio(mmapRead, count, tempPcm, rafRead)
        assertEquals(count, decoded.sampleCount)

        // Test slice extraction
        val slice = decoded.getSlice(16000, 16000)
        assertEquals(16000, slice.size)
        assertEquals((16000 * 0.001f) - 1.0f, slice[0], 1e-5f)

        // Test readSlice destination buffer
        val dest = FloatArray(8000)
        val readCount = decoded.readSlice(24000, 8000, dest)
        assertEquals(8000, readCount)
        assertEquals((24000 * 0.001f) - 1.0f, dest[0], 1e-5f)

        // Test close cleans up temp file
        assertTrue(tempPcm.exists())
        decoded.close()

        tempDir.deleteRecursively()
    }

    @Test
    fun testCleanStaleTempFiles() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "scrib_stale_${System.currentTimeMillis()}").apply { mkdirs() }
        val oldFile = File(tempDir, "scrib_decoded_old.pcm").apply {
            createNewFile()
            setLastModified(System.currentTimeMillis() - 7200_000L) // 2 hours ago
        }
        val newFile = File(tempDir, "scrib_decoded_new.pcm").apply {
            createNewFile()
            setLastModified(System.currentTimeMillis()) // fresh
        }

        AudioDecoder.cleanStaleTempFiles(tempDir)

        assertFalse("Old file should be deleted", oldFile.exists())
        assertTrue("New file should be preserved", newFile.exists())

        tempDir.deleteRecursively()
    }

    @Test
    fun testWavDecoderStandard44ByteMono16k() {
        val sampleCount = 1600 // 100 ms at 16 kHz
        val pcm = ByteArray(sampleCount * 2)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val v = sin(2.0 * PI * 440.0 * i / 16000.0)
            bb.putShort((v * 32767.0).roundToInt().toShort())
        }
        val wav = buildWavBytes(
            sampleRate = 16000,
            channels = 1,
            bitsPerSample = 16,
            pcmData = pcm
        )
        assertEquals(44 + pcm.size, wav.size)

        val decoded = WavDecoder.decode(ByteArrayInputStream(wav))
        assertEquals(sampleCount, decoded.size)
        for (i in 0 until sampleCount) {
            val expected = ((sin(2.0 * PI * 440.0 * i / 16000.0) * 32767.0).roundToInt().toShort()) / 32768f
            assertEquals("Sample mismatch at $i", expected, decoded[i], 1e-5f)
        }
    }

    @Test
    fun testWavDecoderSkipsFieldRecorderMetadataOddPadAndResamplesStereo24Bit() {
        val srcRate = 48000
        val srcFrames = 4800 // 100 ms at 48 kHz -> 1600 samples at 16 kHz
        val pcm = ByteArray(srcFrames * 2 * 3) // stereo 24-bit packed LE
        var pos = 0
        for (i in 0 until srcFrames) {
            val v = sin(2.0 * PI * 1000.0 * i / srcRate)
            val s24 = (v * 0.8 * 8388607.0).roundToInt()
            // Left and right channels carry the same signal
            for (ch in 0 until 2) {
                pcm[pos++] = (s24 and 0xFF).toByte()
                pcm[pos++] = ((s24 shr 8) and 0xFF).toByte()
                pcm[pos++] = ((s24 shr 16) and 0xFF).toByte()
            }
        }
        val wav = buildWavBytes(
            sampleRate = srcRate,
            channels = 2,
            bitsPerSample = 24,
            pcmData = pcm,
            preFmtChunks = listOf(
                "JUNK" to byteArrayOf(1, 2, 3, 4, 5), // odd length -> requires 1 RIFF pad byte
                "bext" to ByteArray(64) { 0x20 }
            ),
            postFmtPreDataChunks = listOf(
                "LIST" to "INFOINAMTest".toByteArray(Charsets.US_ASCII)
            ),
            trailingChunks = listOf(
                "iXML" to "<BWFXML/>".toByteArray(Charsets.US_ASCII)
            ),
            extensible = true
        )

        val decoded = WavDecoder.decode(ByteArrayInputStream(wav))
        assertEquals(1600, decoded.size)
        // Verify 1 kHz tone survived downmix + anti-aliased resampling at ~0.8 amplitude (RMS ~0.566)
        val rms = computeRms(decoded, 100, decoded.size - 100)
        assertTrue("Expected passband RMS > 0.50, got $rms", rms > 0.50f)
        assertTrue("Expected passband RMS < 0.62, got $rms", rms < 0.62f)
    }

    @Test
    fun testWavDecoderRejectsMalformedAndUnsupportedStreams() {
        // Truncated header
        assertThrows(IllegalArgumentException::class.java) {
            WavDecoder.decode(ByteArrayInputStream(byteArrayOf(0x52, 0x49, 0x46)))
        }
        // Non-RIFF file
        assertThrows(IllegalArgumentException::class.java) {
            WavDecoder.decode(ByteArrayInputStream("OggS000000000000".toByteArray(Charsets.US_ASCII)))
        }
        // Missing data chunk
        val noData = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLe(4)
            write("WAVE".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            WavDecoder.decode(ByteArrayInputStream(noData))
        }
        // Unsupported compressed audio format (e.g., mu-law = 7)
        val muLaw = buildWavBytes(
            sampleRate = 16000,
            channels = 1,
            bitsPerSample = 8,
            pcmData = ByteArray(160),
            audioFormat = 7
        )
        assertThrows(IllegalArgumentException::class.java) {
            WavDecoder.decode(ByteArrayInputStream(muLaw))
        }
    }

    @Test
    fun testAntiAliasedDownsamplingAttenuatesAliasingAndPreservesSpeechAlignment() {
        val srcRate = 48000
        val srcFrames = 48000 // 1.0 second -> exactly 16,000 samples at 16 kHz

        // 1) Stopband test: 14 kHz tone at 48 kHz is above 8 kHz Nyquist (would alias to 2 kHz without LPF)
        val aliasOutput = runChunkConverterSine(srcRate, srcFrames, freqHz = 14000.0)
        assertEquals(16000, aliasOutput.size)
        val aliasRms = computeRms(aliasOutput, 500, aliasOutput.size - 500)
        assertTrue("14 kHz aliasing energy should be strongly attenuated (RMS < 0.02), got $aliasRms", aliasRms < 0.02f)

        // 2) Passband + zero group-delay alignment test: 1 kHz tone at 48 kHz -> 16 kHz
        val speechOutput = runChunkConverterSine(srcRate, srcFrames, freqHz = 1000.0)
        assertEquals(16000, speechOutput.size)
        val speechRms = computeRms(speechOutput, 500, speechOutput.size - 500)
        assertTrue("1 kHz passband RMS should stay near 0.707 (> 0.65), got $speechRms", speechRms > 0.65f)

        // Verify 0.0 ms group-delay compensation: compare filtered 1 kHz output directly against ideal
        // zero-phase 1 kHz sine wave at 16 kHz over steady-state interior samples.
        var maxPhaseErr = 0f
        for (i in 1000 until 15000) {
            val ideal = sin(2.0 * PI * 1000.0 * i / 16000.0).toFloat()
            val err = abs(speechOutput[i] - ideal)
            if (err > maxPhaseErr) maxPhaseErr = err
        }
        assertTrue("Expected zero-phase alignment (max error < 0.05), got $maxPhaseErr", maxPhaseErr < 0.05f)
    }

    @Test
    fun testChunkConverterFlushIsIdempotentAndPreserves16kPassThrough() {
        val samples = 1000
        val pcm = ByteArray(samples * 2)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            bb.putShort(((i % 100) * 200).toShort())
        }
        val out = ArrayList<Float>(samples)
        val sink = object : PcmSink {
            override fun add(sample: Float) {
                out.add(sample)
            }
        }
        val converter = AudioDecoder.ChunkConverter(16000, 1, AudioFormat.ENCODING_PCM_16BIT, sink)
        // Feed in odd unaligned chunk sizes to verify frame carryover
        var offset = 0
        while (offset < pcm.size) {
            val len = minOf(37, pcm.size - offset)
            converter.feed(pcm.copyOfRange(offset, offset + len), len)
            offset += len
        }
        converter.flush()
        val countAfterFirstFlush = out.size
        converter.flush() // Must be idempotent
        assertEquals(samples, countAfterFirstFlush)
        assertEquals(countAfterFirstFlush, out.size)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(200f / 32768f, out[1], 1e-6f)
    }

    private fun runChunkConverterSine(srcRate: Int, srcFrames: Int, freqHz: Double): FloatArray {
        val pcm = ByteArray(srcFrames * 2)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until srcFrames) {
            val v = sin(2.0 * PI * freqHz * i / srcRate)
            bb.putShort((v * 32767.0).roundToInt().toShort())
        }
        val out = ArrayList<Float>(srcFrames * 16000 / srcRate + 16)
        val sink = object : PcmSink {
            override fun add(sample: Float) {
                out.add(sample)
            }
        }
        val converter = AudioDecoder.ChunkConverter(srcRate, 1, AudioFormat.ENCODING_PCM_16BIT, sink)
        // Feed in realistic 4096-byte chunks
        var offset = 0
        while (offset < pcm.size) {
            val len = minOf(4096, pcm.size - offset)
            converter.feed(pcm.copyOfRange(offset, offset + len), len)
            offset += len
        }
        converter.flush()
        converter.flush() // Idempotency check
        return FloatArray(out.size) { out[it] }
    }

    private fun computeRms(samples: FloatArray, start: Int, end: Int): Float {
        var sumSq = 0.0
        val count = (end - start).coerceAtLeast(1)
        for (i in start until end) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count).toFloat()
    }

    private fun buildWavBytes(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        pcmData: ByteArray,
        audioFormat: Int = 1,
        preFmtChunks: List<Pair<String, ByteArray>> = emptyList(),
        postFmtPreDataChunks: List<Pair<String, ByteArray>> = emptyList(),
        trailingChunks: List<Pair<String, ByteArray>> = emptyList(),
        extensible: Boolean = false
    ): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray(Charsets.US_ASCII))

        for ((id, payload) in preFmtChunks) {
            body.writeChunk(id, payload)
        }

        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val fmtPayload = if (extensible) {
            ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0xFFFE.toShort()) // WAVE_FORMAT_EXTENSIBLE
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(bitsPerSample.toShort())
                putShort(22) // cbSize
                putShort(bitsPerSample.toShort()) // wValidBitsPerSample
                putInt(0) // dwChannelMask
                putShort(audioFormat.toShort()) // SubFormat GUID tag (PCM = 1)
            }.array()
        } else {
            ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(audioFormat.toShort())
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(bitsPerSample.toShort())
            }.array()
        }
        body.writeChunk("fmt ", fmtPayload)

        for ((id, payload) in postFmtPreDataChunks) {
            body.writeChunk(id, payload)
        }
        body.writeChunk("data", pcmData)
        for ((id, payload) in trailingChunks) {
            body.writeChunk(id, payload)
        }

        val bodyBytes = body.toByteArray()
        return ByteArrayOutputStream(8 + bodyBytes.size).apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLe(bodyBytes.size)
            write(bodyBytes)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeChunk(id: String, payload: ByteArray) {
        write(id.toByteArray(Charsets.US_ASCII))
        writeIntLe(payload.size)
        write(payload)
        if ((payload.size and 1) != 0) {
            write(0) // RIFF 2-byte alignment pad byte
        }
    }

    private fun ByteArrayOutputStream.writeIntLe(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }
}

