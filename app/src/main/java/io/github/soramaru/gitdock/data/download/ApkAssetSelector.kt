package io.github.soramaru.gitdock.data.download

import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import java.util.Locale

data class ApkChoice(val asset: ReleaseAsset, val abi: String, val compatible: Boolean, val rank: Int, val debug: Boolean)

object ApkAssetSelector {
    private val tags = linkedMapOf(
        "arm64-v8a" to Regex("arm64[-_.]?v8a|arm64|aarch64"),
        "armeabi-v7a" to Regex("armeabi[-_.]?v7a|armv7a?|arm32|arm"),
        "x86_64" to Regex("x86[-_.]?64|amd64"),
        "x86" to Regex("x86(?![-_.]?64)|i[3-6]86"),
        "riscv64" to Regex("riscv64"),
        "armeabi" to Regex("armeabi(?![-_.]?v7a)"),
    )

    fun all(assets: List<ReleaseAsset>, supportedAbis: List<String>): List<ApkChoice> = assets
        .filter { it.name.endsWith(".apk", ignoreCase = true) }
        .map { asset ->
            val name = asset.name.lowercase(Locale.ROOT)
            val labels = tags.filterValues { tag ->
                Regex("(?:^|[^a-z0-9])(?:$tag)(?=$|[^a-z0-9])").containsMatchIn(name)
            }.keys
            val universal = labels.isEmpty() || Regex("(?:^|[^a-z0-9])(?:universal|all|noarch)(?=$|[^a-z0-9])").containsMatchIn(name)
            val abiIndex = supportedAbis.indexOfFirst { it in labels }
            val rank = when {
                abiIndex == 0 -> 0
                universal -> 1
                abiIndex > 0 -> abiIndex + 1
                else -> Int.MAX_VALUE
            }
            ApkChoice(asset, if (labels.isEmpty()) "通用 / 未标注" else labels.joinToString(" · "), rank != Int.MAX_VALUE, rank,
                Regex("(?:^|[^a-z0-9])(?:debug|unsigned|unaligned)(?=$|[^a-z0-9])").containsMatchIn(name))
        }.sortedWith(compareBy<ApkChoice> { !it.compatible }.thenBy { it.debug }.thenBy { it.rank }.thenBy { it.asset.name })

    fun recommend(assets: List<ReleaseAsset>, supportedAbis: List<String>): ApkChoice? = all(assets, supportedAbis).firstOrNull { it.compatible }
}
