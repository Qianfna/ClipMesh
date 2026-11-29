package com.clipmesh.android

import android.app.Instrumentation
import android.content.Intent
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Only synthetic content in the project-owned emulator; this runner is never shipped in the app. */
internal class HistoryImageChecks(private val runner: Instrumentation) {
    private val results = JSONObject()
    private fun checkResult(value: Boolean, name: String) { check(value) { name }; results.put(name, true) }
    private fun nodes(root: View): List<View> = listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { nodes(root.getChildAt(it)) } else emptyList()
    fun run() = with(runner) {
        val app = targetContext
        try {
            check(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
            runOnMainSync { SecureStorage.initialize(app); LegalGate.acceptLocal(app) }
            LocalInbox.open(app); LocalInbox.clearRecords(app)
            fun image(width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap); val paint = android.graphics.Paint()
                val colors = intArrayOf(Color.rgb(228,87,46),Color.rgb(31,122,140),Color.rgb(242,193,78),Color.rgb(91,95,151))
                for (i in 0..3) { paint.color = colors[i]; val x = (i%2)*width/2f; val y = (i/2)*height/2f; canvas.drawRect(x,y,x+width/2f,y+height/2f,paint) }
                return ByteArrayOutputStream().use { output -> bitmap.compress(format, 100, output); bitmap.recycle(); output.toByteArray() }
            }
            val landscape = image(1200,600); val portrait = image(400,1600,Bitmap.CompressFormat.JPEG)
            val history = ClipboardHistory(app.filesDir); val now = System.currentTimeMillis()
            history.append("qa-image-corrupt",now,"image","image/png","received",byteArrayOf(1,2,3,4))
            history.append("qa-image-portrait",now+1,"image","image/jpeg","received",portrait)
            history.append("qa-image-landscape",now+2,"image","image/png","received",landscape)
            history.append("qa-image-text",now+3,"text","text/plain","received","可复制的合成文本记录".toByteArray())
            fun snapshot() = java.io.File(app.filesDir,"history-v1").listFiles()!!.associate { it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }
            val before = snapshot()
            val activity = startActivitySync(Intent(app,HistoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as HistoryActivity
            fun visible(): List<View> = nodes(activity.window.decorView).filter { it.isShown }
            fun click(title: String) { runOnMainSync { visible().filterIsInstance<Button>().first { it.text.toString() == title }.performClick() }; waitForIdleSync() }
            fun await(name: String, test: () -> Boolean) {
                val end = System.currentTimeMillis()+12000
                while (System.currentTimeMillis()<end) { var ok=false;runOnMainSync { ok=test() };if(ok){checkResult(true,name);return};Thread.sleep(60) }
                error(name)
            }
            fun previews() = visible().filterIsInstance<ImageView>().filter { it.id==R.id.history_image_thumbnail }
            await("all_filter_loads_real_image") { previews().firstOrNull()?.drawable is BitmapDrawable }
            click("图片")
            await("image_filter_loads_real_image") { previews().firstOrNull()?.drawable is BitmapDrawable }
            var first: ImageView? = null
            runOnMainSync {
                first=previews().first()
                val bitmap=(first!!.drawable as BitmapDrawable).bitmap
                checkResult(bitmap.width<=704 && bitmap.height<=448,"landscape_decode_is_bounded")
                checkResult(kotlin.math.abs(bitmap.width.toDouble()/bitmap.height-2.0)<.02,"landscape_keeps_aspect_ratio")
                checkResult(bitmap.getPixel(bitmap.width/4,bitmap.height/4)==Color.rgb(228,87,46),"preview_contains_source_pixels")
                checkResult(visible().filterIsInstance<TextView>().none { it.text.toString()=="可复制的合成文本记录" },"image_filter_excludes_text")
                val card=first!!.parent.parent as View
                nodes(card).filterIsInstance<Button>().first { it.text.toString()=="复制" }.performClick()
            }
            await("image_copy_action_still_succeeds") { visible().filterIsInstance<Button>().any { it.text.toString()=="已复制" } }
            var uri: android.net.Uri? = null
            runOnMainSync { uri=app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.uri }
            checkResult(uri!=null && app.contentResolver.openInputStream(uri!!)!!.use { it.readBytes() }.contentEquals(landscape),"copy_preserves_original_image_bytes")
            click("文本");checkResult(previews().isEmpty(),"text_filter_has_no_image_slots")
            for (i in 0..5) { click("图片");click("文本") }
            Thread.sleep(200);runOnMainSync { checkResult(previews().isEmpty(),"filter_switch_drops_stale_decode_results") }
            click("图片")
            await("images_reload_after_filter_switch") { previews().firstOrNull()?.drawable is BitmapDrawable }
            runOnMainSync { previews()[1].requestRectangleOnScreen(Rect(0,0,previews()[1].width,previews()[1].height),true) }
            await("jpeg_portrait_loads_when_scrolled_visible") { previews().getOrNull(1)?.drawable is BitmapDrawable }
            runOnMainSync {
                val bitmap=(previews()[1].drawable as BitmapDrawable).bitmap
                checkResult(bitmap.width<=704 && bitmap.height<=448,"portrait_decode_is_bounded")
                checkResult(kotlin.math.abs(bitmap.width.toDouble()/bitmap.height-.25)<.02,"portrait_keeps_aspect_ratio")
                previews().last().requestRectangleOnScreen(Rect(0,0,previews().last().width,previews().last().height),true)
            }
            await("corrupt_image_has_fallback_without_crash") { visible().filterIsInstance<TextView>().any { it.text.toString()=="图片预览不可用" } }
            checkResult(before==snapshot(),"previews_do_not_modify_encrypted_history_files")
            checkResult(app.filesDir.walkTopDown().none { it.isFile && (it.name.contains("thumbnail",true)||it.name.contains("thumb-",true)) },"previews_create_no_thumbnail_files")
            var retained=listOf<ImageView>()
            runOnMainSync { retained=previews();activity.finish() };waitForIdleSync()
            runOnMainSync { checkResult(retained.all { it.drawable==null },"leaving_history_releases_bitmap_references") }
            finish(android.app.Activity.RESULT_OK,Bundle().apply { putString("history_preview_results",results.toString()) })
        } catch (error: Throwable) {
            finish(android.app.Activity.RESULT_CANCELED,Bundle().apply { putString("history_preview_error",error.javaClass.simpleName+": "+error.message+" at "+error.stackTrace.firstOrNull { it.className.contains("clipmesh.android") }) })
        }
    }
}
