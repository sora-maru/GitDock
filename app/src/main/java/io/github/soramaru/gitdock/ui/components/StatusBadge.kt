package io.github.soramaru.gitdock.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.soramaru.gitdock.data.local.CheckStatus
import io.github.soramaru.gitdock.data.local.TrackedRepoEntity

@Composable
fun DockCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun StatusBadge(repo: TrackedRepoEntity) {
    val palette = MaterialTheme.colorScheme
    val label = when (repo.checkStatus) {
        CheckStatus.UPDATE_AVAILABLE -> "可更新 ${repo.installedVersionName} → ${repo.latestTagName}"
        CheckStatus.UP_TO_DATE -> "已是最新 · ${repo.installedVersionName}"
        CheckStatus.TRACK_ONLY -> "仅追踪 · ${repo.latestTagName ?: "未发布"}"
        CheckStatus.CHECKING -> "检查中"
        CheckStatus.NO_RELEASE -> "暂无发布版本"
        CheckStatus.ERROR -> "检查失败"
        CheckStatus.IDLE -> "尚未检查"
    }
    val (background, foreground) = when (repo.checkStatus) {
        CheckStatus.UPDATE_AVAILABLE -> palette.primary to palette.onPrimary
        CheckStatus.UP_TO_DATE -> palette.secondaryContainer to palette.onSecondaryContainer
        CheckStatus.ERROR -> palette.errorContainer to palette.onErrorContainer
        else -> palette.surfaceContainerHighest to palette.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = background, contentColor = foreground) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), maxLines = 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}
