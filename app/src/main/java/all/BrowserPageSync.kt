package io.github.aixtin.nyral

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.net.Uri
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class Element(val x: Int, val y: Int, val w: Int, val h: Int, val label: String)

/**
 * 同步扫描页面元素: 注入 JS 扫描器并阻塞等待 onElements 回填完成(超时兜底)。
 * 由非 UI 线程调用(DebugServer 工作线程 / LocalEngine 工具线程), 回填在 UI 线程 onElements 完成。
 * 返回识别到的元素数; 页面无地址立即返回当前数。
 */
internal fun BrowserPage.scanSync(timeoutMs: Long): Int {
    val latch = CountDownLatch(1)
    act.runOnUiThread {
        scanLatch = latch
        val u = runCatching { web.url }.getOrNull()
        if (u.isNullOrBlank()) { latch.countDown(); return@runOnUiThread }
        injectScanner()
    }
    try { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    return elements.size
}

/** 提取整页可见文本(截断 3000 字), 供 browser_text 工具: 元素扫不到时让 AI 至少能读到页面内容 */
internal fun BrowserPage.fetchTextSync(timeoutMs: Long): String {
    val latch = CountDownLatch(1)
    act.runOnUiThread {
        textLatch = latch
        val u = runCatching { web.url }.getOrNull()
        if (u.isNullOrBlank()) { latch.countDown(); return@runOnUiThread }
        web.evaluateJavascript("(function(){var t=document.body?document.body.innerText:'';daBridge.onPageText((t||'').slice(0,3000));})();", null)
    }
    try { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    return textResult.ifBlank { "页面暂无可见文本" }
}

/** 滚动浏览器页(正数向下, 负数向上), 供 browser_scroll 工具
 *  滚动目标自动判定: 窗口与嵌套滚动容器中取"视口可见占位面积"最大者(正在看的内容区优先),
 *  fixed/sticky(吸顶吸底栏/悬浮件)一律排除, 防滚动被装饰容器或屏幕外长列表劫持;
 *  回报正则允许负值, 修复负方向滚动只回"已发出"不回实际滚动量的静默问题;
 *  页面无可滚动区域(整页已在视口内/弹窗锁滚/仍在加载)与已到边界分开提示 */
internal fun BrowserPage.scrollBySync(delta: Int): String {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    act.runOnUiThread {
        web.evaluateJavascript(
            "(function(){" +
            "function range(n){try{return Math.max(0,n.scrollHeight-n.clientHeight);}catch(e){return 0;}}" +
            "var vw=window.innerWidth||document.documentElement.clientWidth||0;" +
            "var vh=window.innerHeight||document.documentElement.clientHeight||0;" +
            "var se=document.scrollingElement||document.documentElement;" +
            "var best=null,bestR=range(se),bestA=bestR>0?vw*vh:0;" +
            "try{" +
            " var els=document.querySelectorAll('*');" +
            " for(var i=0;i<els.length;i++){" +
            "  var el=els[i];" +
            "  if(el.scrollHeight-el.clientHeight<24)continue;" +
            "  var oy=getComputedStyle(el).overflowY;" +
            "  if(oy!=='scroll'&&oy!=='auto'&&oy!=='overlay')continue;" +
            "  var ps=getComputedStyle(el).position;" +
            "  if(ps==='fixed'||ps==='sticky')continue;" +
            "  var rg=range(el);" +
            "  if(rg<=0)continue;" +
            "  var r=el.getBoundingClientRect();" +
            "  var x1=Math.max(r.left,0),y1=Math.max(r.top,0);" +
            "  var x2=Math.min(r.right,vw),y2=Math.min(r.bottom,vh);" +
            "  if(x2<=x1||y2<=y1)continue;" +
            "  var a=(x2-x1)*(y2-y1);" +
            "  if(a>bestA||(a===bestA&&rg>bestR)){best=el;bestA=a;bestR=rg;}" +
            " }" +
            "}catch(e){}" +
            "var node=best||se;" +
            "var before=node.scrollTop;" +
            "try{node.scrollBy(0," + delta + ");}catch(e){try{node.scrollTop=before+" + delta + ";}catch(e2){}}" +
            "var after=node.scrollTop;" +
            "daBridge.onActionResult('sc:'+Math.round(after-before)+':'+Math.round(after)+':'+Math.round(bestR)+':'+(best?'inner':'window'));" +
            "})();", null)
    }
    try { latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    actionLatch = null
    val m = Regex("^sc:(-?[0-9]+):(-?[0-9]+):(-?[0-9]+):(inner|window)$").find(actionResult.trim())
    if (m == null) return "滚动指令已发出($delta), 页面未回报实际滚动量, 可重扫确认位置"
    val actual = m.groupValues[1].toInt()
    val pos = m.groupValues[2].toInt()
    val max = m.groupValues[3].toInt()
    val who = if (m.groupValues[4] == "inner") "嵌套滚动容器" else "页面主文档"
    return if (actual != 0)
        "已滚动: 实际 $actual/请求 $delta(目标=$who, 当前进度 $pos/$max)"
    else if (max == 0)
        "未滚动: 页面当前无可滚动区域(可能整页已在视口内/弹窗锁定/仍在加载, 进度 0/0), 可稍后重试或重扫确认"
    else
        "未滚动: 已到滚动边界(目标=$who, 当前进度 $pos/$max); 若页面主体未动, 可先 scan 后换方向或调整步长"
}

/** 当前已识别元素快照(视口坐标), 供调试接口返回 JSON */
internal fun BrowserPage.elementsSnapshot(): List<Map<String, Any>> =
    elements.mapIndexed { i, e -> mapOf("index" to i, "x" to e.x, "y" to e.y, "w" to e.w, "h" to e.h, "label" to e.label) }

/** AI 可读元素清单: "共N个: [i]「label」(x,y wxh)", 供 browser_scan 工具返回 */
internal fun BrowserPage.snapshotText(): String {
    if (elements.isEmpty()) return "页面暂无识别到可操作元素(可能动态加载中)。建议: 1)稍等1秒再调 browser(action=scan) 重扫; 2)用 browser(action=text) 读取整页文字; 3)用 browser(action=scroll) 滚动页面后再 browser(action=scan); 仍无则页面可能纯展示, 可考虑 web(action=search) 补充"
    val sb = StringBuilder("页面共识别 ${elements.size} 个可操作元素(视口坐标, 滚动页面后坐标会变, 应重新 scan):\n")
    for ((i, e) in elements.withIndex()) {
        sb.append("[$i]「${e.label}」 坐标(${e.x},${e.y}) 尺寸${e.w}x${e.h}\n")
    }
    return sb.toString().trimEnd()
}


