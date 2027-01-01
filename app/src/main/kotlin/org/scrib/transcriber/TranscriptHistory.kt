package org.scrib.transcriber

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object TranscriptHistory {

    data class Entry(
        val id: String,
        val savedAtMs: Long,
        val fileName: String,
        val modelName: String?,
        val text: String,
        val segments: List<TranscriptSegment>,
        val colorizeSpeakerLabels: Boolean? = null,
        val retainedAudioPath: String? = null,
        val sourceUri: String? = null
    )

    data class Summary(
        val id: String,
        val savedAtMs: Long,
        val fileName: String,
        val modelName: String?,
        val preview: String,
        val speakerCount: Int,
        val colorizeSpeakerLabels: Boolean? = null,
        val fileLastModified: Long = 0L,
        val fileSize: Long = 0L
    )

    data class SearchMatch(
        val summary: Summary,
        val snippet: String?
    )

    private val indexLock = Any()

    fun newEntryId(): String =
        System.currentTimeMillis().toString(36) + "-" + (0..9999).random()

    fun createEntry(
        transcript: TranscribeUi,
        existingId: String? = null,
        savedAtMs: Long = System.currentTimeMillis()
    ): Entry {
        val entryId = existingId?.takeIf { it.isNotBlank() }
            ?: transcript.historyId?.takeIf { it.isNotBlank() }
            ?: newEntryId()
        return Entry(
            id = entryId,
            savedAtMs = savedAtMs,
            fileName = transcript.fileName,
            modelName = transcript.modelName,
            text = transcript.text,
            segments = transcript.segments,
            colorizeSpeakerLabels = transcript.colorizeSpeakerLabels,
            retainedAudioPath = transcript.retainedAudioPath,
            sourceUri = transcript.sourceUri?.toString()?.takeIf { it.isNotBlank() }
        )
    }

    fun summaryOf(entry: Entry, fileLastModified: Long = 0L, fileSize: Long = 0L): Summary = Summary(
        id = entry.id,
        savedAtMs = entry.savedAtMs,
        fileName = entry.fileName,
        modelName = entry.modelName,
        preview = previewFromText(entry.text),
        speakerCount = entry.segments.uniqueSpeakers().size,
        colorizeSpeakerLabels = entry.colorizeSpeakerLabels,
        fileLastModified = fileLastModified,
        fileSize = fileSize
    )

    fun saveEntry(context: Context, entry: Entry): Summary? {
        val written = write(context, entry) ?: return null
        val summary = entry.toSummary(written)
        upsertIndexEntry(context, summary)
        return summary
    }

    fun save(context: Context, transcript: TranscribeUi): Entry {
        val entry = createEntry(transcript)
        saveEntry(context, entry)
        return entry
    }

    fun load(context: Context): List<Entry> = loadFromDir(dir(context))

    fun loadSummaries(context: Context): List<Summary> = synchronized(indexLock) {
        val idxFile = indexFile(context)
        val existing = readIndexMap(idxFile)
        val files = listHistoryFiles(dir(context))
        val reconciled = TranscriptHistoryIndex.reconcile(
            existing = existing,
            files = files,
            idForFile = { it.nameWithoutExtension },
            reader = { file -> runCatching { readSummary(file) }.getOrNull() }
        )
        if (reconciled.changed) {
            writeIndexMap(idxFile, reconciled.summaries)
        }
        reconciled.summaries
    }

    fun loadEntry(context: Context, id: String): Entry? {
        val target = file(context, id)
        if (!target.isFile) return null
        return runCatching { read(target) }.getOrNull()
    }

    fun searchSummaries(
        context: Context,
        summaries: List<Summary>,
        query: String
    ): List<SearchMatch> = TranscriptHistoryIndex.searchSummaries(summaries, query) { id ->
        runCatching { readTextOnly(file(context, id)) }.getOrNull()
    }

    fun delete(context: Context, id: String) {
        try {
            val target = file(context, id)
            val retainedPath = runCatching {
                if (target.isFile) {
                    JSONObject(target.readText()).optString(RETAINED_AUDIO_PATH).takeIf { it.isNotBlank() }
                } else null
            }.getOrNull()
            target.delete()
            RetainedAudioStore.deleteIfManaged(context, retainedPath)
            removeIndexEntry(context, id)
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't drop the kept transcript", e)
        }
    }

    fun renameEntry(context: Context, id: String, newName: String) {
        try {
            val existing = file(context, id)
            if (!existing.exists()) return
            val entry = read(existing) ?: return
            val cleanName = newName.trim().ifBlank { entry.fileName }
            val updatedEntry = entry.copy(fileName = cleanName)
            val written = write(context, updatedEntry)
            if (written != null) {
                upsertIndexEntry(context, updatedEntry.toSummary(written))
            }
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't rename history entry $id", e)
        }
    }

    fun updateEntry(context: Context, id: String, updatedSegments: List<TranscriptSegment>) {
        try {
            val existing = file(context, id)
            if (!existing.exists()) return
            val entry = read(existing) ?: return
            val newText = updatedSegments.format(TranscriptFormat.TXT)
            val updatedEntry = entry.copy(text = newText, segments = updatedSegments)
            val written = write(context, updatedEntry)
            if (written != null) {
                upsertIndexEntry(context, updatedEntry.toSummary(written))
            }
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't update history entry $id", e)
        }
    }

    fun updateColorize(context: Context, id: String, colorize: Boolean) {
        try {
            val existing = file(context, id)
            if (!existing.exists()) return
            val entry = read(existing) ?: return
            val updatedEntry = entry.copy(colorizeSpeakerLabels = colorize)
            val written = write(context, updatedEntry)
            if (written != null) {
                upsertIndexEntry(context, updatedEntry.toSummary(written))
            }
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't update history entry colorize $id", e)
        }
    }

    fun updateSourceUri(context: Context, id: String, sourceUri: String?) {
        try {
            val existing = file(context, id)
            if (!existing.exists()) return
            val entry = read(existing) ?: return
            val cleanUri = sourceUri?.trim()?.takeIf { it.isNotBlank() }
            val updatedEntry = entry.copy(sourceUri = cleanUri)
            val written = write(context, updatedEntry)
            if (written != null) {
                upsertIndexEntry(context, updatedEntry.toSummary(written))
            }
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't update history entry sourceUri $id", e)
        }
    }

    internal fun upsertSummaryInList(current: List<Summary>, summary: Summary): List<Summary> =
        (current.filterNot { it.id == summary.id } + summary)
            .sortedByDescending { it.savedAtMs }

    internal fun removeSummariesFromList(current: List<Summary>, ids: Set<String>): List<Summary> =
        current.filterNot { it.id in ids }

    internal fun renameSummaryInList(current: List<Summary>, id: String, newName: String): List<Summary> =
        current.map { summary ->
            if (summary.id != id) {
                summary
            } else {
                summary.copy(fileName = newName.trim().ifBlank { summary.fileName })
            }
        }

    internal fun updateSummarySegmentsInList(
        current: List<Summary>,
        id: String,
        updatedSegments: List<TranscriptSegment>
    ): List<Summary> =
        current.map { summary ->
            if (summary.id != id) {
                summary
            } else {
                val newText = updatedSegments.format(TranscriptFormat.TXT)
                summary.copy(
                    preview = previewFromText(newText),
                    speakerCount = updatedSegments.uniqueSpeakers().size
                )
            }
        }

    internal fun updateSummaryColorizeInList(
        current: List<Summary>,
        id: String,
        colorize: Boolean
    ): List<Summary> =
        current.map { summary ->
            if (summary.id != id) {
                summary
            } else {
                summary.copy(colorizeSpeakerLabels = colorize)
            }
        }

    internal fun listHistoryFiles(directory: File): List<File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.toList()
            ?: emptyList()

    internal fun loadFromDir(directory: File): List<Entry> =
        listHistoryFiles(directory)
            .mapNotNull { file -> runCatching { read(file) }.getOrNull() }
            .sortedByDescending { it.savedAtMs }

    internal fun writeEntryToDir(directory: File, entry: Entry): File {
        val segments = JSONArray()
        entry.segments.forEach {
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
            .put(ID, entry.id)
            .put(SAVED_AT, entry.savedAtMs)
            .put(NAME, entry.fileName)
            .put(MODEL, entry.modelName.orEmpty())
            .put(TEXT, entry.text)
            .put(SEGMENTS, segments)
        if (entry.colorizeSpeakerLabels != null) {
            json.put(COLORIZE_SPEAKERS, entry.colorizeSpeakerLabels)
        }
        if (!entry.retainedAudioPath.isNullOrBlank()) {
            json.put(RETAINED_AUDIO_PATH, entry.retainedAudioPath)
        }
        if (!entry.sourceUri.isNullOrBlank()) {
            json.put(SOURCE_URI, entry.sourceUri)
        }
        val target = fileInDir(directory, entry.id)
        writeFileAtomically(target, json.toString())
        return target
    }

    internal fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val temp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(content.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Throwable) {
                    // Best-effort fsync for filesystems that do not support sync
                }
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun write(context: Context, entry: Entry): File? =
        try {
            writeEntryToDir(dir(context), entry)
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "Couldn't keep the transcript", e)
            null
        }

    private fun read(file: File): Entry? {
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
        return Entry(
            id = json.optString(ID).ifBlank { file.nameWithoutExtension },
            savedAtMs = json.optLong(SAVED_AT),
            fileName = json.optString(NAME),
            modelName = json.optString(MODEL).takeIf { it.isNotBlank() },
            text = text,
            segments = segments,
            colorizeSpeakerLabels = if (json.has(COLORIZE_SPEAKERS)) json.getBoolean(COLORIZE_SPEAKERS) else null,
            retainedAudioPath = json.optString(RETAINED_AUDIO_PATH).takeIf { it.isNotBlank() },
            sourceUri = json.optString(SOURCE_URI).takeIf { it.isNotBlank() }
        )
    }

    private fun readSummary(file: File): Summary? {
        val json = JSONObject(file.readText())
        val text = json.optString(TEXT)
        if (text.isBlank()) {
            return null
        }
        val array = json.optJSONArray(SEGMENTS) ?: JSONArray()
        val speakers = HashSet<String>()
        for (i in 0 until array.length()) {
            val speaker = array.getJSONObject(i).optString(SPEAKER).trim()
            if (speaker.isNotEmpty()) speakers.add(speaker)
        }
        return Summary(
            id = json.optString(ID).ifBlank { file.nameWithoutExtension },
            savedAtMs = json.optLong(SAVED_AT),
            fileName = json.optString(NAME),
            modelName = json.optString(MODEL).takeIf { it.isNotBlank() },
            preview = previewFromText(text),
            speakerCount = speakers.size,
            colorizeSpeakerLabels = if (json.has(COLORIZE_SPEAKERS)) json.getBoolean(COLORIZE_SPEAKERS) else null,
            fileLastModified = file.lastModified(),
            fileSize = file.length()
        )
    }

    private fun readTextOnly(file: File): String? {
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        return json.optString(TEXT).takeIf { it.isNotBlank() }
    }

    private fun Entry.toSummary(targetFile: File): Summary = Summary(
        id = id,
        savedAtMs = savedAtMs,
        fileName = fileName,
        modelName = modelName,
        preview = previewFromText(text),
        speakerCount = segments.uniqueSpeakers().size,
        colorizeSpeakerLabels = colorizeSpeakerLabels,
        fileLastModified = targetFile.lastModified(),
        fileSize = targetFile.length()
    )

    private fun previewFromText(text: String): String =
        text.replace(PREVIEW_WS_REGEX, " ").trim().take(PREVIEW_MAX_CHARS)

    private fun upsertIndexEntry(context: Context, summary: Summary) {
        synchronized(indexLock) {
            val idxFile = indexFile(context)
            val map = readIndexMap(idxFile).toMutableMap()
            map[summary.id] = summary
            writeIndexMap(idxFile, map.values.sortedByDescending { it.savedAtMs })
        }
    }

    private fun removeIndexEntry(context: Context, id: String) {
        synchronized(indexLock) {
            val idxFile = indexFile(context)
            if (!idxFile.isFile) return
            val map = readIndexMap(idxFile).toMutableMap()
            val removed = map.remove(id) != null
            if (removed) {
                writeIndexMap(idxFile, map.values.sortedByDescending { it.savedAtMs })
            }
        }
    }

    private fun readIndexMap(file: File): Map<String, Summary> = runCatching {
        if (!file.isFile) return emptyMap()
        val array = JSONArray(file.readText())
        val map = LinkedHashMap<String, Summary>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val id = obj.optString(ID)
            if (id.isBlank()) continue
            map[id] = Summary(
                id = id,
                savedAtMs = obj.optLong(SAVED_AT),
                fileName = obj.optString(NAME),
                modelName = obj.optString(MODEL).takeIf { it.isNotBlank() },
                preview = obj.optString(PREVIEW),
                speakerCount = obj.optInt(SPEAKER_COUNT, 0),
                colorizeSpeakerLabels = if (obj.has(COLORIZE_SPEAKERS)) obj.getBoolean(COLORIZE_SPEAKERS) else null,
                fileLastModified = obj.optLong(FILE_LAST_MODIFIED, 0L),
                fileSize = obj.optLong(FILE_SIZE, 0L)
            )
        }
        map
    }.getOrElse { emptyMap() }

    private fun writeIndexMap(file: File, summaries: List<Summary>) {
        runCatching {
            val array = JSONArray()
            summaries.forEach { s ->
                val obj = JSONObject()
                    .put(ID, s.id)
                    .put(SAVED_AT, s.savedAtMs)
                    .put(NAME, s.fileName)
                    .put(MODEL, s.modelName.orEmpty())
                    .put(PREVIEW, s.preview)
                    .put(SPEAKER_COUNT, s.speakerCount)
                    .put(FILE_LAST_MODIFIED, s.fileLastModified)
                    .put(FILE_SIZE, s.fileSize)
                if (s.colorizeSpeakerLabels != null) {
                    obj.put(COLORIZE_SPEAKERS, s.colorizeSpeakerLabels)
                }
                array.put(obj)
            }
            writeFileAtomically(file, array.toString())
        }.onFailure { e ->
            Log.w(LOG_TAG, "Couldn't write history index", e)
        }
    }

    private fun dir(context: Context) = File(context.filesDir, DIR)

    private fun indexFile(context: Context) = File(context.filesDir, INDEX_FILE)

    private fun file(context: Context, id: String) = fileInDir(dir(context), id)

    internal fun fileInDir(directory: File, id: String): File {
        val safeId = id.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .ifBlank { "entry" }
        return File(directory, "$safeId.json")
    }

    private const val LOG_TAG = "TranscriptHistory"
    private const val DIR = "history"
    private const val INDEX_FILE = "history_index.json"
    private const val ID = "id"
    private const val SAVED_AT = "savedAt"
    private const val NAME = "name"
    private const val MODEL = "model"
    private const val TEXT = "text"
    private const val SEGMENTS = "segments"
    private const val START = "start"
    private const val END = "end"
    private const val PARAGRAPH = "paragraph"
    private const val SPEAKER = "speaker"
    private const val COLORIZE_SPEAKERS = "colorizeSpeakerLabels"
    private const val RETAINED_AUDIO_PATH = "retainedAudioPath"
    private const val SOURCE_URI = "sourceUri"
    private const val WORDS = "words"
    private const val WORD_TEXT = "w"
    private const val WORD_START = "s"
    private const val WORD_END = "e"
    private const val PREVIEW = "preview"
    private const val SPEAKER_COUNT = "speakerCount"
    private const val FILE_LAST_MODIFIED = "fileLastModified"
    private const val FILE_SIZE = "fileSize"
    private const val PREVIEW_MAX_CHARS = 200
    private val PREVIEW_WS_REGEX = Regex("""\s+""")
}
