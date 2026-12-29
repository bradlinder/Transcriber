package org.scrib.transcriber

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.sqrt

@Composable
internal fun RecordingDialog(
    r: RecordingUi,
    remoteHost: String?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        // Neither a tap outside nor Back may drop a take by accident: the buttons are the way out.
        onDismissRequest = {},
        title = { Text(stringResource(if (r.isPaused) R.string.recording_paused else R.string.recording)) },
        text = {
            Column {
                Text(
                    elapsed(r.elapsedMs),
                    fontSize = 32.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    color = cs.onSurface.copy(alpha = if (r.isPaused) 0.55f else 1f)
                )
                Spacer(Modifier.height(14.dp))
                LevelMeter(r.levels, isPaused = r.isPaused)
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = if (r.isPaused) onResume else onPause,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(if (r.isPaused) R.string.action_resume else R.string.action_pause))
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(if (remoteHost != null) R.string.record_hint_remote else R.string.record_hint),
                    fontSize = 12.5.sp,
                    color = cs.onSurfaceVariant,
                    lineHeight = 17.sp
                )
            }
        },
        confirmButton = { TextButton(onClick = onStop) { Text(stringResource(R.string.action_stop)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } }
    )
}

// The app's own bars, driven by the microphone: one per sampled level, newest on the right, and a
// square root so ordinary speech still moves them.
@Composable
private fun LevelMeter(levels: List<Float>, isPaused: Boolean) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (i in 0 until METER_BARS) {
            val level = levels.getOrElse(levels.size - METER_BARS + i) { 0f }
            val height = 3.dp + 29.dp * sqrt(level.coerceIn(0f, 1f))
            val alpha = when {
                isPaused -> 0.4f
                level > 0f -> 1f
                else -> 0.35f
            }
            Box(
                Modifier.weight(1f).height(height).clip(RoundedCornerShape(2.dp))
                    .background(cs.primary.copy(alpha = alpha))
            )
        }
    }
}

private const val METER_BARS = 28

internal fun elapsed(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
