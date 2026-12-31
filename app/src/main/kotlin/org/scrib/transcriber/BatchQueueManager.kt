package org.scrib.transcriber

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

    @Volatile
    private var appContext: Context? = null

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
        appContext?.let { BatchQueueStore.save(it, items) }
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
        appContext?.let { BatchQueueStore.clear(it) }
    }
}
