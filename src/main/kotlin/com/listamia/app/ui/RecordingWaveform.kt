package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

@Composable
internal fun RecordingWaveform(samples: List<Float>) {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(40.dp)) {
        val step = size.width / 48
        if (samples.isEmpty()) {
            drawLine(ink.copy(alpha = .35f), Offset(0f, center.y), Offset(size.width, center.y))
        }
        samples.forEachIndexed { index, sample ->
            val x = step * (index + .5f)
            val extent = (sample.coerceIn(0f, 1f) * .46f + .025f) * size.height
            drawLine(ink, Offset(x, center.y - extent), Offset(x, center.y + extent),
                strokeWidth = step * .48f, cap = StrokeCap.Round)
        }
    }
}
