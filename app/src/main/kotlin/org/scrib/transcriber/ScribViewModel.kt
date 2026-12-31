package org.scrib.transcriber

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class RowState { NotDownloaded, Downloading, Installed, Active, Failed }

data class ModelRow(
    val id: String,
    val name: String,
    val badge: String,
    val multilingual: Boolean,
    val sizeMb: Int,
    val tier: Int,
    val recommended: Boolean,
    val custom: Boolean,
    val state: RowState,
    val progress: Int,
    val pinned: Boolean = false
)

data class TranscriberUiState(
    val firstRun: Boolean,
    val activeName: String?,
    val standard: List<ModelRow>,
    val sherpaRows: List<ModelRow>,
    val sherpaBusy: Boolean,
    val custom: List<ModelRow>,
    val statusMsg: String,
    val statusError: Boolean,
    val liveStats: Boolean,
    val dictionaryEnabled: Boolean,
    val benchmarkRuns: List<BenchmarkRun>,
    val benchmarkBatch: BenchmarkBatchState,
    val benchmarkModelCount: Int,
    val history: List<TranscriptHistory.Summary>,
    val pinnedIds: Set<String>,
    val remoteHost: String?,
    val paragraphWordThreshold: Int = 70,
    val diarizationSensitivityKey: String = "normal",
    val expectedSpeakersKey: String = "auto",
    val appTheme: String = "system",
    val defaultExportFormat: String = "docx",
    val colorizeSpeakerLabels: Boolean = false,
    val allowExternalService: Boolean = false,
    val retainSourceAudio: Boolean = false,
    val retainedAudioBytes: Long = 0L,
    val autoMatchVoiceprints: Boolean = false,
    val voiceprints: List<VoiceprintStore.VoiceProfile> = emptyList()
)

// A take in progress: how long it has been running and the recent microphone levels the meter
// draws, newest last.
data class RecordingUi(val elapsedMs: Long, val levels: List<Float>, val isPaused: Boolean = false)

data class TranscribeUi(
    val fileName: String,
    val text: String,
    val running: Boolean,
    val error: String?,
    val sourceUri: Uri? = null,
    val modelName: String? = null,
    val metrics: TranscriptionMetrics = TranscriptionMetrics(),
    val segments: List<TranscriptSegment> = emptyList(),
    val format: TranscriptFormat = TranscriptFormat.DOCX,
    val percent: Int = -1,
    val etaMs: Long? = null,
    val wordThreshold: Int = 70,
    val showTimestamps: Boolean = true,
    val showSpeakers: Boolean = true,
    val colorizeSpeakerLabels: Boolean = false,
    val historyId: String? = null,
    val warning: String? = null,
    val retainedAudioPath: String? = null
) {
    val formatted: String get() = if (segments.isEmpty()) text else segments.format(format, wordThreshold, showTimestamps, showSpeakers)
}

class TranscriberViewModel(app: Application) : AndroidViewModel(app) {

    private data class Progress(val pct: Int, val model: WhisperModel?)

    private val downloads = ConcurrentHashMap<String, Progress>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val failed = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var statusMsg = ""
    @Volatile private var statusError = false
    @Volatile private var vadPct = -1
    @Volatile private var benchmarkBatch = BenchmarkBatchState()
    private var vadJob: Job? = null

    @Volatile private var sherpaBusy = false

    private val ctx get() = getApplication<Application>()
    private fun str(id: Int, vararg args: Any): String = ctx.getString(id, *args)

    private val _state = MutableStateFlow(TranscriberUiState(
        firstRun = false,
        activeName = null,
        standard = emptyList(),
        sherpaRows = emptyList(),
        sherpaBusy = false,
        custom = emptyList(),
        statusMsg = "",
        statusError = false,
        liveStats = true,
        dictionaryEnabled = false,
        benchmarkRuns = emptyList(),
        benchmarkBatch = BenchmarkBatchState(),
        benchmarkModelCount = 0,
        history = emptyList(),
        pinnedIds = emptySet(),
        remoteHost = null
    ))
    val state: StateFlow<TranscriberUiState> = _state

    @Volatile private var benchmarkRunsCache: List<BenchmarkRun> = emptyList()
    @Volatile private var retainedAudioBytesCache: Long = 0L
    @Volatile private var voiceprintsCache: List<VoiceprintStore.VoiceProfile> = emptyList()

