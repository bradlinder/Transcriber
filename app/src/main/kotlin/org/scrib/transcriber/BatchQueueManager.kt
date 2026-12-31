package org.scrib.transcriber

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

enum class BatchItemStatus {
    QUEUED,
    PROCESSING,
    COMPLETED,
    FAILED,
    SKIPPED
}

data class BatchItem(
    val id: String,
    val uri: Uri,
    val fileName: String,
    val status: BatchItemStatus = BatchItemStatus.QUEUED,
    val percent: Int = 0,
    val error: String? = null,
    val resultText: String? = null,
    val segments: List<TranscriptSegment> = emptyList()
)

data class BatchBatchState(
    val running: Boolean = false,
    val items: List<BatchItem> = emptyList(),
    val currentIndex: Int = 0,
    val completedCount: Int = 0
)

object BatchQueueManager {

    private val _state = MutableStateFlow(BatchBatchState())
    val state: StateFlow<BatchBatchState> = _state.asStateFlow()

    internal val batchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeCancellation: CancellationToken? = null

    fun attachCancellation(token: CancellationToken?) {
        activeCancellation = token
    }

    fun cancel() {
        activeCancellation?.cancel()
        _state.update { it.copy(running = false) }
    }

    fun restore(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (_state.value.items.isEmpty() && !_state.value.running) {
            val restored = BatchQueueStore.load(app)
            if (restored.isNotEmpty()) {
                _state.value = BatchBatchState(
                    running = false,
                    items = restored,
                    completedCount = restored.count { it.status == BatchItemStatus.COMPLETED }
                )
            }
        }
    }

    private fun persist(items: List<BatchItem>) {
        val ctx = appContext ?: return
        val snapshot = items.toList()
        persistExecutor.execute {
            BatchQueueStore.save(ctx, snapshot)
        }
    }

    fun setItems(items: List<BatchItem>) {
        _state.update {
            BatchBatchState(
                items = items,
                completedCount = items.count { item -> item.status == BatchItemStatus.COMPLETED }
            )
        }
        persist(items)
    }

    fun removeItem(id: String) {
        var updatedSnapshot: List<BatchItem> = emptyList()
        _state.update { current ->
            val updated = current.items.filterNot { it.id == id }
            updatedSnapshot = updated
            current.copy(
                items = updated,
                completedCount = updated.count { it.status == BatchItemStatus.COMPLETED }
            )
        }
        persist(updatedSnapshot)
    }

    fun updateItemStatus(
        id: String,
        status: BatchItemStatus,
        percent: Int = 0,
        error: String? = null,
        resultText: String? = null,
        segments: List<TranscriptSegment> = emptyList()
    ) {
        var updatedSnapshot: List<BatchItem> = emptyList()
        _state.update { current ->
            val updated = current.items.map { item ->
                if (item.id == id) {
                    item.copy(
                        status = status,
                        percent = percent,
                        error = error,
                        resultText = resultText ?: item.resultText,
                        segments = if (segments.isNotEmpty()) segments else item.segments
                    )
                } else item
            }
            updatedSnapshot = updated
            val completed = updated.count { it.status == BatchItemStatus.COMPLETED }
            current.copy(items = updated, completedCount = completed)
        }
        persist(updatedSnapshot)
    }

    fun setRunning(running: Boolean) {
        _state.update { it.copy(running = running) }
    }

    fun setCurrentIndex(index: Int) {
        _state.update { it.copy(currentIndex = index) }
    }

    fun clear() {
        _state.value = BatchBatchState()
        val ctx = appContext ?: return
        persistExecutor.execute {
            BatchQueueStore.clear(ctx)
        }
    }
}
