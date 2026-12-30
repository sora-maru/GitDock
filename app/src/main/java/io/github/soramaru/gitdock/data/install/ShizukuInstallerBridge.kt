package io.github.soramaru.gitdock.data.install

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.github.soramaru.gitdock.BuildConfig
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class ShizukuState { NOT_RUNNING, PERMISSION_REQUIRED, READY }

object ShizukuInstallerBridge {
    private const val REQUEST = 101
    private val lock = Mutex()
    private val current = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state = current.asStateFlow()

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { current.value = ShizukuState.NOT_RUNNING }
        Shizuku.addRequestPermissionResultListener { code, _ -> if (code == REQUEST) refresh() }
    }

    fun refresh() {
        current.value = runCatching {
            when {
                !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.READY
                else -> ShizukuState.PERMISSION_REQUIRED
            }
        }.getOrDefault(ShizukuState.NOT_RUNNING)
    }

    fun requestPermission(): Boolean = runCatching {
        refresh()
        if (current.value != ShizukuState.PERMISSION_REQUIRED) return false
        Shizuku.requestPermission(REQUEST)
        true
    }.getOrDefault(false)

    suspend fun install(file: File): Result<Unit> = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                refresh()
                when (current.value) {
                    ShizukuState.NOT_RUNNING -> error("Shizuku 未运行")
                    ShizukuState.PERMISSION_REQUIRED -> error("Shizuku 未授权")
                    ShizukuState.READY -> Unit
                }
                val response = withTimeoutOrNull(35_000L) { bindAndInstall(file) } ?: error("Shizuku 安装超时，已请求终止远端安装")
                check(response == "OK") { "Shizuku 安装失败：${response.take(120)}" }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
    }

    private suspend fun bindAndInstall(file: File): String {
        val component = ComponentName(BuildConfig.APPLICATION_ID, ShizukuInstallerService::class.java.name)
        val args = Shizuku.UserServiceArgs(component).daemon(false).processNameSuffix("installer")
            .version(BuildConfig.VERSION_CODE)
        val connected = CompletableDeferred<IShizukuInstaller>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(IShizukuInstaller.Stub.asInterface(binder))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                connected.completeExceptionally(IllegalStateException("Shizuku 服务已断开"))
            }
        }
        try {
            Shizuku.bindUserService(args, connection)
            val installer = connected.await()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                suspendCancellableCoroutine { continuation ->
                    Dispatchers.IO.asExecutor().execute {
                        if (continuation.isActive) {
                            continuation.resumeWith(runCatching { installer.installApk(descriptor, descriptor.statSize) })
                        }
                    }
                }
            }
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }
}