    private fun refreshStorageCachesAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            val benchmarks = BenchmarkStore.load(ctx)
            val summaries = TranscriptHistory.loadSummaries(ctx)
            val retainedBytes = RetainedAudioStore.totalBytes(ctx)
            val voiceprints = VoiceprintStore.load(ctx)
            benchmarkRunsCache = benchmarks
            historyCache = summaries
            retainedAudioBytesCache = retainedBytes
            voiceprintsCache = voiceprints
            withContext(Dispatchers.Main) {
                push()
            }
        }
    }

    private fun push() { _state.value = build() }

    private fun build(): TranscriberUiState {
        val installed = if (BuildConfig.LOCAL_MODELS) {
            ModelManager.installedFileNames(ctx).toHashSet()
        } else {
            emptySet()
        }
        val active = ModelManager.activeFileName(ctx)
        val pinnedIds = ModelManager.pinnedModels(ctx)
        fun stateOf(f: String): RowState = when {
            downloads.containsKey(f) -> RowState.Downloading
            failed.contains(f) -> RowState.Failed
            installed.contains(f) -> if (f == active) RowState.Active else RowState.Installed
            else -> RowState.NotDownloaded
        }
        val standard = if (!BuildConfig.LOCAL_MODELS) emptyList() else ModelCatalog.MODELS.map { m ->
            ModelRow(
                id = m.fileName, name = m.displayName,
                badge = str(if (m.multilingual) R.string.badge_multilingual else R.string.badge_english_only),
                multilingual = m.multilingual,
                sizeMb = (m.approxBytes / 1_000_000).toInt(), tier = m.tier,
                recommended = m.recommended, custom = false,
                state = stateOf(m.fileName), progress = downloads[m.fileName]?.pct ?: 0,
                pinned = m.fileName in pinnedIds
            )
        }
        val customFiles = LinkedHashSet<String>()
        if (BuildConfig.LOCAL_MODELS) {
            customFiles.addAll(ModelManager.installedCustomFileNames(ctx))
            downloads.forEach { (f, p) -> if (p.model?.custom == true) customFiles.add(f) }
        }
        val custom = customFiles.map { f ->
            val multi = !ModelCatalog.isEnglishOnly(f)
            ModelRow(
                id = f, name = f.removePrefix("ggml-").removeSuffix(".bin").removeSuffix(".gguf"),
                badge = str(if (multi) R.string.badge_multilingual else R.string.badge_english_only),
                multilingual = multi, sizeMb = 0,
                tier = downloads[f]?.model?.tier ?: 3, recommended = false, custom = true,
                state = stateOf(f), progress = downloads[f]?.pct ?: 0,
                pinned = f in pinnedIds
            )
        }.toMutableList()
        ModelManager.externalModel(ctx)?.let { (name, _) ->
            val id = ModelManager.EXTERNAL_PREFIX + name
            custom.add(
                0,
                ModelRow(
                    id = id, name = name, badge = str(R.string.badge_external),
                    multilingual = !ModelCatalog.isEnglishOnly(name),
                    sizeMb = (ModelManager.externalModelSize(ctx) / 1_000_000).toInt(),
                    tier = 3, recommended = false, custom = false,
                    state = if (id == active) RowState.Active else RowState.Installed, progress = 0,
                    pinned = id in pinnedIds
                )
            )
        }
        val activeFriendly = ModelManager.activeDisplayName(ctx)
        val sherpaRows = (SherpaPlugins.plugin?.modelRows(ctx, active) ?: emptyList())
            .map { if (it.id in pinnedIds) it.copy(pinned = true) else it }
        val endpointReady = EndpointPlugins.plugin?.isActive(ctx) == true
        return TranscriberUiState(
            firstRun = !endpointReady && installed.isEmpty() && downloads.isEmpty() &&
                sherpaRows.isEmpty() && !sherpaBusy && ModelManager.externalModel(ctx) == null,
            activeName = activeFriendly, standard = standard, sherpaRows = sherpaRows, sherpaBusy = sherpaBusy, custom = custom,
            statusMsg = statusMsg, statusError = statusError,
            liveStats = ModelManager.liveStats(ctx),
            dictionaryEnabled = Dictionary.isEnabled(ctx),
            benchmarkRuns = benchmarkRunsCache,
            benchmarkBatch = benchmarkBatch,
            benchmarkModelCount = if (BuildConfig.LOCAL_MODELS) installed.size + sherpaRows.size else 0,
            history = historyCache.orEmpty(),
            pinnedIds = pinnedIds,
            remoteHost = EndpointPlugins.plugin
                ?.takeIf { it.isActive(ctx) }
                ?.host(ctx)
                ?.takeIf { it.isNotEmpty() },
            paragraphWordThreshold = ModelManager.paragraphWordThreshold(ctx),
            diarizationSensitivityKey = ModelManager.diarizationSensitivityKey(ctx),
            expectedSpeakersKey = ModelManager.expectedSpeakersKey(ctx),
            appTheme = ModelManager.appTheme(ctx),
            defaultExportFormat = ModelManager.defaultExportFormat(ctx),
            colorizeSpeakerLabels = ModelManager.colorizeSpeakerLabels(ctx),
            allowExternalService = ModelManager.allowExternalService(ctx),
            retainSourceAudio = ModelManager.retainSourceAudio(ctx),
            retainedAudioBytes = retainedAudioBytesCache,
            autoMatchVoiceprints = ModelManager.autoMatchVoiceprints(ctx),
            voiceprints = voiceprintsCache
        )
    }

    fun setAutoMatchVoiceprints(enabled: Boolean) {
        ModelManager.setAutoMatchVoiceprints(ctx, enabled)
        push()
    }

    fun renameVoiceprint(id: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            VoiceprintStore.rename(ctx, id, newName)
            voiceprintsCache = VoiceprintStore.load(ctx)
            withContext(Dispatchers.Main) { push() }
        }
    }

    fun deleteVoiceprint(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            VoiceprintStore.delete(ctx, id)
            voiceprintsCache = VoiceprintStore.load(ctx)
            withContext(Dispatchers.Main) { push() }
        }
    }

    fun enrollSpeakerVoiceprint(
        segments: List<TranscriptSegment>,
        speakerName: String,
        profileName: String,
        retainedAudioPath: String?,
        sourceUri: Uri?,
        sourceMediaName: String,
        onComplete: (Result<VoiceprintStore.VoiceProfile>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val source = RetainedAudioStore.resolveReadableAudio(ctx, retainedAudioPath, sourceUri)
                    ?: throw IllegalStateException("Source audio is unavailable to enroll this speaker.")
                val pfd = RetainedAudioStore.openFileDescriptor(ctx, source)
                    ?: throw IllegalStateException("Could not open source audio file.")
                val decoded = try {
                    AudioDecoder.decodeToPcm16kMono(pfd, CancellationToken(), ctx.cacheDir)
                } finally {
                    try { pfd.close() } catch (_: Throwable) {}
                }
                val (centroid, sampleCount) = decoded.use { audio ->
                    DiarizationEngine.extractSpeakerCentroid(ctx, audio, 16000, segments, speakerName)
                } ?: throw IllegalStateException("Could not extract voiceprint for $speakerName.")

                val hadProfiles = VoiceprintStore.load(ctx).isNotEmpty()
                val saved = VoiceprintStore.enrollOrUpdate(
                    context = ctx,
                    name = profileName,
                    vector = centroid,
                    sampleCount = sampleCount,
                    sourceMedia = sourceMediaName
                ) ?: throw IllegalStateException("Could not save voiceprint.")
                if (!hadProfiles) {
                    ModelManager.setAutoMatchVoiceprints(ctx, true)
                }
                saved
            }
            withContext(Dispatchers.Main) {
                result.onSuccess { profile ->
                    Toast.makeText(ctx, "Saved voiceprint for ${profile.name}", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(ctx, err.message ?: "Failed to save voiceprint", Toast.LENGTH_SHORT).show()
                }
                refreshStorageCachesAsync()
                onComplete(result)
            }
        }
    }

    fun setAllowExternalService(enabled: Boolean) {
        ModelManager.setAllowExternalService(ctx, enabled)
        push()
    }

    fun setRetainSourceAudio(enabled: Boolean) {
        ModelManager.setRetainSourceAudio(ctx, enabled)
        push()
    }

    fun clearRetainedAudio() {
        viewModelScope.launch(Dispatchers.IO) {
            RetainedAudioStore.clearAll(ctx)
            retainedAudioBytesCache = 0L
            withContext(Dispatchers.Main) {
                Toast.makeText(ctx, "Retained audio cleared.", Toast.LENGTH_SHORT).show()
                push()
            }
        }
    }

    fun rediarizeSegments(
        segments: List<TranscriptSegment>,
        retainedAudioPath: String?,
        sourceUri: Uri?,
        expectedSpeakersKey: String,
        sensitivityKey: String,
        onProgress: (Float) -> Unit,
        onComplete: (Result<List<TranscriptSegment>>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val source = RetainedAudioStore.resolveReadableAudio(ctx, retainedAudioPath, sourceUri)
                    ?: throw IllegalStateException("Source audio is no longer available for re-diarization.")
                val pfd = RetainedAudioStore.openFileDescriptor(ctx, source)
                    ?: throw IllegalStateException("Could not open source audio file.")
                val decoded = try {
                    AudioDecoder.decodeToPcm16kMono(pfd, CancellationToken(), ctx.cacheDir)
                } finally {
                    try { pfd.close() } catch (_: Throwable) {}
                }
                decoded.use { audio ->
                    DiarizationEngine.diarize(
                        context = ctx,
                        audio = audio,
                        sampleRate = 16000,
                        segments = segments,
                        expectedSpeakersKeyOverride = expectedSpeakersKey,
                        sensitivityKeyOverride = sensitivityKey,
                        onProgress = { prog ->
                            viewModelScope.launch(Dispatchers.Main) { onProgress(prog) }
                        }
                    ).scrubTranscript()
                }
            }
            withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun setColorizeSpeakerLabels(enabled: Boolean) {
        ModelManager.setColorizeSpeakerLabels(ctx, enabled)
        TranscriptionRun.toggleColorizeSpeakers(enabled)
        push()
    }

    fun setAppTheme(theme: String) {
        ModelManager.setAppTheme(ctx, theme)
        push()
    }

    fun setDefaultExportFormat(format: String) {
        ModelManager.setDefaultExportFormat(ctx, format)
        TranscriptionRun.setFormat(TranscriptFormat.fromString(format))
        push()
    }

    fun download(fileName: String) {
        val model = ModelCatalog.byFileName(fileName) ?: downloads[fileName]?.model ?: return
        startDownload(model)
    }

    fun importSherpa(
        displayName: String,
        modelType: String,
        languages: List<String>?,
        parts: Map<String, Uri>,
        completed: (Throwable?) -> Unit = {}
    ) {
        if (BenchmarkBatchGate.isActive) {
            completed(IllegalStateException("Benchmark is active"))
            return
        }
        val plugin = SherpaPlugins.plugin
        if (plugin == null) {
            completed(IllegalStateException("Sherpa support is unavailable"))
            return
        }
        if (sherpaBusy) {
            completed(IllegalStateException("Another model import is already running"))
            return
        }
        sherpaBusy = true
        statusMsg = ""; statusError = false
        push()
        viewModelScope.launch {
            var failure: Throwable? = null
            try {
                val id = withContext(Dispatchers.IO) {
                    plugin.importModel(ctx, displayName, modelType, languages, parts)
                }
                if (!ModelManager.hasActiveModel(ctx)) {
                    ModelManager.setActive(ctx, id)
                }
            } catch (e: Throwable) {
                failure = e
                statusMsg = e.message ?: "Sherpa import failed"
                statusError = true
            }
            sherpaBusy = false
            completed(failure)
            push()
        }
    }

    private fun startDownload(model: WhisperModel, activateOnComplete: Boolean = false, statusLabel: String? = null) {
        if (BenchmarkBatchGate.isActive) return
        val f = model.fileName
        if (downloads.containsKey(f)) return
        failed.remove(f)
        downloads[f] = Progress(0, model)
        if (statusLabel != null) { statusMsg = str(R.string.status_ellipsis, statusLabel); statusError = false }
        push()
        val job = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ModelManager.download(ctx, model,
                        onProgress = { done, total ->
                            val pct = if (total > 0) ((done * 100) / total).toInt() else -1
                            if (downloads[f]?.pct != pct) {
                                downloads[f] = Progress(pct, model)
                                if (statusLabel != null && pct >= 0) {
                                    statusMsg = str(R.string.status_pct, statusLabel, pct)
                                    statusError = false
                                }
                                push()
                            }
                        },
                        isCancelled = { !isActive })
                }
                downloads.remove(f); jobs.remove(f)
                if (activateOnComplete) ModelManager.setActive(ctx, f)
                if (statusLabel != null) { statusMsg = str(R.string.status_ready_active, model.displayName); statusError = false }
                push()
            } catch (e: ModelManager.CancelledDownloadException) {
                downloads.remove(f); jobs.remove(f)
                if (statusLabel != null) statusMsg = ""
                push()
            } catch (e: Throwable) {
                downloads.remove(f); jobs.remove(f); failed.add(f)
                statusMsg = str(R.string.status_download_failed_named, model.displayName)
                statusError = true
                push()
            }
        }
        jobs[f] = job
    }

    fun cancel(fileName: String) {
        jobs.remove(fileName)?.cancel()
        downloads.remove(fileName)
        push()
    }

    fun setLiveStats(enabled: Boolean) {
        if (BenchmarkBatchGate.isActive) return
        ModelManager.setLiveStats(ctx, enabled)
        push()
    }

    fun activate(fileName: String) {
        if (BenchmarkBatchGate.isActive) return
        ModelManager.setActive(ctx, fileName)
        releaseSwitchedAwayModel()
        statusMsg = ""; statusError = false
        push()
    }

    fun togglePinned(fileName: String) {
        ModelManager.togglePinned(ctx, fileName)
        push()
    }

    fun setParagraphWordThreshold(threshold: Int) {
        ModelManager.setParagraphWordThreshold(ctx, threshold)
        TranscriptionRun.setWordThreshold(threshold)
        push()
    }

    fun setDiarizationSensitivity(sensKey: String) {
        ModelManager.setDiarizationSensitivity(ctx, sensKey)
        push()
    }

    fun setExpectedSpeakers(key: String) {
        ModelManager.setExpectedSpeakers(ctx, key)
        push()
    }

    fun renameSpeaker(oldName: String, newName: String) {
        TranscriptionRun.renameSpeaker(oldName, newName)
        push()
    }

    fun renameSpeakerInstance(segmentIndex: Int, newName: String) {
        TranscriptionRun.renameSpeakerInstance(segmentIndex, newName)
        push()
    }

    fun deleteSpeakerLabel(segmentIndex: Int) {
        TranscriptionRun.deleteSpeakerLabel(segmentIndex)
        push()
    }

    fun insertSpeakerLabel(segmentIndex: Int, newSpeakerName: String) {
        TranscriptionRun.insertSpeakerLabel(segmentIndex, newSpeakerName)
        push()
    }

    fun insertSpeakerLabelAtTimestamp(timestampMs: Long, newSpeakerName: String) {
        TranscriptionRun.insertSpeakerLabelAtTimestamp(timestampMs, newSpeakerName)
        push()
    }

    fun replaceTextInstance(matchIndex: Int, findText: String, replaceText: String) {
        TranscriptionRun.replaceTextInstance(matchIndex, findText, replaceText)
        push()
    }

    fun replaceAllText(findText: String, replaceText: String) {
        TranscriptionRun.replaceAllText(findText, replaceText)
        push()
    }

    fun updateTurnBlockText(segmentIndex: Int, oldText: String, newText: String) {
        TranscriptionRun.updateTurnBlockText(segmentIndex, oldText, newText)
        push()
    }

    fun toggleTimestamps(enabled: Boolean) {
        TranscriptionRun.toggleTimestamps(enabled)
        push()
    }

    fun toggleSpeakers(enabled: Boolean) {
        TranscriptionRun.toggleSpeakers(enabled)
        push()
    }

    fun queueBatchItems(files: List<Pair<Uri, String>>) {
        val existing = BatchQueueManager.state.value.items
        val newItems = files.mapIndexed { idx, (uri, name) ->
            BatchItem(
                id = "${System.currentTimeMillis()}_$idx",
                uri = uri,
                fileName = name
            )
        }
        BatchQueueManager.setItems(existing + newItems)
    }

    fun startBatchProcessing() {
        val currentBatch = BatchQueueManager.state.value
        if (currentBatch.running || currentBatch.items.isEmpty()) return

        val batchCancel = CancellationToken()
        BatchQueueManager.attachCancellation(batchCancel)
        BatchQueueManager.setRunning(true)
        TranscriptionForegroundService.start(ctx)
        BatchQueueManager.batchScope.launch {
            try {
                val items = BatchQueueManager.state.value.items
                for ((idx, item) in items.withIndex()) {
                    if (batchCancel.isCancelled) break
                    if (item.status == BatchItemStatus.COMPLETED) continue

                    BatchQueueManager.setCurrentIndex(idx)
                    BatchQueueManager.updateItemStatus(item.id, BatchItemStatus.PROCESSING, percent = 5)

                    try {
                        val runResult = executeSingleBatchItem(item.id, item.uri, item.fileName)
                        if (batchCancel.isCancelled) break
                        if (runResult != null) {
                            BatchQueueManager.updateItemStatus(
                                item.id,
                                BatchItemStatus.COMPLETED,
                                percent = 100,
                                resultText = runResult.text,
                                segments = runResult.segments
                            )
                            TranscriptHistory.save(ctx, runResult)
                        } else {
                            BatchQueueManager.updateItemStatus(item.id, BatchItemStatus.FAILED, error = "Transcription failed")
                        }
                    } catch (e: Throwable) {
                        android.util.Log.e("ScribViewModel", "Batch item ${item.fileName} error: ${e.message}", e)
                        BatchQueueManager.updateItemStatus(item.id, BatchItemStatus.FAILED, error = e.message ?: "Failed")
                    }
                }
            } finally {
                BatchQueueManager.attachCancellation(null)
                BatchQueueManager.setRunning(false)
                refreshStorageCachesAsync()
                refreshActiveHistorySearch()
            }
        }
    }

    private suspend fun executeSingleBatchItem(itemId: String, uri: Uri, fileName: String): TranscribeUi? {
        val cancellation = CancellationToken()
        val decodedAudio = try {
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
                ?: throw RuntimeException("Cannot open file descriptor for $uri")
            try {
                AudioDecoder.decodeToPcm16kMono(pfd, cancellation, ctx.cacheDir)
            } finally {
                try { pfd.close() } catch (_: Throwable) {}
            }
        } catch (e: Throwable) {
            android.util.Log.e("ScribViewModel", "Single batch decode error for $fileName: ${e.message}", e)
            return null
        }

        try {
            val rawSegments = try {
                TranscriptionEngine.get(ctx).transcribeDecodedToSegments(
                    decodedAudio, "", cancellation,
                    onProgress = { pct ->
                        val scaledPct = (pct * 0.65f).toInt()
                        BatchQueueManager.updateItemStatus(itemId, BatchItemStatus.PROCESSING, percent = scaledPct)
                    },
                    onPartial = {},
                    checkpointKey = "${uri}|$fileName"
                )
            } catch (e: Throwable) {
                android.util.Log.e("ScribViewModel", "Single batch ASR error for $fileName: ${e.message}", e)
                return null
            }

            if (rawSegments.isEmpty()) {
                return TranscribeUi(
                    fileName = fileName,
                    text = "",
                    running = false,
                    error = null,
                    metrics = TranscriptionMetrics(),
                    segments = emptyList(),
                    format = TranscriptFormat.fromString(ModelManager.defaultExportFormat(ctx)),
                    percent = 100,
                    warning = decodedAudio.decodeWarning
                )
            }

            val segments = try {
                DiarizationEngine.diarize(ctx, decodedAudio, 16000, rawSegments) { prog ->
                    val scaledPct = 65 + (prog * 30).toInt().coerceIn(0, 30)
                    BatchQueueManager.updateItemStatus(itemId, BatchItemStatus.PROCESSING, percent = scaledPct)
                }
            } catch (e: Throwable) {
                android.util.Log.e("ScribViewModel", "Batch diarization error for $fileName: ${e.message}", e)
                rawSegments
            }

            val wordThreshold = ModelManager.paragraphWordThreshold(ctx)
            val format = TranscriptFormat.fromString(ModelManager.defaultExportFormat(ctx))
            val formatted = segments.format(format, wordThreshold, showTimestamps = true, showSpeakers = true)
            val retainedPath = if (ModelManager.retainSourceAudio(ctx)) {
                RetainedAudioStore.retainFromUri(ctx, uri, fileName, key = "batch-$itemId")
            } else {
                null
            }

            return TranscribeUi(
                fileName = fileName,
                text = formatted,
                running = false,
                error = null,
                warning = decodedAudio.decodeWarning,
                metrics = TranscriptionMetrics(),
                segments = segments,
                format = format,
                percent = 100,
                retainedAudioPath = retainedPath
            )
        } finally {
            try { decodedAudio.close() } catch (_: Throwable) {}
        }
    }

    // Releasing blocks behind a running transcription, so it cannot happen on the main thread.
    private fun releaseSwitchedAwayModel() {
        viewModelScope.launch(Dispatchers.IO) { TranscriptionEngine.releaseAll(ctx) }
    }

    fun setupForLanguage(language: LanguageOption) {
        if (BenchmarkBatchGate.isActive) return
        val f = language.recommendedFileName
        val model = ModelCatalog.byFileName(f) ?: return
        val langName = str(language.nameRes)
        if (ModelManager.installedFileNames(ctx).contains(f)) {
            ModelManager.setActive(ctx, f)
            releaseSwitchedAwayModel()
            statusMsg = str(R.string.status_lang_ready_active, langName, model.displayName)
            statusError = false
            push()
        } else {
            startDownload(
                model, activateOnComplete = true,
                statusLabel = str(R.string.status_lang_downloading, langName, model.displayName)
            )
        }
    }

    fun delete(fileName: String) {
        if (BenchmarkBatchGate.isActive) return
        if (SherpaPlugins.plugin?.deleteModel(ctx, fileName) == true) {
            push()
            return
        }
        ModelManager.delete(ctx, fileName)
        failed.remove(fileName)
        push()
    }

    fun refresh() {
        push()
        refreshStorageCachesAsync()
    }

    fun addCustom(url: String) {
        if (BenchmarkBatchGate.isActive) return
        val model = try {
            ModelManager.customModelFromUrl(url)
        } catch (e: Exception) {
            statusMsg = str(R.string.status_invalid_link); statusError = true; push(); return
        }
        statusMsg = str(R.string.status_fetching_from, hostOf(model.url))
        statusError = false
        startDownload(model)
    }

    fun importModel(uri: Uri, suggestedName: String?) {
        if (BenchmarkBatchGate.isActive) return
        statusMsg = str(R.string.status_importing); statusError = false; push()
        viewModelScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { ModelManager.importFromUri(ctx, uri, suggestedName) }
                statusMsg = str(R.string.status_imported, name); statusError = false
            } catch (e: Throwable) {
                statusMsg = str(R.string.status_import_failed, e.message ?: ""); statusError = true
            }
            push()
        }
    }

    fun importExternalModel(uri: Uri, suggestedName: String?) {
        if (BenchmarkBatchGate.isActive) return
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { ModelManager.useSharedModel(ctx, uri, suggestedName) }
                releaseSwitchedAwayModel()
                statusMsg = if (result.inPlace) {
                    str(R.string.status_external_active, result.name)
                } else {
                    str(R.string.status_imported, result.name)
                }
                statusError = false
            } catch (e: Throwable) {
                statusMsg = str(R.string.status_import_failed, e.message ?: ""); statusError = true
            }
            push()
        }
    }

    fun selfTest() {
        if (BenchmarkBatchGate.isActive) return
        SherpaPlugins.plugin?.selfTestNotice(ctx)?.let {
            statusMsg = it
            statusError = false; push(); return
        }
        val local = LocalModelsPlugins.plugin ?: return
        statusMsg = str(R.string.status_running_selftest); statusError = false; push()
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { local.selfTest(ctx) }
            statusMsg = result.message; statusError = result.failed
            push()
        }
    }

    private fun hostOf(url: String): String = try {
        Uri.parse(url).host ?: "huggingface.co"
    } catch (e: Exception) {
        "huggingface.co"
    }

    // The run itself lives outside the view model so that leaving the app cannot take it down.
    val transcription: StateFlow<TranscribeUi?> = TranscriptionRun.state
    private var lastAutoSavedRunKey: String? = null

    init {
        TranscriptionRun.restore(ctx)
        push()
        refreshStorageCachesAsync()
        viewModelScope.launch(Dispatchers.IO) {
            BatchQueueManager.restore(ctx)
            TranscriptionCheckpoint.pruneStale(ctx)
        }
        viewModelScope.launch {
            BenchmarkStore.revisions.collect { refreshStorageCachesAsync() }
        }
        viewModelScope.launch {
            BenchmarkRunner.state.collect {
                benchmarkBatch = it
                push()
            }
        }
        viewModelScope.launch {
            TranscriptionRun.state.collect { current ->
                if (current != null && !current.running && current.error == null && current.text.isNotBlank() && current.percent == 100) {
                    val key = "${current.fileName}_${current.segments.size}_${current.text.length}"
                    if (key != lastAutoSavedRunKey) {
                        lastAutoSavedRunKey = key
                        withContext(Dispatchers.IO) {
                            val savedEntry = TranscriptHistory.save(ctx, current)
                            TranscriptionRun.setHistoryId(savedEntry.id)
                            historyCache = null
                        }
                        refreshActiveHistorySearch()
                        push()
                    }
                }
            }
        }
    }

    fun transcribeFile(uri: Uri, displayName: String?) {
        TranscriptionRun.start(ctx, uri, displayName ?: "audio", source = uri)
    }

    fun benchmarkFile(uri: Uri, displayName: String?) {
        BenchmarkRunner.start(ctx, uri, displayName ?: "audio")
    }

    fun cancelBenchmark() {
        BenchmarkRunner.cancel()
    }

    fun setTranscriptFormat(format: TranscriptFormat) {
        TranscriptionRun.setFormat(format)
    }

    fun exportTranscriptFile(
        uri: Uri,
        fileName: String,
        segments: List<TranscriptSegment>,
        format: TranscriptFormat,
        showTimestamps: Boolean = true,
        showSpeakers: Boolean = true,
        colorSpeakers: Boolean = false,
        fallbackText: String = ""
    ) {
        val wordThreshold = ModelManager.paragraphWordThreshold(ctx)
        viewModelScope.launch(Dispatchers.IO) {
            AudioDecoder.cleanStaleTempFiles(ctx.cacheDir)
            val ok = try {
                if (format == TranscriptFormat.DOCX) {
                    val tempFile = File.createTempFile("temp_export_", ".docx", ctx.cacheDir)
                    DocxExporter.exportToDocx(tempFile, fileName, segments, wordThreshold, showTimestamps, showSpeakers, colorSpeakers)
                    ctx.contentResolver.openOutputStream(uri, "w")?.use { out ->
                        tempFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    tempFile.delete()
                    true
                } else {
                    val text = if (segments.isNotEmpty()) {
                        segments.format(format, wordThreshold, showTimestamps, showSpeakers)
                    } else fallbackText
                    writeText(uri, text, "wt")
                    true
                }
            } catch (e: Throwable) {
                if (format == TranscriptFormat.DOCX) {
                    false
                } else {
                    try {
                        val text = if (segments.isNotEmpty()) {
                            segments.format(format, wordThreshold, showTimestamps, showSpeakers)
                        } else fallbackText
                        writeText(uri, text, "w")
                        true
                    } catch (e2: Throwable) {
                        false
                    }
                }
            }
            withContext(Dispatchers.Main) {
                val msg = if (ok) R.string.transcript_saved else R.string.transcript_save_failed
                Toast.makeText(ctx, str(msg), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun saveTranscript(uri: Uri) {
        val t = transcription.value ?: return
        exportTranscriptFile(
            uri = uri,
            fileName = t.fileName,
            segments = t.segments,
            format = t.format,
            showTimestamps = t.showTimestamps,
            showSpeakers = t.showSpeakers,
            colorSpeakers = t.colorizeSpeakerLabels,
            fallbackText = t.formatted
        )
    }

    fun toggleTranscriptColorizeSpeakers(enabled: Boolean) {
        TranscriptionRun.toggleColorizeSpeakers(enabled)
    }

    fun updateHistoryEntry(id: String, updatedSegments: List<TranscriptSegment>) {
        viewModelScope.launch(Dispatchers.IO) {
            TranscriptHistory.updateEntry(ctx, id, updatedSegments)
            val refreshed = if (_openedHistoryEntry.value?.id == id) {
                TranscriptHistory.loadEntry(ctx, id)
            } else {
                null
            }
            historyCache = null
            withContext(Dispatchers.Main) {
                if (_openedHistoryEntry.value?.id == id && refreshed != null) {
                    _openedHistoryEntry.value = refreshed
                }
                refreshActiveHistorySearch()
                push()
            }
        }
    }

    fun updateHistoryEntryColorize(id: String, colorize: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            TranscriptHistory.updateColorize(ctx, id, colorize)
            val refreshed = if (_openedHistoryEntry.value?.id == id) {
                TranscriptHistory.loadEntry(ctx, id)
            } else {
                null
            }
            historyCache = null
            withContext(Dispatchers.Main) {
                if (_openedHistoryEntry.value?.id == id && refreshed != null) {
                    _openedHistoryEntry.value = refreshed
                }
                push()
            }
        }
    }

    fun saveTextToUri(uri: Uri, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                writeText(uri, text, "wt")
                true
            } catch (e: Throwable) {
                try {
                    writeText(uri, text, "w")
                    true
                } catch (e2: Throwable) {
                    false
                }
            }
            withContext(Dispatchers.Main) {
                val msg = if (ok) R.string.transcript_saved else R.string.transcript_save_failed
                Toast.makeText(ctx, str(msg), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun writeText(uri: Uri, text: String, mode: String) {
        val out = ctx.contentResolver.openOutputStream(uri, mode)
            ?: throw RuntimeException("Can't open $uri")
        out.bufferedWriter().use { it.write(text) }
    }

    fun cancelTranscription() {
        TranscriptionRun.cancel(ctx)
    }

    fun dismissTranscription() {
        TranscriptionRun.dismiss(ctx)
    }

    private var historyCache: List<TranscriptHistory.Summary>? = null

    private fun history(): List<TranscriptHistory.Summary> =
        historyCache ?: TranscriptHistory.loadSummaries(ctx).also { historyCache = it }

    private val _openedHistoryEntry = MutableStateFlow<TranscriptHistory.Entry?>(null)
    val openedHistoryEntry: StateFlow<TranscriptHistory.Entry?> = _openedHistoryEntry

    private val _historySearchQuery = MutableStateFlow("")
    val historySearchQuery: StateFlow<String> = _historySearchQuery

    private val _historySearchResults = MutableStateFlow<List<TranscriptHistory.SearchMatch>?>(null)
    val historySearchResults: StateFlow<List<TranscriptHistory.SearchMatch>?> = _historySearchResults

    private val _historySearchBusy = MutableStateFlow(false)
    val historySearchBusy: StateFlow<Boolean> = _historySearchBusy

    private var historySearchJob: Job? = null

    fun openHistoryEntry(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = TranscriptHistory.loadEntry(ctx, id)
            withContext(Dispatchers.Main) {
                _openedHistoryEntry.value = loaded
            }
        }
    }

    fun closeHistoryEntry() {
        _openedHistoryEntry.value = null
    }

    fun searchHistory(query: String) {
        _historySearchQuery.value = query
        historySearchJob?.cancel()
        if (query.isBlank()) {
            _historySearchResults.value = null
            _historySearchBusy.value = false
            return
        }
        _historySearchBusy.value = true
        historySearchJob = viewModelScope.launch {
            delay(150L)
            val summaries = withContext(Dispatchers.IO) { history() }
            val matches = withContext(Dispatchers.IO) {
                TranscriptHistory.searchSummaries(ctx, summaries, query)
            }
            if (isActive) {
                _historySearchResults.value = matches
                _historySearchBusy.value = false
            }
        }
    }

    private fun refreshActiveHistorySearch() {
        val currentQuery = _historySearchQuery.value
        if (currentQuery.isNotBlank()) {
            searchHistory(currentQuery)
        }
    }

    fun loadEntriesForShare(ids: Set<String>, onLoaded: (String) -> Unit) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val orderedIds = history().map { it.id }.filter { it in ids }
            val parts = ArrayList<String>(orderedIds.size)
            for (id in orderedIds) {
                val entry = TranscriptHistory.loadEntry(ctx, id) ?: continue
                parts.add("--- ${entry.fileName} ---\n\n${entry.text}")
            }
            if (parts.isNotEmpty()) {
                val combined = parts.joinToString("\n\n" + "=".repeat(40) + "\n\n")
                withContext(Dispatchers.Main) {
                    onLoaded(combined)
                }
            }
        }
    }

    fun exportHistoryEntriesToZip(ids: Set<String>, uri: Uri) {
        if (ids.isEmpty()) return
        val format = TranscriptFormat.fromString(ModelManager.defaultExportFormat(ctx))
        val wordThreshold = ModelManager.paragraphWordThreshold(ctx)
        val colorSpeakers = ModelManager.colorizeSpeakerLabels(ctx)
        viewModelScope.launch(Dispatchers.IO) {
            AudioDecoder.cleanStaleTempFiles(ctx.cacheDir)
            var exportedCount = 0
            val ok = try {
                val orderedIds = history().map { it.id }.filter { it in ids }
                val usedNames = HashSet<String>()
                val outStream = ctx.contentResolver.openOutputStream(uri, "w")
                    ?: throw RuntimeException("Can't open $uri")
                java.util.zip.ZipOutputStream(outStream.buffered()).use { zip ->
                    for (id in orderedIds) {
                        val entry = TranscriptHistory.loadEntry(ctx, id) ?: continue
                        val zipEntryName = uniqueZipEntryName(entry.fileName, format.extension, usedNames)
                        zip.putNextEntry(java.util.zip.ZipEntry(zipEntryName))
                        if (format == TranscriptFormat.DOCX) {
                            val tempFile = File.createTempFile("temp_zip_export_", ".docx", ctx.cacheDir)
                            try {
                                DocxExporter.exportToDocx(
                                    tempFile,
                                    entry.fileName,
                                    entry.segments,
                                    wordThreshold,
                                    showTimestamps = true,
                                    showSpeakers = true,
                                    colorSpeakers = entry.colorizeSpeakerLabels ?: colorSpeakers
                                )
                                tempFile.inputStream().use { input -> input.copyTo(zip) }
                            } finally {
                                tempFile.delete()
                            }
                        } else {
                            val text = if (entry.segments.isNotEmpty()) {
                                entry.segments.format(format, wordThreshold, showTimestamps = true, showSpeakers = true)
                            } else {
                                entry.text
                            }
                            zip.write(text.toByteArray(Charsets.UTF_8))
                        }
                        zip.closeEntry()
                        exportedCount++
                    }
                }
                exportedCount > 0
            } catch (e: Throwable) {
                android.util.Log.e("ScribViewModel", "Batch zip export failed", e)
                false
            }
            withContext(Dispatchers.Main) {
                val msg = if (ok) {
                    "Exported $exportedCount transcript${if (exportedCount == 1) "" else "s"}."
                } else {
                    str(R.string.transcript_save_failed)
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun uniqueZipEntryName(rawName: String, extension: String, usedNames: MutableSet<String>): String {
        val base = rawName.trim()
            .replace(Regex("""[\\/:*?"<>|]+"""), "_")
            .ifBlank { "transcript" }
        val ext = if (extension.startsWith(".")) extension else ".$extension"
        val cleanBase = if (base.endsWith(ext, ignoreCase = true)) base.dropLast(ext.length) else base
        var candidate = "$cleanBase$ext"
        var index = 2
        while (!usedNames.add(candidate.lowercase(Locale.ROOT))) {
            candidate = "$cleanBase ($index)$ext"
            index++
        }
        return candidate
    }

    fun saveTranscriptToHistory() {
        val transcript = transcription.value ?: return
        if (transcript.running || transcript.error != null || transcript.text.isBlank()) return
        dismissTranscription()
        viewModelScope.launch(Dispatchers.IO) {
            val savedEntry = TranscriptHistory.save(ctx, transcript)
            TranscriptionRun.setHistoryId(savedEntry.id)
            historyCache = null
            withContext(Dispatchers.Main) {
                refreshActiveHistorySearch()
                toast(R.string.history_saved)
                push()
            }
        }
    }

    fun deleteHistoryEntry(id: String) {
        if (_openedHistoryEntry.value?.id == id) {
            _openedHistoryEntry.value = null
        }
        viewModelScope.launch(Dispatchers.IO) {
            TranscriptHistory.delete(ctx, id)
            historyCache = TranscriptHistory.loadSummaries(ctx)
            retainedAudioBytesCache = RetainedAudioStore.totalBytes(ctx)
            withContext(Dispatchers.Main) {
                refreshActiveHistorySearch()
                push()
            }
        }
    }

    fun deleteHistoryEntries(ids: Set<String>) {
        if (_openedHistoryEntry.value?.id in ids) {
            _openedHistoryEntry.value = null
        }
        viewModelScope.launch(Dispatchers.IO) {
            ids.forEach { TranscriptHistory.delete(ctx, it) }
            historyCache = null
            withContext(Dispatchers.Main) {
                refreshActiveHistorySearch()
                push()
            }
        }
    }

    fun renameHistoryEntry(id: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            TranscriptHistory.renameEntry(ctx, id, newName)
            val refreshed = if (_openedHistoryEntry.value?.id == id) {
                TranscriptHistory.loadEntry(ctx, id)
            } else {
                null
            }
            historyCache = null
            withContext(Dispatchers.Main) {
                if (_openedHistoryEntry.value?.id == id && refreshed != null) {
                    _openedHistoryEntry.value = refreshed
                }
                refreshActiveHistorySearch()
                push()
            }
        }
    }

    fun saveHistoryEntryToFile(id: String, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val text = TranscriptHistory.loadEntry(ctx, id)?.text ?: return@launch
            val ok = try {
                writeText(uri, text, "wt")
                true
            } catch (e: Throwable) {
                try {
                    writeText(uri, text, "w")
                    true
                } catch (e2: Throwable) {
                    false
                }
            }
            withContext(Dispatchers.Main) {
                val msg = if (ok) R.string.transcript_saved else R.string.transcript_save_failed
                Toast.makeText(ctx, str(msg), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val recorder = VoiceRecorder(ctx)
    private val recordingTimer = RecordingTimer { SystemClock.elapsedRealtime() }

    private val _recording = MutableStateFlow<RecordingUi?>(null)
    val recording: StateFlow<RecordingUi?> = _recording

    private var recordJob: Job? = null
    private var recordFile: File? = null

    fun startRecording() {
        if (_recording.value != null || TranscriptionRun.running || BenchmarkBatchGate.isActive) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast(R.string.record_denied); return
        }
        val file = File(recordingsDir(), str(R.string.record_name, stamp()) + RECORDING_EXTENSION)
        try {
            recorder.start(file)
        } catch (e: Throwable) {
            toast(R.string.record_failed); return
        }
        recordFile = file
        recordingTimer.start()
        _recording.value = RecordingUi(0L, emptyList(), isPaused = false)
        recordJob = viewModelScope.launch {
            while (true) {
                delay(LEVEL_INTERVAL_MS)
                val current = _recording.value ?: break
                if (current.isPaused) continue
                val level = recorder.level()
                _recording.value = current.copy(
                    elapsedMs = recordingTimer.elapsedMs(),
                    levels = (current.levels + level).takeLast(LEVEL_HISTORY)
                )
            }
        }
    }

    fun pauseRecording() {
        val current = _recording.value ?: return
        if (current.isPaused) return
        if (!recorder.pause()) {
            toast(R.string.record_pause_failed)
            return
        }
        recordingTimer.pause()
        _recording.value = current.copy(
            elapsedMs = recordingTimer.elapsedMs(),
            isPaused = true
        )
    }

    fun resumeRecording() {
        val current = _recording.value ?: return
        if (!current.isPaused) return
        if (!recorder.resume()) {
            toast(R.string.record_resume_failed)
            return
        }
        recordingTimer.resume()
        _recording.value = current.copy(
            elapsedMs = recordingTimer.elapsedMs(),
            isPaused = false
        )
    }

    // Stopping hands the take straight to transcription — that is the only reason it was recorded.
    fun stopRecording() {
        val file = endRecording() ?: return
        if (!recorder.stop() || file.length() == 0L) {
            file.delete()
            toast(R.string.record_empty); return
        }
        TranscriptionRun.start(ctx, Uri.fromFile(file), file.nameWithoutExtension, source = null) { file.delete() }
    }

    fun cancelRecording() {
        val file = endRecording() ?: return
        recorder.stop()
        file.delete()
    }

    private fun endRecording(): File? {
        recordJob?.cancel()
        recordJob = null
        recordingTimer.reset()
        _recording.value = null
        val file = recordFile
        recordFile = null
        return file
    }

    // Nothing is kept between runs: a leftover here is from a take whose process died mid-recording.
    private fun recordingsDir(): File {
        val dir = File(ctx.cacheDir, "recordings")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        return dir
    }

    private fun stamp(): String = SimpleDateFormat(STAMP_PATTERN, Locale.ROOT).format(Date())

    // The status box sits far below the record button; a take that never started has to say so
    // where the user is looking.
    private fun toast(id: Int) = Toast.makeText(ctx, str(id), Toast.LENGTH_SHORT).show()

    override fun onCleared() {
        super.onCleared()
        cancelRecording()
    }

    private companion object {
        const val LEVEL_INTERVAL_MS = 100L
        const val LEVEL_HISTORY = 28
        const val RECORDING_EXTENSION = ".m4a"

        // Doubles as the name on screen and on the saved transcript, so no colon and no dot.
        const val STAMP_PATTERN = "yyyy-MM-dd HH-mm"
    }
}
