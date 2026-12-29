package io.github.soramaru.gitdock.domain

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object FormatUtils {
    private val dateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)
        .withZone(ZoneId.systemDefault())

    fun bytes(size: Long): String = when {
        size < 0 -> "未知大小"
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
        size < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", size / (1024.0 * 1024))
        else -> String.format(Locale.ROOT, "%.1f GB", size / (1024.0 * 1024 * 1024))
    }

    fun date(iso: String?): String = iso?.let { runCatching { dateFormat.format(Instant.parse(it)) }.getOrNull() } ?: "时间未知"
    fun date(epochMillis: Long): String = dateFormat.format(Instant.ofEpochMilli(epochMillis))

    fun relative(epochMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (epochMillis <= 0) return "尚未执行"
        if (epochMillis > nowMillis) return date(epochMillis)
        val minutes = (nowMillis - epochMillis) / 60_000
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            minutes < 1_440 -> "${minutes / 60} 小时前"
            minutes < 10_080 -> "${minutes / 1_440} 天前"
            else -> date(epochMillis)
        }
    }
}
