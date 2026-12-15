package io.github.aixtin.nyral

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * 记忆日记页 — WebView 装原型(assets/diary.html), 视觉零改动。
 * Bridge: getPages() 实时读库返回日记页 JSON; exitBook() 关页。
 * v17: saveDiaryPage(编辑定稿+修订入记忆) / deleteDiaryPage(撕页不再生) / clearDiaryAll(连记忆一起清)。
 * 返回键走页面内 handleBack(): 目录开着关目录, 书开着合书, 否则退出。
 */
class DiaryActivity : Activity() {

    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)

        web = WebView(this).apply {
            setBackgroundColor(0xFF0C0914.toInt())
            settings.javaScriptEnabled = true
            webViewClient = WebViewClient()
            addJavascriptInterface(Bridge(), "Android")
        }
        // targetSdk 36 强制 edge-to-edge(2026-12-15): WebView 直接铺满会与系统状态栏/导航栏重叠,
        // 参照 Ui.pageRoot 的做法, 根布局消费状态栏+导航栏 inset(底色与页面一致, 让出区域无色差)
        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0C0914.toInt())
            if (Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
                    val bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                    v.setPadding(0, top, 0, bottom)
                    insets
                }
            }
        }
        root.addView(web!!, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        web?.loadUrl("file:///android_asset/diary.html")
    }

    inner class Bridge {
        /** 全部日记页(按日期升序), 每次实时读库 */
        @JavascriptInterface
        fun getPages(): String {
            return try {
                val pages = MemoryDb(this@DiaryActivity).diaryPages()
                val arr = org.json.JSONArray()
                for (p in pages) {
                    arr.put(org.json.JSONObject()
                        .put("date", p.date)
                        .put("title", p.title)
                        .put("final", p.final)
                        .put("prose", org.json.JSONArray(p.prose))
                        .put("daylog", org.json.JSONArray().apply { p.daylog.forEach { put(org.json.JSONObject().put("t", it.t).put("text", it.text)) } }))
                }
                arr.toString()
            } catch (e: Exception) {
                "[]"
            }
        }

        /** 编辑保存: 定稿页(重写跳过) + 修订内容写入记忆库(AI 检索可见) */
        @JavascriptInterface
        fun saveDiaryPage(date: String, title: String, proseJson: String, daylogJson: String) {
            try {
                val db = MemoryDb(this@DiaryActivity)
                db.saveDiaryPageFinal(date, title, proseJson, daylogJson)
                writeRevision(db, date, proseJson, daylogJson)
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "日记编辑保存失败 $date: ${e.message}")
            }
        }

        /** 删除本页: 撕页不删记忆, 该日期不再生成 */
        @JavascriptInterface
        fun deleteDiaryPage(date: String) {
            try {
                MemoryDb(this@DiaryActivity).deleteDiaryPage(date)
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "日记删页失败 $date: ${e.message}")
            }
        }

        /** 清空日记: 日记页 + 不再生成名单 + 记忆库(原文+索引)一起清 */
        @JavascriptInterface
        fun clearDiaryAll() {
            try {
                val db = MemoryDb(this@DiaryActivity)
                db.clearAll()
                db.clearDiaryTables()
            } catch (e: Exception) {
                LogStore.w(LogStore.MEM, "日记清空失败: ${e.message}")
            }
        }

        @JavascriptInterface
        fun exitBook() {
            runOnUiThread { finish() }
        }

        /** 用户修订入记忆: 无代词红线不破 —— 前缀点明「我」指 Nyral; 向量本地生成, 未就绪则跳过(书页仍已定稿) */
        private fun writeRevision(db: MemoryDb, date: String, proseJson: String, daylogJson: String) {
            val parts = ArrayList<String>()
            try {
                val prose = org.json.JSONArray(proseJson)
                for (i in 0 until prose.length()) {
                    val s = prose.optString(i)
                    if (s.isNotBlank()) parts.add(s)
                }
            } catch (e: Exception) { }
            try {
                val daylog = org.json.JSONArray(daylogJson)
                for (i in 0 until daylog.length()) {
                    val o = daylog.optJSONObject(i) ?: continue
                    val t = o.optString("t")
                    val text = o.optString("text")
                    if (text.isNotBlank()) parts.add(if (t.isBlank()) text else "$t $text")
                }
            } catch (e: Exception) { }
            if (parts.isEmpty()) return
            val content = "【用户修订 Nyral 日记 $date, 文中「我」指 Nyral】\n" + parts.joinToString("\n")
            val vec = MemoryKeeper.embedOnce(content) ?: run {
                LogStore.w(LogStore.MEM, "日记修订未入记忆(语义模型未就绪): $date")
                return
            }
            db.add(content, vec, "记忆日记")
            LogStore.i(LogStore.MEM, "日记修订已入记忆: $date")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w == null) { super.onBackPressed(); return }
        w.evaluateJavascript("handleBack()", null)
    }

    override fun onResume() {
        super.onResume()
        // webview 就绪前跳过; onPageFinished 后页面自己会 reloadPages 一次
        web?.evaluateJavascript("if (typeof reloadPages === 'function') reloadPages();", null)
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
