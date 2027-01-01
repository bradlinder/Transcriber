package org.scrib.transcriber

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RediarizeDialog(
    initialExpectedSpeakersKey: String,
    initialSensitivityKey: String,
    running: Boolean,
    progress: Float,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (expectedSpeakersKey: String, sensitivityKey: String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    var selectedSpeakers by remember(initialExpectedSpeakersKey) {
        mutableStateOf(initialExpectedSpeakersKey.ifBlank { "auto" })
    }
    var selectedSensitivity by remember(initialSensitivityKey) {
        mutableStateOf(initialSensitivityKey.ifBlank { "normal" })
    }

    val speakerOptions = listOf(
        "auto" to "Auto",
        "solo" to "Solo (1)",
        "2" to "2 Speakers",
        "3" to "3 Speakers",
        "4+" to "4+ Group"
    )
    val sensitivityOptions = listOf(
        "low" to "Low",
        "normal" to "Normal",
        "high" to "High",
        "very_high" to "Very High",
        "ultra" to "Ultra"
    )

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Re-Run Diarization", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Re-clusters speakers using the retained audio and existing timestamps without re-running speech recognition.",
                    fontSize = 12.5.sp,
                    color = cs.onSurfaceVariant,
                    lineHeight = 17.sp
                )
                Spacer(Modifier.height(12.dp))
                Text("Expected Speakers", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    speakerOptions.forEach { (key, label) ->
                        FilterChip(
                            selected = selectedSpeakers.equals(key, ignoreCase = true),
                            onClick = { if (!running) selectedSpeakers = key },
                            enabled = !running,
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Speaker Sensitivity", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    sensitivityOptions.forEach { (key, label) ->
                        FilterChip(
                            selected = selectedSensitivity.equals(key, ignoreCase = true),
                            onClick = { if (!running) selectedSensitivity = key },
                            enabled = !running,
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                if (running) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Clustering speakers\u2026 ${(progress * 100).toInt().coerceIn(0, 100)}%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        error,
                        fontSize = 12.sp,
                        color = cs.error,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedSpeakers, selectedSensitivity) },
                enabled = !running
            ) {
                Text("Re-Run", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !running
            ) {
                Text("Cancel")
            }
        }
    )
}
