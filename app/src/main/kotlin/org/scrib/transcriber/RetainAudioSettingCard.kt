package org.scrib.transcriber

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun RetainAudioSettingCard(
    enabled: Boolean,
    retainedBytes: Long,
    onToggle: (Boolean) -> Unit,
    onClear: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clickableRow(RoundedCornerShape(16.dp)) { onToggle(!enabled) }
    ) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Retain Recent Audio for Playback & Re-Diarization",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface
                    )
                    Text(
                        if (enabled) {
                            "Keeps up to ${RetainedAudioStore.DEFAULT_MAX_FILES} recent recordings (max 250 MB) locally for tap-to-seek playback and fast re-diarization"
                        } else {
                            "Off by default to save storage. Enable to keep recent recordings locally for playback and re-diarization"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurfaceVariant,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(checked = enabled, onCheckedChange = { onToggle(it) })
            }
            if (retainedBytes > 0L) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${formatStorageMb(retainedBytes)} stored",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onClear) {
                        Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.error)
                    }
                }
            }
        }
    }
}

private fun formatStorageMb(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 0.1) "< 0.1 MB" else String.format(Locale.US, "%.1f MB", mb)
}
