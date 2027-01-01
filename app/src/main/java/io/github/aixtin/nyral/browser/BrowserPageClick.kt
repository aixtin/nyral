package io.github.aixtin.nyral.browser

import java.util.concurrent.CountDownLatch
import kotlin.math.roundToInt
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now

/** 点击浏览器页第 N 个已识别元素: 物理触摸注入, 绕开站点 isTrusted 反自动化拦截; 元素坐标为视口坐标
 *  防错位+生效确认闭环: 先 data-scan 实时重定位+身份校验+覆盖层检测(elementFromPoint 命中点须属于目标, 被遮挡直接拒点);
 *  点击后以页面指纹(URL/标题/正文长度)轮询确认状态真实变化, 无变化如实回报"可能未生效", 杜绝"报成功≠生效";
 *  目标在视口外/标记丢失则走事件驱动(滚动进入视口→MutationObserver+rAF 确认稳定→实时重定位→elementFromPoint+身份校验→再 fire) */
/** 按文字点击(2026-12-25): 先重扫, label 精确匹配优先, 其次包含匹配取第一个; 多个精确匹配报出来不乱点 */
internal fun BrowserPage.clickText(text: String): String {
    scanSync(4000)
    val exact = elements.withIndex().filter { it.value.label.trim() == text.trim() }
    if (exact.size > 1) return "文字「$text」匹配到 ${exact.size} 个元素(index=${exact.joinToString(",") { it.index.toString() }}), 请改用 index 指定"
    val hit = exact.firstOrNull()
        ?: elements.withIndex().firstOrNull { it.value.label.contains(text.trim()) }
        ?: return "页面上没有文字含「$text」的元素(共 ${elements.size} 个), 先 scan 看看"
    return clickIndex(hit.index)
}

/** 点击入口: 只有小变化(失焦吃掉点击)时自动补点一次(2026-12-25); 补点前重扫按 label 对位, 对不上就不补 */
internal fun BrowserPage.clickIndex(i: Int): String {
    val label = elements.getOrNull(i)?.label.orEmpty()
    val first = clickIndexOnce(i)
    if (!first.contains("只有小变化")) return first
    scanSync(4000)
    val j = matchLabel(label)
    if (j < 0) return first + "; 自动补点未执行(重扫后找不到同名元素)"
    val second = clickIndexOnce(j)
    return first + "; 已自动补点一次 -> " + second
}

internal fun BrowserPage.clickIndexOnce(i: Int): String {
    val e = elements.getOrNull(i) ?: return "索引越界(共 ${elements.size} 个)"
    paintStatus("点击「${e.label}」")
    // 快速路径: data-scan 实时重定位 + 身份校验 + 覆盖层检测
    val t = locateByScan(i, e)
    if (t != null) {
        if (t.occ.isNotBlank()) return "拒点: 元素[$i]「${e.label}」中心被页面覆盖层遮挡(遮挡者: ${t.occ}), 未点击; 建议先关闭覆盖层或重新 scan"
        val (vw, vh) = viewSize()
        if (vw > 0 && vh > 0 && t.x in 0 until vw && t.y in 0 until vh) {
            physicalTapViewport(t.x, t.y)
            val eff = waitClickEffect(t.fp)
            return "已点击元素[$i]「${e.label}」(data-scan 实时定位 @${t.x},${t.y} 视口坐标)$eff"
        }
        // 目标在视口外: 先尝试 scrollIntoView 滚入后物理点; 窄屏 overflow 裁剪、滚不进来的(如文章行的溢出菜单⋯)
        // 用程序化 el.click() 展开(弹出的菜单在屏内, 重新 scan 即可选)
        when (revealOffscreen(i)) {
            "prog" -> return "元素[$i]「${e.label}」在可视区外(窄屏布局溢出且无法滚入), 已程序化触发点击; 若弹出菜单, 请重新 scan 后选择其中项目"
            "inview", "scrolled" -> {
                val (vw2, vh2) = viewSize()
                val t2 = locateByScan(i, e)
                if (t2 != null && t2.occ.isBlank() && vw2 > 0 && vh2 > 0 && t2.x in 0 until vw2 && t2.y in 0 until vh2) {
                    physicalTapViewport(t2.x, t2.y)
                    val eff2 = waitClickEffect(t2.fp)
                    return "已点击元素[$i]「${e.label}」(滚入视口后定位 @${t2.x},${t2.y})$eff2"
                }
                return clickWithEventDriven(i, e)
            }
            else -> return clickWithEventDriven(i, e)
        }
    }
    // data-scan 标记已丢失(节点被移除/重扫重建): 事件驱动内部会按快照 label 重扫匹配
    return clickWithEventDriven(i, e)
}

