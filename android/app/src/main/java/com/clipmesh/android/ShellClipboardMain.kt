package com.clipmesh.android

/** Started only by the granted Shizuku user service as Shell, before any Binder connection is opened. */
object ShellClipboardMain {
    @JvmStatic fun main(args: Array<String>) {
        check(android.os.Process.myUid() % 100000 == 2000)
        require(args.size == 2)
        val secret = System.`in`.bufferedReader(Charsets.US_ASCII).readLine() ?: error("Missing bridge authentication")
        AdbBridgeAuth.secret(secret).fill(0)
        AdbClipboardMain.main(arrayOf(args[0], args[1], secret))
    }
}
