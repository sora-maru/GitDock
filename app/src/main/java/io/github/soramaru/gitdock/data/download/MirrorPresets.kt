package io.github.soramaru.gitdock.data.download

data class MirrorPreset(val id: String, val label: String, val prefix: String? = null)

object MirrorPresets {
    val all = listOf(
        MirrorPreset("direct", "GitHub 官方直链"),
        MirrorPreset("gh-proxy", "GH Proxy", "https://gh-proxy.com/"),
        MirrorPreset("ghfast", "GHFast", "https://ghfast.top/"),
        MirrorPreset("mirror-ghproxy", "GHProxy 镜像", "https://mirror.ghproxy.com/"),
        MirrorPreset("ghproxy-net", "GHProxy.net", "https://ghproxy.net/"),
        MirrorPreset("custom", "自定义镜像"),
    )
    fun find(id: String): MirrorPreset = all.firstOrNull { it.id == id } ?: all.first()
}
