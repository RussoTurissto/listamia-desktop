package com.listamia.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun RoundCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val border = (if (checked) scheme.primary else scheme.onSurfaceVariant)
        .let { if (enabled) it else it.copy(alpha = .38f) }
    Box(
        modifier.size(48.dp).toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(20.dp)) {
            if (checked) {
                drawCircle(border)
                val width = size.width
                val height = size.height
                val elbow = Offset(width * .43f, height * .64f)
                val stroke = 1.8.dp.toPx()
                drawLine(scheme.onPrimary, Offset(width * .29f, height * .50f), elbow, stroke, StrokeCap.Round)
                drawLine(scheme.onPrimary, elbow, Offset(width * .72f, height * .35f), stroke, StrokeCap.Round)
            } else {
                val stroke = 1.7.dp.toPx()
                drawCircle(border, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
            }
        }
    }
}
