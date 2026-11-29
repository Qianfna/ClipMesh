package com.clipmesh.android

/** Facts only: transport open, peer approval, secure readiness and receipt are distinct. */
internal data class SyncFacts(
    val running: Boolean = false, val enabled: Boolean = false, val unlocked: Boolean = true,
    val network: Boolean = true, val lan: Boolean = false, val cloud: Boolean = false,
    val secureLan: Boolean = false, val secureCloud: Boolean = false,
    val approval: Boolean = false, val pending: Int = 0, val inFlight: Boolean = false,
    val receiptAgeMs: Long = 0, val deliveredAt: Long = 0, val error: String = "", val paired: Boolean = true
)

internal object SyncExperience {
    enum class Route { LAN, CLOUD, WAIT }
    fun route(lanReady: Boolean, cloudReady: Boolean, cloudEligible: Boolean, waitMs: Long): Route = when {
        lanReady && (waitMs<30_000 || !cloudReady || !cloudEligible) -> Route.LAN
        cloudReady && cloudEligible -> Route.CLOUD
        else -> Route.WAIT
    }
    fun summary(f: SyncFacts, now: Long = System.currentTimeMillis()): String = when {
        !f.paired -> "尚未配对。电脑点击“连接手机”，再展开“局域网连接”查找。待发送 ${f.pending} 项留在本机。"
        !f.running -> (if (f.enabled) "同步已中断。打开首页点击“重新连接”" else "同步已暂停。点击“重新连接”继续") + "；配对保留，待发送 ${f.pending} 项留在本机。"
        !f.unlocked -> "锁屏已暂停捕获和同步；解锁后自动重新建立安全会话，未确认内容留在发送端。"
        !f.network -> "网络不可用。待发送 ${f.pending} 项留在本机；网络恢复后自动重连。"
        f.error == "storage" -> "待发送内容暂时无法读取。原数据保留；检查存储空间，再点“重新连接”。"
        f.inFlight && f.receiptAgeMs >= 30_000 -> "接收方回执超时，正在重试或切换可用连接；待发送 ${f.pending} 项保留，尚未确认送达。"
        f.inFlight -> "等待接收方安全回执 · 待发送 ${f.pending} 项。收到回执后才移出队列。"
        f.approval && !f.secureLan && !f.secureCloud -> "需要批准设备身份。打开“设备安全与身份校验”，与电脑核对后允许；云端新设备需在原设备批准。"
        f.secureLan || f.secureCloud -> {
            val route = if (f.secureLan) "局域网" else "云端"
            when {
                f.pending > 0 -> "$route 安全会话就绪 · 待发送 ${f.pending} 项，正在发送。"
                f.deliveredAt > 0 && now - f.deliveredAt in 0..60_000 -> "$route · 已送达：接收方已确认，待发送队列为空。"
                else -> "$route 安全会话就绪 · 待发送队列为空。"
            }
        }
        f.lan || f.cloud -> "${if (f.lan) "局域网中继" else "云端中继"}已连接，安全会话尚未就绪。请确认电脑在线并检查身份批准；待发送 ${f.pending} 项保留。"
        else -> "正在连接可用中继，尚未开始同步。待发送 ${f.pending} 项保留；持续失败可点“重新连接”或“查找电脑”。"
    }

    // Whitelist fields instead of redacting arbitrary logs, exception messages or URLs.
    fun diagnostic(f: SyncFacts, sdk: Int, notifications: Boolean, batteryExempt: Boolean, enhanced: Boolean): String =
        "ClipMesh diagnostic v1\nandroidSdk=$sdk\nserviceRunning=${f.running}\nsyncEnabled=${f.enabled}" +
        "\nunlocked=${f.unlocked}\npaired=${f.paired}\nnetworkAvailable=${f.network}\nlanRelay=${f.lan}\ncloudRelay=${f.cloud}" +
        "\nlanSecure=${f.secureLan}\ncloudSecure=${f.secureCloud}\napprovalRequired=${f.approval}" +
        "\npending=${f.pending.coerceIn(0,128)}\nwaitingReceipt=${f.inFlight}" +
        "\nreceiptAgeSeconds=${(f.receiptAgeMs.coerceAtLeast(0)/1000).coerceAtMost(86400)}" +
        "\nnotifications=$notifications\nbatteryExempt=$batteryExempt\nenhancedCapture=$enhanced" +
        "\nerror=${if(f.error == "storage") "storage" else "none"}" +
        "\n不含剪贴板、账号、设备名、地址、配对码、令牌或密钥。"
}
