package io.github.soramaru.gitdock.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp

@Composable
fun ShimmerCard() {
    val transition = rememberInfiniteTransition(label = "扫描中")
    val offset by transition.animateFloat(-400f, 1400f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "光带")
    val colors = MaterialTheme.colorScheme
    val brush = Brush.linearGradient(listOf(colors.surfaceContainerHighest, colors.surfaceContainerLowest, colors.surfaceContainerHighest),
        Offset(offset, 0f), Offset(offset + 400f, 180f))
    DockCard {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.size(54.dp).background(brush, RoundedCornerShape(16.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.fillMaxWidth(.55f).height(22.dp).background(brush, RoundedCornerShape(10.dp)))
                Spacer(Modifier.fillMaxWidth(.8f).height(16.dp).background(brush, RoundedCornerShape(8.dp)))
            }
        }
    }
}
