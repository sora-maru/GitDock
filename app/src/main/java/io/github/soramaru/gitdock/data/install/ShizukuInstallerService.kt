package io.github.soramaru.gitdock.data.install

import android.os.ParcelFileDescriptor
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.system.exitProcess

class ShizukuInstallerService : IShizukuInstaller.Stub() {
    override fun installApk(apkFd: ParcelFileDescriptor, apkSize: Long): String = try {
        ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { apk ->
            val process = ProcessBuilder("pm", "install", "-r", "-S", apkSize.toString())
                .redirectErrorStream(true).start()
            try {
                val output = StringBuilder()
                val reader = thread {
                    runCatching { process.inputStream.bufferedReader().use { output.append(it.readText()) } }
                }
                val write = runCatching { process.outputStream.use { apk.copyTo(it) } }
                val code = process.waitFor()
                reader.join()
                when {
                    code == 0 && write.isSuccess && output.contains("Success") -> "OK"
                    output.isNotBlank() -> output.toString().trim().take(1024)
                    else -> write.exceptionOrNull()?.message ?: "安装进程退出（$code）"
                }
            } finally {
                process.destroy()
            }
        }
    } catch (failure: IOException) {
        failure.message ?: "无法执行安装命令"
    }

    override fun destroy() {
        exitProcess(0)
    }
}
