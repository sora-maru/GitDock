package io.github.soramaru.gitdock

import io.github.soramaru.gitdock.data.download.ApkAssetSelector
import io.github.soramaru.gitdock.data.remote.ReleaseAsset
import org.junit.Assert.*
import org.junit.Test

class ApkAssetSelectorTest {
    private val device = listOf("arm64-v8a", "armeabi-v7a")
    private fun asset(name: String) = ReleaseAsset(name, "https://github.com/example/app/$name")

    @Test fun ordersAbisAndKeepsIncompatibleChoices() {
        val names = listOf("demo-x86.apk", "demo-armeabi-v7a.apk", "demo-universal.APK", "demo-arm64-v8a.apk")
        val choices = ApkAssetSelector.all((names + "demo.zip" + "demo.apk.asc").map(::asset), device)
        assertEquals(names.reversed(), choices.map { it.asset.name })
        assertFalse(choices.last().compatible)
        assertEquals("arm64-v8a", choices.first().abi)
    }

    @Test fun avoidsDebugAndUnsupportedAssets() {
        val choices = listOf("demo-arm64-debug.apk", "demo.apk").map(::asset)
        assertEquals("demo.apk", ApkAssetSelector.recommend(choices, device)?.asset?.name)
        assertNull(ApkAssetSelector.recommend(listOf(asset("demo-x86_64.apk")), listOf("x86")))
        assertNull(ApkAssetSelector.recommend(listOf(asset("demo.aab")), device))
    }
}
