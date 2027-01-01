package io.github.aixtin.nyral.browser

import java.util.concurrent.CountDownLatch
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.model.LocalEngine

internal data class Element(val x: Int, val y: Int, val w: Int, val h: Int, val label: String)

/**
 * 同步扫描页面元素: 注入 JS 扫描器并阻塞等待 onElements 回填完成(超时兜底)。
 * 由非 UI 线程调用(DebugServer 工作线程 / LocalEngine 工具线程), 回填在 UI 线程 onElements 完成。
 * 返回识别到的元素数; 页面无地址立即返回当前数。
 */
internal fun BrowserPage.scanSync(timeoutMs: Long): Int {
    paintStatus("扫描页面")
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
    // 正文为空多半页面还没渲染完, 等一小会儿重读一次(2026-12-24)
    if (textResult.isBlank()) {
        Thread.sleep(800)
        val latch2 = CountDownLatch(1)
        act.runOnUiThread {
            textLatch = latch2
            web.evaluateJavascript("(function(){var t=document.body?document.body.innerText:'';daBridge.onPageText((t||'').slice(0,3000));})();", null)
        }
        try { latch2.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    }
    return textResult.ifBlank { "页面暂无可见文本(已等渲染重读仍为空, 可用 scan 看元素)" }
}

/** 滚动浏览器页(正数向下, 负数向上), 供 browser_scroll 工具
 *  滚动目标自动判定: 窗口与嵌套滚动容器中取"视口可见占位面积"最大者(正在看的内容区优先),
 *  fixed/sticky(吸顶吸底栏/悬浮件)一律排除, 防滚动被装饰容器或屏幕外长列表劫持;
 *  回报正则允许负值, 修复负方向滚动只回"已发出"不回实际滚动量的静默问题;
 *  页面无可滚动区域(整页已在视口内/弹窗锁滚/仍在加载)与已到边界分开提示 */
internal fun BrowserPage.scrollBySync(delta: Int): String {
    paintStatus(if (delta > 0) "向下滚动" else "向上滚动")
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
