package org.scrib.transcriber

import android.media.AudioFormat
import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Standards-compliant streaming RIFF/WAVE decoder producing 16 kHz mono float32 PCM.
 *
 * Parses RIFF chunks dynamically (handling non-audio metadata chunks such as `bext`, `JUNK`,
 * `LIST`, `fact`, `iXML`, and odd-length chunk padding) and streams PCM directly through
 * [AudioDecoder.ChunkConverter] without loading the entire file into heap memory.
 */
object WavDecoder {

    private const val STREAM_BUFFER_BYTES = 16 * 1024
    private const val TARGET_RATE = 16000
    private const val FORMAT_PCM = 1
    private const val FORMAT_IEEE_FLOAT = 3
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun decode(input: InputStream): FloatArray {
        val stream = BufferedInputStream(input, 65536)
        val header = ByteArray(12)
        if (!readExact(stream, header, 0, 12)) {
            throw IllegalArgumentException("Truncated WAV header")
        }
        val riffId = String(header, 0, 4, Charsets.US_ASCII)
        val waveId = String(header, 8, 4, Charsets.US_ASCII)
        if (riffId != "RIFF" || waveId != "WAVE") {
            throw IllegalArgumentException("Not a RIFF/WAVE stream")
        }

        var hasFmt = false
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0

        val chunkHeader = ByteArray(8)
        while (readExact(stream, chunkHeader, 0, 8)) {
            val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
            val chunkSize = readUint32Le(chunkHeader, 4)

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16L || chunkSize > 1024L * 1024L) {
                        throw IllegalArgumentException("Invalid WAV fmt chunk size: $chunkSize")
                    }
                    val fmtBytes = ByteArray(chunkSize.toInt())
                    if (!readExact(stream, fmtBytes, 0, fmtBytes.size)) {
                        throw IllegalArgumentException("Truncated WAV fmt chunk")
                    }
                    val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                    audioFormat = bb.getShort(0).toInt() and 0xFFFF
                    channels = bb.getShort(2).toInt() and 0xFFFF
                    sampleRate = bb.getInt(4)
                    bitsPerSample = bb.getShort(14).toInt() and 0xFFFF
                    if (audioFormat == FORMAT_EXTENSIBLE && fmtBytes.size >= 40) {
                        // First 2 bytes of the 16-byte SubFormat GUID hold the underlying format tag
                        audioFormat = bb.getShort(24).toInt() and 0xFFFF
                    }
                    hasFmt = true
                    if ((chunkSize and 1L) != 0L) {
                        skipExact(stream, 1L)
                    }
                }

                "data" -> {
                    if (!hasFmt) {
                        throw IllegalArgumentException("WAV data chunk encountered before fmt chunk")
                    }
                    if (channels <= 0 || sampleRate <= 0) {
                        throw IllegalArgumentException("Invalid WAV format: channels=$channels, sampleRate=$sampleRate")
                    }
                    val encoding = resolvePcmEncoding(audioFormat, bitsPerSample)
                    val bytesPerFrame = (bitsPerSample / 8) * channels
                    val estimatedOutSamples = if (bytesPerFrame > 0 && chunkSize > 0L) {
                        val srcFrames = chunkSize / bytesPerFrame
                        ((srcFrames * TARGET_RATE) / sampleRate).coerceIn(1024L, 1_000_000L).toInt()
                    } else {
                        TARGET_RATE
                    }
                    val sink = GrowableFloatSink(estimatedOutSamples)
                    val converter = AudioDecoder.ChunkConverter(sampleRate, channels, encoding, sink)
                    val buf = ByteArray(STREAM_BUFFER_BYTES)
                    var remaining = chunkSize
                    while (remaining > 0L) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val read = stream.read(buf, 0, toRead)
                        if (read < 0) {
                            break
                        }
                        if (read > 0) {
                            converter.feed(buf, read)
                            remaining -= read
                        }
                    }
                    converter.flush()
                    return sink.toFloatArray()
                }

                else -> {
                    val skipBytes = chunkSize + (chunkSize and 1L)
                    if (!skipExact(stream, skipBytes)) {
                        break
                    }
                }
            }
        }

        throw IllegalArgumentException("No WAV data chunk found")
    }

    private fun resolvePcmEncoding(audioFormat: Int, bitsPerSample: Int): Int = when {
        audioFormat == FORMAT_PCM && bitsPerSample == 8 -> AudioFormat.ENCODING_PCM_8BIT
        audioFormat == FORMAT_PCM && bitsPerSample == 16 -> AudioFormat.ENCODING_PCM_16BIT
        audioFormat == FORMAT_PCM && bitsPerSample == 24 -> AudioFormat.ENCODING_PCM_24BIT_PACKED
        audioFormat == FORMAT_PCM && bitsPerSample == 32 -> AudioFormat.ENCODING_PCM_32BIT
        audioFormat == FORMAT_IEEE_FLOAT && bitsPerSample == 32 -> AudioFormat.ENCODING_PCM_FLOAT
        else -> throw IllegalArgumentException(
            "Unsupported WAV encoding: format=$audioFormat, bitsPerSample=$bitsPerSample"
        )
    }

    private fun readUint32Le(bytes: ByteArray, offset: Int): Long {
        val b0 = bytes[offset].toLong() and 0xFFL
        val b1 = bytes[offset + 1].toLong() and 0xFFL
        val b2 = bytes[offset + 2].toLong() and 0xFFL
        val b3 = bytes[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun readExact(stream: InputStream, dest: ByteArray, offset: Int, length: Int): Boolean {
        var total = 0
        while (total < length) {
            val n = stream.read(dest, offset + total, length - total)
            if (n < 0) {
                return false
            }
            total += n
        }
        return true
    }

    private fun skipExact(stream: InputStream, count: Long): Boolean {
        var remaining = count
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (read < 0) {
                    return false
                }
                remaining -= read
            }
        }
        return true
    }

    private class GrowableFloatSink(initialCapacity: Int) : PcmSink {
        private var data = FloatArray(initialCapacity.coerceAtLeast(256))
        private var size = 0

        override fun add(sample: Float) {
            if (size >= data.size) {
                val nextSize = if (data.size > Int.MAX_VALUE / 2) Int.MAX_VALUE else data.size * 2
                data = data.copyOf(nextSize)
            }
            data[size++] = sample.coerceIn(-1f, 1f)
        }

        fun toFloatArray(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }
}
