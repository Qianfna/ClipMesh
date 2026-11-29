package com.clipmesh.android

/** Authorization state is independent of a successful foreground capture or network send. */
internal class BackgroundSendState {
    private data class Access(val ready: Boolean, val detail: String)
    private var adb: Access? = null
    private var shizuku = Access(false, "")

    @Synchronized fun adb(ready: Boolean, detail: String): String {
        adb = Access(ready, detail)
        return summary()
    }

    @Synchronized fun shizuku(ready: Boolean, detail: String): String {
        shizuku = Access(ready, detail)
        return summary()
    }

    @Synchronized fun summary(): String = when {
        adb?.ready == true -> adb!!.detail
        shizuku.ready -> shizuku.detail
        else -> "仅前台自动发送：后台监听尚未就绪。" +
            (adb?.detail ?: shizuku.detail).let { if (it.isBlank()) "" else "\n$it" }
    }
}
