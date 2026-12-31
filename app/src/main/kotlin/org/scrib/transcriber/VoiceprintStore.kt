package org.scrib.transcriber

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

object VoiceprintStore {

    private const val LOG_TAG = "VoiceprintStore"
    private const val FILE_NAME = "voice_profiles.json"
    private const val SCHEMA_VERSION = 1

    const val MODEL_ID = "wespeaker_campp_512"
    const val DEFAULT_MATCH_THRESHOLD = 0.55f
    const val DEFAULT_MATCH_MARGIN = 0.05f

    data class VoiceProfile(
        val id: String,
        val name: String,
        val model: String = MODEL_ID,
        val vector: FloatArray,
        val sampleCount: Int = 1,
        val createdAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis(),
        val notes: String = "",
        val sourceMedia: String = ""
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is VoiceProfile) return false
            return id == other.id &&
                name == other.name &&
                model == other.model &&
                sampleCount == other.sampleCount &&
                vector.contentEquals(other.vector)
        }

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + name.hashCode()
            result = 31 * result + model.hashCode()
            result = 31 * result + sampleCount
            result = 31 * result + vector.contentHashCode()
            return result
        }
    }

    fun l2Normalize(vec: FloatArray): FloatArray? {
        if (vec.isEmpty()) return null
        var sumSq = 0.0
        for (v in vec) {
            sumSq += (v * v).toDouble()
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-12f || !norm.isFinite()) return null
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    fun blendVectors(
        existing: FloatArray,
        existingWeight: Int,
        incoming: FloatArray,
        incomingWeight: Int
    ): FloatArray? {
        if (existing.isEmpty() || existing.size != incoming.size) return null
        val w1 = existingWeight.coerceAtLeast(1).toFloat()
        val w2 = incomingWeight.coerceAtLeast(1).toFloat()
        val blended = FloatArray(existing.size) { i ->
            (existing[i] * w1 + incoming[i] * w2) / (w1 + w2)
        }
        return l2Normalize(blended)
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += (a[i] * b[i]).toDouble()
            normA += (a[i] * a[i]).toDouble()
            normB += (b[i] * b[i]).toDouble()
        }
        val denom = sqrt(normA * normB).toFloat()
        return if (denom <= 1e-12f || !denom.isFinite()) 0f else (dot / denom).toFloat()
    }

    /**
     * Threshold- and margin-gated greedy 1-to-1 matching of cluster centroids to enrolled profiles.
     * Profiles from a different embedding model (e.g. RTVS3 ResNet34 256-d) are safely ignored.
     */
    fun matchClustersToProfiles(
        centroids: Map<Int, FloatArray>,
        profiles: List<VoiceProfile>,
        minSimilarity: Float = DEFAULT_MATCH_THRESHOLD,
        minMargin: Float = DEFAULT_MATCH_MARGIN,
        expectedModel: String = MODEL_ID
    ): Map<Int, String> {
        if (centroids.isEmpty() || profiles.isEmpty()) return emptyMap()
        val compatible = profiles.filter { it.model == expectedModel && it.vector.isNotEmpty() }
        if (compatible.isEmpty()) return emptyMap()

        data class Candidate(
            val clusterId: Int,
            val profileId: String,
            val profileName: String,
            val similarity: Float
        )

        val candidates = ArrayList<Candidate>()
        for ((clusterId, centroid) in centroids) {
            val matchingDim = compatible.filter { it.vector.size == centroid.size }
            if (matchingDim.isEmpty()) continue
            val scored = matchingDim
                .map { profile -> profile to cosineSimilarity(centroid, profile.vector) }
                .sortedByDescending { it.second }
            val (bestProfile, bestSim) = scored[0]
            if (bestSim < minSimilarity) continue
            if (scored.size >= 2) {
                val secondSim = scored[1].second
                if (bestSim - secondSim < minMargin) continue
            }
            candidates.add(Candidate(clusterId, bestProfile.id, bestProfile.name, bestSim))
        }

        val assignedClusters = HashSet<Int>()
        val assignedProfiles = HashSet<String>()
        val result = LinkedHashMap<Int, String>()
        for (candidate in candidates.sortedByDescending { it.similarity }) {
            if (candidate.clusterId in assignedClusters || candidate.profileId in assignedProfiles) {
                continue
            }
            assignedClusters.add(candidate.clusterId)
            assignedProfiles.add(candidate.profileId)
            result[candidate.clusterId] = candidate.profileName
        }
        return result
    }

    private val storeLock = Any()

    fun load(context: Context): List<VoiceProfile> = synchronized(storeLock) {
        readProfiles(file(context)).sortedBy { it.name.lowercase() }
    }

    fun enrollOrUpdate(
        context: Context,
        name: String,
        vector: FloatArray,
        sampleCount: Int = 1,
        sourceMedia: String = ""
    ): VoiceProfile? = synchronized(storeLock) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null
        val normVec = l2Normalize(vector) ?: return null
        val now = System.currentTimeMillis()
        val existingList = readProfiles(file(context)).toMutableList()
        val matchIdx = existingList.indexOfFirst {
            it.model == MODEL_ID && it.name.equals(cleanName, ignoreCase = true)
        }
        val saved = if (matchIdx >= 0) {
            val existing = existingList[matchIdx]
            val blended = blendVectors(existing.vector, existing.sampleCount, normVec, sampleCount) ?: normVec
            existing.copy(
                name = cleanName,
                vector = blended,
                sampleCount = existing.sampleCount + sampleCount.coerceAtLeast(1),
                updatedAtMs = now,
                sourceMedia = sourceMedia.ifBlank { existing.sourceMedia }
            ).also { existingList[matchIdx] = it }
        } else {
            VoiceProfile(
                id = "spk_${now.toString(36)}_${(100..999).random()}",
                name = cleanName,
                model = MODEL_ID,
                vector = normVec,
                sampleCount = sampleCount.coerceAtLeast(1),
                createdAtMs = now,
                updatedAtMs = now,
                sourceMedia = sourceMedia
            ).also { existingList.add(it) }
        }
        writeProfiles(file(context), existingList)
        saved
    }

    fun rename(context: Context, id: String, newName: String): Boolean = synchronized(storeLock) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return false
        val list = readProfiles(file(context)).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return false
        list[idx] = list[idx].copy(name = cleanName, updatedAtMs = System.currentTimeMillis())
        writeProfiles(file(context), list)
        true
    }

    fun delete(context: Context, id: String): Boolean = synchronized(storeLock) {
        val list = readProfiles(file(context)).toMutableList()
        val removed = list.removeAll { it.id == id }
        if (removed) {
            writeProfiles(file(context), list)
        }
        removed
    }

    fun clearAll(context: Context) = synchronized(storeLock) {
        runCatching { file(context).delete() }
    }

    private fun readProfiles(target: File): List<VoiceProfile> {
        if (!target.isFile) return emptyList()
        return runCatching {
            val root = JSONObject(target.readText())
            val array = root.optJSONArray("profiles") ?: return emptyList()
            val list = ArrayList<VoiceProfile>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val vecArr = obj.optJSONArray("vector") ?: continue
                if (vecArr.length() == 0) continue
                val rawVec = FloatArray(vecArr.length()) { j -> vecArr.optDouble(j, 0.0).toFloat() }
                val normVec = l2Normalize(rawVec) ?: continue
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                list.add(
                    VoiceProfile(
                        id = obj.optString("id").ifBlank { "spk_$i" },
                        name = name,
                        model = obj.optString("model").ifBlank { MODEL_ID },
                        vector = normVec,
                        sampleCount = obj.optInt("sample_count", 1).coerceAtLeast(1),
                        createdAtMs = (obj.optDouble("created_at", 0.0) * 1000.0).toLong(),
                        updatedAtMs = (obj.optDouble("updated_at", 0.0) * 1000.0).toLong(),
                        notes = obj.optString("notes"),
                        sourceMedia = obj.optString("source_media")
                    )
                )
            }
            list
        }.getOrElse {
            Log.w(LOG_TAG, "Couldn't read voice profiles", it)
            emptyList()
        }
    }

    private fun writeProfiles(target: File, profiles: List<VoiceProfile>) {
        try {
            val arr = JSONArray()
            profiles.forEach { p ->
                val vecArr = JSONArray()
                for (v in p.vector) {
                    vecArr.put(v.toDouble())
                }
                arr.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("model", p.model)
                        .put("vector", vecArr)
                        .put("sample_count", p.sampleCount)
                        .put("created_at", p.createdAtMs / 1000.0)
                        .put("updated_at", p.updatedAtMs / 1000.0)
                        .put("notes", p.notes)
                        .put("source_media", p.sourceMedia)
                )
            }
            val root = JSONObject()
                .put("version", SCHEMA_VERSION)
                .put("count", profiles.size)
                .put("profiles", arr)
            TranscriptHistory.writeFileAtomically(target, root.toString())
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Couldn't write voice profiles", t)
        }
    }

    private fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)
}
