package com.clipmesh.android

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class HistoryActivity : MobileActivity() {
    private val prefs by lazy { SecurePrefs.get(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var rows: LinearLayout
    private lateinit var count: TextView
    private var filter = "all"
    private var loaded = emptyList<HistoryClip>()
    private var revision = 0
    private val previews = mutableListOf<HistoryImagePreview>()
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "history_revision") runOnUiThread { load() }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        filter = state?.getString("filter") ?: "all"
        val content = ui.column()
        ui.heading(content, "历史记录", "最近的文本与图片")
        val summary = ui.row()
        count = ui.text("正在读取…", 13f, MobileUi.muted)
        summary.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        summary.addView(ui.button("清空") { clearRecords() }.apply { id = R.id.clear_records }, LinearLayout.LayoutParams(ui.dp(76), ui.dp(48)))
        content.addView(summary); ui.space(content, 16)
        val filters = ui.row()
        listOf("all" to "全部", "text" to "文本", "image" to "图片").forEach { (kind, title) ->
            filters.addView(ui.button(title) { filter = kind; updateFilters(filters); render() }.apply {
                tag = kind; contentDescription = title
            }, LinearLayout.LayoutParams(0, ui.dp(46), 1f).apply { marginEnd = ui.dp(8) })
        }
        updateFilters(filters); content.addView(filters); ui.space(content, 22)
        rows = ui.column(); content.addView(rows)
        showPage("history", content)
    }
    private fun updateFilters(filters: LinearLayout) {
        for (i in 0 until filters.childCount) (filters.getChildAt(i) as Button).apply {
            val active = tag == filter
            isSelected = active; setTextColor(if (active) android.graphics.Color.WHITE else MobileUi.muted)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x18333333), ui.shape(if (active) MobileUi.accent else android.graphics.Color.WHITE, 14), null)
        }
    }
    private fun load() {
        val request = ++revision
        worker.execute {
            val result = runCatching { LocalInbox.open(this); ClipboardHistory(filesDir).list() }
            runOnUiThread {
                if (isDestroyed || request != revision) return@runOnUiThread
                result.onSuccess { loaded = it; render() }.onFailure {
                    count.text = "读取失败"
                    rows.removeAllViews()
                    rows.addView(ui.button("重新读取") { load() })
                }
            }
        }
    }
    private fun render() {
        count.text = "${loaded.size} / 100 条 · 本机保存"
        previews.forEach { it.setActive(false) }; previews.clear()
        rows.removeAllViews()
        val items = loaded.filter { filter == "all" || it.kind == filter }
        if (items.isEmpty()) {
            val empty = ui.card(rows).apply { gravity = Gravity.CENTER; setPadding(ui.dp(22), ui.dp(54), ui.dp(22), ui.dp(54)) }
            empty.addView(Icon(this, "history", MobileUi.accent), LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            ui.space(empty, 20)
            empty.addView(ui.text(if (loaded.isEmpty()) "还没有历史记录" else "暂无此类记录", 18f, MobileUi.ink, true))
            ui.caption(empty, "同步后的文本与图片会出现在这里")
            return
        }
        val format = SimpleDateFormat("MM月dd日  HH:mm", Locale.SIMPLIFIED_CHINESE)
        fun appendPage(offset: Int) {
            items.drop(offset).take(20).forEach { item ->
                val card = ui.card(rows)
                val top = ui.row()
                top.addView(ui.text(if (item.kind == "image") "图片" else "文本", 12f, MobileUi.accent, true), LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(ui.text(if (item.direction == "received") "已接收" else "本机复制", 12f, MobileUi.muted))
                card.addView(top); ui.space(card, 14)
                if (item.kind == "image") {
                    val preview = HistoryImagePreview(this, item); previews.add(preview); card.addView(preview)
                } else card.addView(ui.text(item.preview, 16f).apply {
                    maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                ui.space(card, 14)
                val bottom = ui.row()
                bottom.addView(ui.text(format.format(Date(item.createdAt)), 12f, MobileUi.muted), LinearLayout.LayoutParams(0, -2, 1f))
                lateinit var copy: Button
                copy = ui.button("复制") { copy(item, copy) }.apply { contentDescription = "复制${if (item.kind == "image") "图片" else "文本"}记录" }
                bottom.addView(copy, LinearLayout.LayoutParams(ui.dp(80), ui.dp(48)))
                card.addView(bottom)
            }
            if (offset + 20 < items.size) {
                lateinit var more: Button
                more = ui.button("加载更多") { rows.removeView(more); appendPage(offset + 20) }
                rows.addView(more)
            }
        }
        appendPage(0)
    }
    private fun copy(item: HistoryClip, button: Button) {
        button.isEnabled = false
        worker.execute {
            val result = runCatching {
                val bytes = ClipboardHistory(filesDir).read(item)
                if (item.kind == "text") ClipData.newPlainText("ClipMesh", String(bytes, Charsets.UTF_8))
                else {
                    val file = LocalInbox.imageFile(this, bytes, item.mime)
                    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                    ClipData.newUri(contentResolver, "ClipMesh image", uri)
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                button.isEnabled = true
                result.onSuccess { clip ->
                    runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
                        .onSuccess {
                            button.text = "已复制"
                            button.postDelayed({ if (!isDestroyed) button.text = "复制" }, 1600)
                        }.onFailure { toast("复制失败，请重试") }
                }.onFailure { toast("记录已失效，请刷新后重试"); load() }
            }
        }
    }
    private fun clearRecords() {
        AlertDialog.Builder(this).setTitle("清空本机记录？")
            .setMessage("将清除历史、待发送内容和相关缓存。设备配对会保留。")
            .setNegativeButton("取消", null).setPositiveButton("清空") { _, _ ->
                val completed: (Result<Unit>) -> Unit = { result -> runOnUiThread {
                    if (!isDestroyed) { toast(if (result.isSuccess) "已清空记录" else "清空失败，请重试"); load() }
                } }
                if (!SyncService.clearRecordsIfRunning(completed)) worker.execute { completed(runCatching { LocalInbox.clearRecords(this) }) }
            }.show()
    }
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    override fun onResume() { super.onResume(); prefs.registerOnSharedPreferenceChangeListener(changes); previews.forEach { it.setActive(true) }; load() }
    override fun onPause() { previews.forEach { it.setActive(false) }; prefs.unregisterOnSharedPreferenceChangeListener(changes); super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("filter", filter); super.onSaveInstanceState(outState) }
    override fun onDestroy() { ++revision; previews.forEach { it.setActive(false) }; previews.clear(); worker.shutdown(); super.onDestroy() }
}
