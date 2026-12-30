package io.github.soramaru.gitdock.data.download

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest

data class ApkSigningDigests(val currentSigners: Set<String>, val signingHistory: Set<String>)

fun signatureMismatchError(archive: ApkSigningDigests, installed: ApkSigningDigests): String? {
    val installedSigners = installed.currentSigners
    if (installedSigners.isEmpty() || archive.currentSigners == installedSigners) return null
    if (installedSigners.size == 1 && archive.currentSigners.size == 1 && installedSigners.single() in archive.signingHistory) return null
    return "安装包签名与本机已装版本不一致，可能来自不同分发渠道（如 F-Droid / Play / GitHub），无法直接覆盖安装"
}

@Suppress("DEPRECATION")
internal class ApkSignatureVerifier(private val packages: PackageManager) {
    fun archivePackage(file: File): String? = runCatching {
        archiveInfo(file, 0)?.packageName?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun verify(file: File, packageName: String): String? = try {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = if (Build.VERSION.SDK_INT >= 33) {
            packages.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else packages.getPackageInfo(packageName, flags)
        val installedDigests = installed.signingDigests()
        if (installedDigests.currentSigners.isEmpty()) "无法读取本机应用的签名，已阻止安装"
        else signatureMismatchError(archiveInfo(file, flags).signingDigests(), installedDigests)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        "无法校验 APK 签名，已阻止安装"
    }

    private fun archiveInfo(file: File, flags: Int): PackageInfo? = if (Build.VERSION.SDK_INT >= 33) {
        packages.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else packages.getPackageArchiveInfo(file.absolutePath, flags)

    private fun PackageInfo?.signingDigests(): ApkSigningDigests = if (Build.VERSION.SDK_INT >= 28) {
        val info = this?.signingInfo
        ApkSigningDigests(info?.apkContentsSigners.digests(), info?.signingCertificateHistory.digests())
    } else {
        val currentSigners = this?.signatures.digests()
        ApkSigningDigests(currentSigners, currentSigners)
    }

    private fun Array<out Signature>?.digests(): Set<String> {
        val sha256 = MessageDigest.getInstance("SHA-256")
        return orEmpty().mapTo(mutableSetOf()) { certificate ->
            sha256.digest(certificate.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
