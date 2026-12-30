package io.github.soramaru.gitdock.data.download

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

fun signatureMismatchError(archiveDigests: Set<String>, installedDigests: Set<String>): String? =
    if (installedDigests.isNotEmpty() && archiveDigests.none(installedDigests::contains))
        "安装包签名与本机已装版本不一致，可能来自不同分发渠道（如 F-Droid / Play / GitHub），无法直接覆盖安装"
    else null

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
        val installedDigests = installed.digests()
        if (installedDigests.isEmpty()) "无法读取本机应用的签名，已阻止安装"
        else signatureMismatchError(archiveInfo(file, flags)?.digests().orEmpty(), installedDigests)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        "无法校验 APK 签名，已阻止安装"
    }

    private fun archiveInfo(file: File, flags: Int): PackageInfo? = if (Build.VERSION.SDK_INT >= 33) {
        packages.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else packages.getPackageArchiveInfo(file.absolutePath, flags)

    private fun PackageInfo.digests(): Set<String> {
        val certificates = if (Build.VERSION.SDK_INT >= 28) {
            signingInfo?.let { it.apkContentsSigners.orEmpty().asList() + it.signingCertificateHistory.orEmpty() }.orEmpty()
        } else signatures.orEmpty().asList()
        val sha256 = MessageDigest.getInstance("SHA-256")
        return certificates.mapTo(mutableSetOf()) { certificate ->
            sha256.digest(certificate.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
