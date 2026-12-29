package io.github.soramaru.gitdock.data.download

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object MirrorUrlBuilder {
    const val example = "https://github.com/sora-maru/GitDock/releases/download/v1.0.0/GitDock.apk"

    fun build(original: String, sourceId: String, customPrefix: String = ""): String {
        val originalUrl = original.toHttpUrlOrNull()
        require(originalUrl?.isHttps == true && originalUrl.username.isEmpty() && originalUrl.password.isEmpty()) { "APK 下载链接必须使用 HTTPS" }
        val source = MirrorPresets.find(sourceId)
        if (source.id == "direct") return original
        val prefix = source.prefix ?: customPrefix.trim()
        require(prefix.isNotEmpty()) { "请输入镜像地址" }
        val expanded = if ("{url}" in prefix) prefix.replace("{url}", original) else "${prefix.trimEnd('/')}/$original"
        val url = expanded.toHttpUrlOrNull()
        require(url?.isHttps == true && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) { "镜像地址必须是有效的 HTTPS 链接" }
        require(prefix.startsWith("https://", ignoreCase = true) && prefix.substringAfter("://").substringBefore('/').substringBefore('?').let { it.isNotBlank() && "{url}" !in it }) {
            "镜像地址必须包含固定的 HTTPS 域名"
        }
        return expanded
    }
}
