package org.scrib.transcriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class VoiceprintStoreTest {

    private fun unitVec(vararg values: Float): FloatArray =
        VoiceprintStore.l2Normalize(values)!!

    @Test
    fun l2NormalizeProducesUnitVectorAndRejectsInvalidInputs() {
        assertNull(VoiceprintStore.l2Normalize(floatArrayOf()))
        assertNull(VoiceprintStore.l2Normalize(floatArrayOf(0f, 0f, 0f)))

        val norm = VoiceprintStore.l2Normalize(floatArrayOf(3f, 4f))
        assertNotNull(norm)
        val len = sqrt((norm!![0] * norm[0] + norm[1] * norm[1]).toDouble())
        assertEquals(1.0, len, 1e-5)
    }

    @Test
    fun blendVectorsWeightsExistingAndIncomingAndRejectsMismatch() {
        assertNull(VoiceprintStore.blendVectors(floatArrayOf(1f, 0f), 1, floatArrayOf(1f, 0f, 0f), 1))
        val blended = VoiceprintStore.blendVectors(
            existing = unitVec(1f, 0f),
            existingWeight = 3,
            incoming = unitVec(0f, 1f),
            incomingWeight = 1
        )!!
        assertTrue(blended[0] > blended[1])
        val len = sqrt((blended[0] * blended[0] + blended[1] * blended[1]).toDouble())
        assertEquals(1.0, len, 1e-5)
    }

    @Test
    fun matchClustersToProfilesAppliesThresholdMarginOneToOneAndModelCheck() {
        val alice = VoiceprintStore.VoiceProfile("p1", "Alice", VoiceprintStore.MODEL_ID, unitVec(1f, 0f, 0f))
        val bob = VoiceprintStore.VoiceProfile("p2", "Bob", VoiceprintStore.MODEL_ID, unitVec(0f, 1f, 0f))
        val desktopProfile = VoiceprintStore.VoiceProfile("p3", "DesktopAlice", "wespeaker_resnet34_256", unitVec(1f, 0f, 0f))

        val centroids = mapOf(
            0 to unitVec(0.95f, 0.05f, 0f), // strong match to Alice
            1 to unitVec(0.90f, 0.10f, 0f), // weaker duplicate match to Alice (must NOT get Alice twice)
            2 to unitVec(0.72f, 0.69f, 0f), // ambiguous between Alice and Bob (margin < 0.05)
            3 to unitVec(0f, 0f, 1f)        // unknown speaker (sim == 0 < 0.55)
        )

        val matched = VoiceprintStore.matchClustersToProfiles(
            centroids = centroids,
            profiles = listOf(alice, bob, desktopProfile)
        )
        assertEquals(mapOf(0 to "Alice"), matched)
    }

    @Test
    fun matchClustersToProfilesIgnoresIncompatibleModelTag() {
        val wrongModel = VoiceprintStore.VoiceProfile("p1", "Wrong", "wespeaker_resnet34_256", unitVec(1f, 0f))
        val matched = VoiceprintStore.matchClustersToProfiles(
            centroids = mapOf(0 to unitVec(1f, 0f)),
            profiles = listOf(wrongModel)
        )
        assertTrue(matched.isEmpty())
    }
}
