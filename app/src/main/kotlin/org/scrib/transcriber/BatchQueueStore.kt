package org.scrib.transcriber

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object BatchQueueStore {

    private const val LOG_TAG = "BatchQueueStore"
    private const val FILE_NAME = "batch_queue.json"

    internal fun normalizeStatusForRestore(
        status: BatchItemStatus,
        percent: Int,
        error: String?
    ): Triple<BatchItemStatus, Int, String?> =
        if (status == BatchItemStatus.PROCESSING) {
            Triple(BatchItemStatus.QUEUED, 0, null)
        } else {
            Triple(status, percent, error)
        }

    internal fun normalizeRestoredItems(items: List<BatchItem>): List<BatchItem> =
        items.map { item ->
            val (nextStatus, nextPercent, nextError) =
                normalizeStatusForRestore(item.status, item.percent, item.error)
            if (nextStatus != item.status || nextPercent != item.percent || nextError != item.error) {
                item.copy(status = nextStatus, percent = nextPercent, error = nextError)
            } else {
                item
            }
        }

    fun save(context: Context, items: List<BatchItem>) {
        val target = file(context)
        if (items.isEmpty()) {
            runCatching { target.delete() }
            return
        }
        try {
            val array = JSONArray()
            items.forEach { item ->
                val obj = JSONObject()
                    .put(ID, item.id)
                    .put(URI, item.uri.toString())
                    .put(FILE_NAME_KEY, item.fileName)
                    .put(STATUS, item.status.name)
                    .put(PERCENT, item.percent)
                if (!item.error.isNullOrEmpty()) {
                    obj.put(ERROR, item.error)
                }
                if (!item.resultText.isNullOrEmpty()) {
                    obj.put(RESULT_TEXT, item.resultText)
                }
                array.put(obj)
            }
            TranscriptHistory.writeFileAtomically(target, array.toString())
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Couldn't persist batch queue", t)
        }
    }

    fun load(context: Context): List<BatchItem> {
        val target = file(context)
        if (!target.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(target.readText())
            val list = ArrayList<BatchItem>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString(ID)
                val uriStr = obj.optString(URI)
                if (id.isBlank() || uriStr.isBlank()) continue
                val status = runCatching {
                    BatchItemStatus.valueOf(obj.optString(STATUS))
                }.getOrDefault(BatchItemStatus.QUEUED)
                list.add(
                    BatchItem(
                        id = id,
                        uri = Uri.parse(uriStr),
                        fileName = obj.optString(FILE_NAME_KEY).ifBlank { "audio" },
                        status = status,
                        percent = obj.optInt(PERCENT, 0),
                        error = obj.optString(ERROR).takeIf { it.isNotBlank() },
                        resultText = obj.optString(RESULT_TEXT).takeIf { it.isNotBlank() }
                    )
                )
            }
            normalizeRestoredItems(list)
        }.getOrElse {
            Log.w(LOG_TAG, "Couldn't restore batch queue", it)
            emptyList()
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private const val ID = "id"
    private const val URI = "uri"
    private const val FILE_NAME_KEY = "fileName"
    private const val STATUS = "status"
    private const val PERCENT = "percent"
    private const val ERROR = "error"
    private const val RESULT_TEXT = "resultText"
}
