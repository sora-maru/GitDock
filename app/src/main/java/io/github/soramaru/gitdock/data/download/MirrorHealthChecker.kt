package io.github.soramaru.gitdock.data.download

import io.github.soramaru.gitdock.data.remote.consume
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

data class MirrorProbeResult(val sourceId: String, val reachable: Boolean, val latencyMs: Long?, val detail: String)

class MirrorHealthChecker(http: OkHttpClient) {
    private val client = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).followRedirects(false).build()

    suspend fun probe(sourceId: String, customPrefix: String): MirrorProbeResult {
        val url = try {
            MirrorUrlBuilder.build("https://github.com/sora-maru/GitDock/releases", sourceId, customPrefix)
        } catch (_: IllegalArgumentException) {
            return MirrorProbeResult(sourceId, false, null, "未配置")
        }
        val request = Request.Builder().url(url).head().header("User-Agent", "GitDock-Android").build()
        val started = System.nanoTime()
        return try {
            client.newCall(request).consume { response ->
                val reachable = response.code in setOf(200, 301, 302, 405)
                MirrorProbeResult(sourceId, reachable,
                    if (reachable) (System.nanoTime() - started) / 1_000_000L else null, "HTTP ${response.code}")
            }
        } catch (_: InterruptedIOException) {
            MirrorProbeResult(sourceId, false, null, "超时")
        } catch (_: IOException) {
            MirrorProbeResult(sourceId, false, null, "不可达")
        }
    }
}