/** WebView 当前可视尺寸(CSS px) */
internal fun BrowserPage.viewSize(): Pair<Int, Int> {
    val gate = CountDownLatch(1)
    var vw = 0; var vh = 0; var sc = 1f
    act.runOnUiThread {
        try { vw = web.width; vh = web.height; sc = web.scale.toFloat() } finally { gate.countDown() }
    }
    try { gate.await(1, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    return Pair(if (sc > 0f) (vw / sc).roundToInt() else vw, if (sc > 0f) (vh / sc).roundToInt() else vh)
}

/** 视口外元素处置: 已在视口返回 inview; 否则先 scrollIntoView, 300ms 后进入视口=scrolled(调用方重新物理定位点击);
 *  仍在视口外(窄屏 overflow:hidden 裁掉、滚不进来的溢出菜单按钮)=程序化 el.click() 展开后回 prog; 元素丢失=no-element */
internal fun BrowserPage.revealOffscreen(i: Int): String {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    act.runOnUiThread {
        web.evaluateJavascript(
            "(function(){var i=$i;" +
            "function findScan(i,doc){" +
            "  var el=doc.querySelector('[data-scan=\"'+i+'\"]');" +
            "  if(el) return el;" +
            "  var fs=doc.querySelectorAll('iframe');" +
            "  for(var j=0;j<fs.length;j++){try{var inner=findScan(i,fs[j].contentDocument);if(inner)return inner;}catch(e){}" +
            "  return null;" +
            "}" +
            "var el=findScan(i,document);" +
            "if(!el){daBridge.onActionResult('no-element');return;}" +
            "function inView(){var r=el.getBoundingClientRect();return r.width>0&&r.height>0&&r.top>=0&&r.left>=0&&r.bottom<=window.innerHeight&&r.right<=window.innerWidth;}" +
            "if(inView()){daBridge.onActionResult('inview');return;}" +
            "try{el.scrollIntoView({block:'center',inline:'center',behavior:'instant'});}catch(e){try{el.scrollIntoView();}catch(e2){}}" +
            "setTimeout(function(){" +
            "  if(inView()){daBridge.onActionResult('scrolled');}" +
            "  else{try{el.click();daBridge.onActionResult('prog');}catch(err){daBridge.onActionResult('no-element');}}" +
            "},300);" +
            "})();", null)
    }
    try { latch.await(1200, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    actionLatch = null
    val r = actionResult.trim()
    return if (r in setOf("inview", "scrolled", "prog", "no-element")) r else "no-element"
}

/** 快路径定位结果: 中心视口坐标 + 覆盖层描述 + 点击前页面指纹(URL/标题/正文长度) */
internal data class ClickTarget(val x: Int, val y: Int, val occ: String, val fp: Array<String>)

/** data-scan 实时重定位 + 身份校验 + 覆盖层检测 + 页面指纹采集; 返回点击中心视口坐标; 定位失败/身份不符返回 null */
internal fun BrowserPage.locateByScan(i: Int, e: Element): ClickTarget? {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    act.runOnUiThread {
        web.evaluateJavascript(
            "(function(){var i=" + i + ";" +
            "function findScan(i,doc){" +
            "  var el=doc.querySelector('[data-scan=\"'+i+'\"]');" +
            "  if(el) return el;" +
            "  var fs=doc.querySelectorAll('iframe');" +
            "  for(var j=0;j<fs.length;j++){" +
            "    try{var inner=findScan(i,fs[j].contentDocument); if(inner) return inner;}catch(e){}" +
            "  }" +
            "  return null;" +
            "}" +
            "var el=findScan(i,document);" +
            "if(!el){daBridge.onActionResult('NO_ELEMENT');return;}" +
            "var r=el.getBoundingClientRect();" +
            "var vx=Math.round(r.left+r.width/2), vy=Math.round(r.top+r.height/2);" +
            "var nowTxt=((el.innerText||el.getAttribute('aria-label')||'').trim()).replace(/\\s+/g,' ').replace(/\\|/g,'/');" +
            // 覆盖层检测: 命中点元素须属于目标(自身/子孙/祖先), 否则目标被遮挡, 拒点并上报遮挡者
            "var occ='';" +
            "try{var hit=document.elementFromPoint(vx,vy);" +
            "if(hit&&hit!==el&&!el.contains(hit)&&!hit.contains(el)){" +
            "occ=(hit.tagName||'')+' '+(hit.innerText||hit.getAttribute('aria-label')||'').trim().slice(0,20).replace(/\\|/g,'/');}}catch(e){}" +
            "var h='',t='';var l=0;" +
            "try{h=location.href.slice(0,120).replace(/\\|/g,'%7C');}catch(e){}" +
            "try{t=(document.title||'').slice(0,40).replace(/\\|/g,'%7C');}catch(e){}" +
            "try{l=document.body?document.body.innerText.length:0;}catch(e){}" +
            "try{window.__nyralLines={};document.body.innerText.split('\\n').forEach(function(s){s=s.trim();if(s.length>3)window.__nyralLines[s]=1;});}catch(e){}" +
            "daBridge.onActionResult(vx+','+vy+'|'+nowTxt.slice(0,120)+'|'+occ+'|'+h+'|'+t+'|'+l);})();", null)
    }
    try { latch.await(800, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    val raw = actionResult
    if (raw == "NO_ELEMENT" || raw.isBlank()) return null
    val parts = raw.split("|")
    if (parts.size < 6) return null
    val snap = e.label.replace(Regex("\\s+"), " ").trim()
    val now = parts[1].replace(Regex("\\s+"), " ").trim()
    if (snap.length >= 4 && !now.contains(snap.take(12))) return null
    val c = parts[0].split(",")
    if (c.size != 2) return null
    val x = c[0].toIntOrNull() ?: return null
    val y = c[1].toIntOrNull() ?: return null
    return ClickTarget(x, y, parts[2].trim(), arrayOf(parts[3], parts[4], parts[5]))
}

/** 采集当前页面指纹(URL/标题/正文长度), 供点击生效确认前后对比; 失败返回空占位 */
internal fun BrowserPage.captureFingerprint(): Array<String> {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    act.runOnUiThread {
        web.evaluateJavascript(
            "(function(){var h='',t='';var l=0;" +
            "try{h=location.href.slice(0,120).replace(/\\|/g,'%7C');}catch(e){}" +
            "try{t=(document.title||'').slice(0,40).replace(/\\|/g,'%7C');}catch(e){}" +
            "try{l=document.body?document.body.innerText.length:0;}catch(e){}" +
            "try{window.__nyralLines={};document.body.innerText.split('\\n').forEach(function(s){s=s.trim();if(s.length>3)window.__nyralLines[s]=1;});}catch(e){}" +
            "daBridge.onActionResult('FP:'+h+'|'+t+'|'+l);})();", null)
    }
    try { latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    val raw = actionResult
    if (!raw.startsWith("FP:")) return arrayOf("", "", "0")
    val p = raw.substring(3).split("|")
    return if (p.size == 3) arrayOf(p[0], p[1], p[2]) else arrayOf("", "", "0")
}

/** 点击后生效确认: 以页面指纹轮询 1.5 秒, 状态变化/无变化/超时均如实回报, 供调用方决定是否重扫 */
internal fun BrowserPage.waitClickEffect(fp: Array<String>): String {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    val hu = fp[0].replace("\\", "\\\\").replace("\"", "\\\"")
    val ti = fp[1].replace("\\", "\\\\").replace("\"", "\\\"")
    act.runOnUiThread {
        web.evaluateJavascript(
            "(function(){var hu=\"$hu\",ti=\"$ti\",L=" + fp[2] + ",t0=Date.now();" +
            "function fp(){try{return location.href.slice(0,120).replace(/\\|/g,'%7C')+'|'+(document.title||'').slice(0,40).replace(/\\|/g,'%7C')+'|'+(document.body?document.body.innerText.length:0);}catch(e){return 'E';}}" +
            "var minor=false;" +
            // 生效判定收紧(2026-12-25): URL/标题变了才算跳转; 正文长度大变(>200字且>20%)算内容变化;
            // 失焦收起联想这类小抖动只记 minor, 继续等满 3 秒, 不许乐观报已变化
            "(function ck(){var c=fp();" +
            "if(c!=='E'){var q=c.split('|');" +
            "if(q[0]!==hu||q[1]!==ti){daBridge.onActionResult('EFF:NAV');return;}" +
            "var d=Math.abs((parseInt(q[2])||0)-L);" +
            "if(d>200&&d>L*0.2){daBridge.onActionResult('EFF:CONTENT');return;}" +
            // 标签页切换(2026-12-25): URL/标题/长度都不变但正文行换了一批, 新增行占比过线算内容变化
            "try{var base=window.__nyralLines||{},tot=0,nw=0;" +
            "document.body.innerText.split('\\n').forEach(function(s){s=s.trim();if(s.length>3){tot++;if(!base[s])nw++;}});" +
            "if(nw>=6&&tot>0&&nw/tot>0.12){daBridge.onActionResult('EFF:CONTENT');return;}" +
            "if(nw>0)minor=true;}catch(e){}" +
            "if(d>0)minor=true;}" +
            "if(Date.now()-t0>=3000){daBridge.onActionResult(minor?'EFF:MINOR':'EFF:NO');return;}" +
            "setTimeout(ck,150);})();})();", null)
    }
    try { latch.await(4, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    actionLatch = null
    val raw = actionResult.trim()
    if (raw == "EFF:NAV") return "; 生效确认: 页面已跳转"
    if (raw == "EFF:CONTENT") return "; 生效确认: 页面内容已变化"
    if (raw == "EFF:MINOR") return "; 生效确认: 只有小变化(可能是失焦/联想收起), 未确认跳转, 先重扫核实再决定点不点"
    if (raw == "EFF:NO") return "; 生效确认: 未确认(3秒内URL/标题/正文未变), 可能已生效只是页面慢, 先重扫核实再决定点不点"
    // 回调丢失(多为页面跳转杀掉待执行的 JS): 以当前 URL 对比兜底
    val nowUrl = getUrlSync()
    return if (nowUrl.isNotBlank() && fp[0].isNotBlank() && nowUrl.take(120) != fp[0]) "; 生效确认: 页面已跳转"
    else "; 生效确认: 检测超时未能确认, 建议重扫核实"
}

/** 当前页面 URL(UI 线程读取, 短超时) */
internal fun BrowserPage.getUrlSync(): String {
    val gate = CountDownLatch(1)
    var u = ""
    act.runOnUiThread { try { u = web.url ?: "" } finally { gate.countDown() } }
    try { gate.await(600, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
    return u
}

/** 按快照 label 前12字在重扫结果中匹配索引; 未匹配返回 -1 */
internal fun BrowserPage.matchLabel(label: String): Int {
    val key = label.replace(Regex("\\s+"), " ").trim().take(12)
    if (key.length < 2) return -1
    for ((i, e) in elements.withIndex()) {
        val lbl = e.label.replace(Regex("\\s+"), " ").trim()
        if (lbl.contains(key)) return i
    }
    return -1
}

/** JS 滚动-稳定-校验结果 */
