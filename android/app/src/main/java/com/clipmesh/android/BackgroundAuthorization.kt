package com.clipmesh.android

/** Only live Shizuku permission authorizes access; a saved grant describes recovery. */
internal enum class BackgroundAuthorization(val canBind: Boolean, val description: String) {
    SAVED(true, "长期授权已保存，无需重复授权"),
    SESSION(true, "当前为本次授权；请在 Shizuku 中选择始终允许以长期保留"),
    WAITING(false, "长期授权已保存，等待 Shizuku 启动；恢复后自动连接，无需再次授权"),
    UNAVAILABLE(false, "Shizuku 未运行；启动后选择始终允许，仅需授权一次"),
    REQUIRED(false, "尚未获得后台权限，请在 Shizuku 授权中选择始终允许");

    companion object {
        fun resolve(online: Boolean, granted: Boolean, saved: Boolean): BackgroundAuthorization = when {
            !online -> if (saved) WAITING else UNAVAILABLE
            !granted -> REQUIRED
            saved -> SAVED
            else -> SESSION
        }
    }
}

/** Retry connection, never clipboard reads. Keep one scheduled retry with a bounded rate. */
internal class BackgroundRetry {
    private var step = 0
    fun nextDelayMillis(): Long = (1000L shl step).coerceAtMost(60000L).also {
        step = (step + 1).coerceAtMost(6)
    }
    fun reset() { step = 0 }
}

internal enum class RestoreReason { BOOT, PACKAGE_REPLACED, SHIZUKU }
internal object StartupPolicy {
    fun shouldRestore(reason: RestoreReason, enabled: Boolean, paired: Boolean,
        startOnBoot: Boolean, sameBoot: Boolean, recover: Boolean = true): Boolean = enabled && paired &&
        (if (reason == RestoreReason.BOOT) startOnBoot else if(sameBoot)recover else startOnBoot)
}
