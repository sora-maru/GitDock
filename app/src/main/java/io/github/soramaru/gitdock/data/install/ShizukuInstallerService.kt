package io.github.soramaru.gitdock.data.install

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

class ShizukuInstallerService : IShizukuInstaller.Stub() {
    @Volatile private var activeProcess: Process? = null

    @Synchronized
    override fun installApk(apkFd: ParcelFileDescriptor, apkSize: Long): String = try {
        ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { apk ->
            val process = ProcessBuilder("pm", "install", "-r", "-S", apkSize.toString())
                .redirectErrorStream(true).start()
            activeProcess = process
            try {
                val output = StringBuilder()
                val reader = thread {
                    runCatching { process.inputStream.bufferedReader().use { output.append(it.readText()) } }
                }
                val writer = thread {
                    runCatching { process.outputStream.use { apk.copyTo(it) } }
                }
                if (!process.waitFor(25, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    runCatching { process.outputStream.close() }
                    writer.join()
                    runCatching { process.inputStream.close() }
                    reader.join()
                    return@use "Shizuku 安装超时，已终止远端安装进程"
                }
                writer.join()
                val code = process.exitValue()
                runCatching { process.inputStream.close() }
                reader.join()
                when {
                    code == 0 && output.contains("Success") -> "OK"
                    output.isNotBlank() -> output.toString().trim().take(1024)
                    else -> "安装进程退出（$code）"
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
                activeProcess = null
            }
        }
    } catch (failure: IOException) {
        failure.message ?: "无法执行安装命令"
    }

    override fun destroy() {
        activeProcess?.destroyForcibly()
        exitProcess(0)
    }
}
