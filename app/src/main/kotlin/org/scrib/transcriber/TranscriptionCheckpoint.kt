package org.scrib.transcriber

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object TranscriptionCheckpoint {

    private const val LOG_TAG = "TranscriptionCheckpoint"
    private const val DIR_NAME = "checkpoints"
    const val DEFAULT_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    data class CheckpointState(
        val jobId: String,
        val sourceKey: String,
        val modelKey: String,
        val sampleCount: Int,
        val totalWindows: Int,
        val completedWindows: Int,
        val previousPrompt: String? = null,
        val segments: List<TranscriptSegment> = emptyList(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    fun jobIdFor(
        sourceKey: String,
        modelKey: String,
        sampleCount: Int,
        totalWindows: Int
    ): String {
        val raw = "$sourceKey|$modelKey|$sampleCount|$totalWindows"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return DownloadIntegrity.toHex(digest)
    }

    fun matches(
        state: CheckpointState,
        sourceKey: String,
        modelKey: String,
        sampleCount: Int,
        totalWindows: Int
    ): Boolean =
        state.sourceKey == sourceKey &&
            state.modelKey == modelKey &&
            state.sampleCount == sampleCount &&
            state.totalWindows == totalWindows &&
            state.completedWindows in 1 until totalWindows

    fun save(context: Context, state: CheckpointState) {
        try {
            val segmentsArr = JSONArray()
            state.segments.forEach { seg ->
                val segObj = JSONObject()
                    .put(START, seg.startMs)
                    .put(END, seg.endMs)
                    .put(TEXT, seg.text)
                    .put(PARAGRAPH, seg.startsParagraph)
                    .put(SPEAKER, seg.speaker)
                if (seg.words.isNotEmpty()) {
                    val wordsArr = JSONArray()
                    seg.words.forEach { w ->
                        wordsArr.put(
                            JSONObject()
                                .put(WORD_TEXT, w.word)
                                .put(WORD_START, w.startMs)
                                .put(WORD_END, w.endMs)
                        )
                    }
                    segObj.put(WORDS, wordsArr)
                }
                segmentsArr.put(segObj)
            }
            val json = JSONObject()
                .put(JOB_ID, state.jobId)
                .put(SOURCE_KEY, state.sourceKey)
                .put(MODEL_KEY, state.modelKey)
                .put(SAMPLE_COUNT, state.sampleCount)
                .put(TOTAL_WINDOWS, state.totalWindows)
                .put(COMPLETED_WINDOWS, state.completedWindows)
                .put(UPDATED_AT_MS, state.updatedAtMs)
                .put(SEGMENTS, segmentsArr)
            if (!state.previousPrompt.isNullOrEmpty()) {
                json.put(PREVIOUS_PROMPT, state.previousPrompt)
            }
            TranscriptHistory.writeFileAtomically(fileFor(context, state.jobId), json.toString())
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Couldn't save transcription checkpoint", t)
        }
    }

    fun load(
        context: Context,
        sourceKey: String,
        modelKey: String,
        sampleCount: Int,
        totalWindows: Int
    ): CheckpointState? {
        val jobId = jobIdFor(sourceKey, modelKey, sampleCount, totalWindows)
        val file = fileFor(context, jobId)
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText())
            val array = json.optJSONArray(SEGMENTS) ?: JSONArray()
            val segments = ArrayList<TranscriptSegment>(array.length())
            for (i in 0 until array.length()) {
                val segObj = array.getJSONObject(i)
                val wordsArr = segObj.optJSONArray(WORDS)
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
                        startMs = segObj.optLong(START),
                        endMs = segObj.optLong(END),
                        text = segObj.optString(TEXT),
                        startsParagraph = segObj.optBoolean(PARAGRAPH),
                        speaker = segObj.optString(SPEAKER),
                        words = words
                    )
                )
            }
            val parsed = CheckpointState(
                jobId = json.optString(JOB_ID, jobId),
                sourceKey = json.optString(SOURCE_KEY),
                modelKey = json.optString(MODEL_KEY),
                sampleCount = json.optInt(SAMPLE_COUNT, 0),
                totalWindows = json.optInt(TOTAL_WINDOWS, 0),
                completedWindows = json.optInt(COMPLETED_WINDOWS, 0),
                previousPrompt = json.optString(PREVIOUS_PROMPT).takeIf { it.isNotEmpty() },
                segments = segments,
                updatedAtMs = json.optLong(UPDATED_AT_MS, 0L)
            )
            if (matches(parsed, sourceKey, modelKey, sampleCount, totalWindows)) parsed else null
        }.getOrNull()
    }

    fun clear(context: Context, jobId: String) {
        runCatching { fileFor(context, jobId).delete() }
    }

    fun pruneStale(context: Context, maxAgeMs: Long = DEFAULT_MAX_AGE_MS) {
        runCatching { pruneDirectory(dir(context), System.currentTimeMillis(), maxAgeMs) }
    }

    internal fun pruneDirectory(directory: File, nowMs: Long, maxAgeMs: Long): Int {
        if (!directory.isDirectory) return 0
        var deleted = 0
        directory.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".json") || file.name.endsWith(".tmp"))) {
                val ageMs = nowMs - file.lastModified()
                if (ageMs > maxAgeMs && file.delete()) {
                    deleted++
                }
            }
        }
        return deleted
    }

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME)

    private fun fileFor(context: Context, jobId: String): File {
        val safe = jobId.replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "checkpoint" }
        return File(dir(context), "$safe.json")
    }

    private const val JOB_ID = "jobId"
    private const val SOURCE_KEY = "sourceKey"
    private const val MODEL_KEY = "modelKey"
    private const val SAMPLE_COUNT = "sampleCount"
    private const val TOTAL_WINDOWS = "totalWindows"
    private const val COMPLETED_WINDOWS = "completedWindows"
    private const val PREVIOUS_PROMPT = "previousPrompt"
    private const val UPDATED_AT_MS = "updatedAtMs"
    private const val SEGMENTS = "segments"
    private const val START = "start"
    private const val END = "end"
    private const val TEXT = "text"
    private const val PARAGRAPH = "paragraph"
    private const val SPEAKER = "speaker"
    private const val WORDS = "words"
    private const val WORD_TEXT = "w"
    private const val WORD_START = "s"
    private const val WORD_END = "e"
}
