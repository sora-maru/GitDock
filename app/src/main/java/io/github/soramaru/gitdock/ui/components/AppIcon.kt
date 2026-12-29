package io.github.soramaru.gitdock.ui.components

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val icons = LruCache<String, ImageBitmap>(72)

@Composable
fun AppIcon(name: String, packageName: String?, avatar: String = "", size: Dp = 52.dp) {
    val manager = LocalContext.current.packageManager
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = packageName) {
        value = packageName?.let { icons.get(it) }
        if (packageName != null && value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching { manager.getApplicationIcon(packageName).toBitmap(144, 144).asImageBitmap() }
                    .getOrNull()?.also { icons.put(packageName, it) }
            }
        }
    }
    Surface(Modifier.size(size), shape = RoundedCornerShape(30), color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val local = bitmap
            if (local != null) {
                Image(local, null, Modifier.fillMaxSize())
            } else {
                Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
                if (avatar.isNotBlank()) AsyncImage(avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}
