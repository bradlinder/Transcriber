package org.scrib.transcriber

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object TranscriptStore {

    private const val LOG_TAG = "TranscriptStore"
    private const val FILE_NAME = "last-transcript.json"

    fun save(context: Context, transcript: TranscribeUi) {
        try {
            val segments = JSONArray()
            transcript.segments.forEach {
                val segObj = JSONObject()
                    .put(START, it.startMs)
                    .put(END, it.endMs)
                    .put(TEXT, it.text)
                    .put(PARAGRAPH, it.startsParagraph)
                    .put(SPEAKER, it.speaker)
                if (it.words.isNotEmpty()) {
                    val wordsArr = JSONArray()
                    it.words.forEach { w ->
                        wordsArr.put(
                            JSONObject()
                                .put(WORD_TEXT, w.word)
                                .put(WORD_START, w.startMs)
                                .put(WORD_END, w.endMs)
                        )
                    }
                    segObj.put(WORDS, wordsArr)
                }
                segments.put(segObj)
            }
            val json = JSONObject()
                .put(NAME, transcript.fileName)
                .put(MODEL, transcript.modelName)
                .put(TEXT, transcript.text)
                .put(FORMAT, transcript.format.extension)
                .put(SEGMENTS, segments)
                .put(METRICS, JSONObject()
                    .put(AUDIO_DURATION_MS, transcript.metrics.audioDurationMs)
                    .put(DECODE_MS, transcript.metrics.decodeMs)
                    .put(INFERENCE_MS, transcript.metrics.inferenceMs)
                    .put(MODEL_LOAD_MS, transcript.metrics.modelLoadMs)
                    .put(MODEL_PSS_MB, transcript.metrics.modelPssMb)
                    .put(MODEL_MEMORY_DELTA_MB, transcript.metrics.modelMemoryDeltaMb)
                    .put(TOTAL_MS, transcript.metrics.totalMs)
                    .put(PSS_MB, transcript.metrics.pssMb)
                    .put(PEAK_PSS_MB, transcript.metrics.peakPssMb)
                    .put(FREE_RAM_MB, transcript.metrics.freeRamMb)
                )
            if (!transcript.retainedAudioPath.isNullOrBlank()) {
                json.put(RETAINED_AUDIO_PATH, transcript.retainedAudioPath)
            }
            val sourceUriStr = transcript.sourceUri?.toString()
            if (!sourceUriStr.isNullOrBlank()) {
                json.put(SOURCE_URI, sourceUriStr)
            }
            TranscriptHistory.writeFileAtomically(file(context), json.toString())
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't keep the transcript", e)
        }
    }

    fun load(context: Context): TranscribeUi? = try {
        val file = file(context)
        if (file.exists()) read(file, context) else null
    } catch (e: Throwable) {
        Log.w(LOG_TAG, "Couldn't read the kept transcript", e)
        null
    }

    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't drop the kept transcript", e)
        }
    }

    private fun read(file: File, context: Context): TranscribeUi? {
        val json = JSONObject(file.readText())
        val text = json.optString(TEXT)
        if (text.isBlank()) {
            return null
        }
        val array = json.optJSONArray(SEGMENTS) ?: JSONArray()
        val segments = ArrayList<TranscriptSegment>(array.length())
        for (i in 0 until array.length()) {
            val segment = array.getJSONObject(i)
            val wordsArr = segment.optJSONArray(WORDS)
            val words = if (wordsArr != null) {
                ArrayList<AcousticAligner.TimedWord>(wordsArr.length()).also { list ->
                    for (j in 0 until wordsArr.length()) {
                        val wObj = wordsArr.optJSONObject(j) ?: continue
                        val wordText = wObj.optString(WORD_TEXT)
                        if (wordText.isNotEmpty()) {
                            list.add(
                                AcousticAligner.TimedWord(
                                    word = wordText,
                                    startMs = wObj.optLong(WORD_START),
                                    endMs = wObj.optLong(WORD_END)
                                )
                            )
                        }
                    }
                }
            } else {
                emptyList()
            }
            segments.add(
                TranscriptSegment(
                    segment.optLong(START),
                    segment.optLong(END),
                    segment.optString(TEXT),
                    segment.optBoolean(PARAGRAPH),
                    speaker = segment.optString(SPEAKER),
                    words = words
                )
            )
        }
        val metrics = json.optJSONObject(METRICS) ?: JSONObject()
        val rawFormat = json.optString(FORMAT).takeIf { it.isNotBlank() } ?: ModelManager.defaultExportFormat(context)
        val format = TranscriptFormat.fromString(rawFormat)
        return TranscribeUi(
            fileName = json.optString(NAME),
            text = text,
            running = false,
            error = null,
            modelName = json.optString(MODEL).takeIf { it.isNotBlank() },
            metrics = TranscriptionMetrics(
                audioDurationMs = metrics.optLong(AUDIO_DURATION_MS),
                decodeMs = metrics.optLong(DECODE_MS),
                inferenceMs = metrics.optLong(INFERENCE_MS),
                modelLoadMs = metrics.optLong(MODEL_LOAD_MS),
                modelPssMb = metrics.optInt(MODEL_PSS_MB),
                modelMemoryDeltaMb = metrics.optInt(MODEL_MEMORY_DELTA_MB),
                totalMs = metrics.optLong(TOTAL_MS),
                pssMb = metrics.optInt(PSS_MB),
                peakPssMb = metrics.optInt(PEAK_PSS_MB),
                freeRamMb = metrics.optInt(FREE_RAM_MB)
            ),
            segments = segments,
            format = format,
            percent = 100,
            colorizeSpeakerLabels = ModelManager.colorizeSpeakerLabels(context),
            retainedAudioPath = json.optString(RETAINED_AUDIO_PATH).takeIf { it.isNotBlank() },
            sourceUri = json.optString(SOURCE_URI).takeIf { it.isNotBlank() }?.let {
                runCatching { Uri.parse(it) }.getOrNull()
            }
        )
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    private const val NAME = "name"
    private const val MODEL = "model"
    private const val TEXT = "text"
    private const val FORMAT = "format"
    private const val SEGMENTS = "segments"
    private const val METRICS = "metrics"
    private const val SPEAKER = "speaker"
    private const val AUDIO_DURATION_MS = "audioDurationMs"
    private const val DECODE_MS = "decodeMs"
    private const val INFERENCE_MS = "inferenceMs"
    private const val MODEL_LOAD_MS = "modelLoadMs"
    private const val MODEL_PSS_MB = "modelPssMb"
    private const val MODEL_MEMORY_DELTA_MB = "modelMemoryDeltaMb"
    private const val TOTAL_MS = "totalMs"
    private const val PSS_MB = "pssMb"
    private const val PEAK_PSS_MB = "peakPssMb"
    private const val FREE_RAM_MB = "freeRamMb"
    private const val START = "start"
    private const val END = "end"
    private const val PARAGRAPH = "paragraph"
    private const val RETAINED_AUDIO_PATH = "retainedAudioPath"
    private const val SOURCE_URI = "sourceUri"
    private const val WORDS = "words"
    private const val WORD_TEXT = "w"
    private const val WORD_START = "s"
    private const val WORD_END = "e"
}
