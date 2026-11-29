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

internal data class JsCheckResult(val status: String, val vx: Int, val vy: Int, val detail: String)

/** 事件驱动点击闭环: 滚动进入视口→MutationObserver+rAF 稳定→实时重定位→elementFromPoint+身份校验→fire; 重试上限3次; 失败显式拒绝 */
internal fun BrowserPage.clickWithEventDriven(i: Int, e: Element): String {
    var attempt = 0
    while (attempt < 3) {
        attempt++
        val (status, vx, vy, detail) = runScrollCheckJs(i, e)
        when {
            status == "OK" -> {
                val f = captureFingerprint()
                physicalTapViewport(vx, vy)
                val eff = waitClickEffect(f)
                return "已点击元素[$i]「${e.label}」(事件驱动闭环 @${vx},${vy} 视口坐标)$eff"
            }
            status == "LOST" -> {
                // 标记丢失: 重扫并按快照 label 匹配新索引后再走闭环
                val cnt = scanSync(2500)
                val j = matchLabel(e.label)
                if (j < 0) return "元素[$i]「${e.label}」滚动后标记丢失, 重扫($cnt)未匹配到同款, 未点击, 请重新 scan"
                val e2 = elements.getOrNull(j) ?: return "元素[$i]「${e.label}」重扫后索引[$j]越界, 未点击"
                val (s2, x2, y2, d2) = runScrollCheckJs(j, e2)
                if (s2 == "OK") {
                    val f = captureFingerprint()
                    physicalTapViewport(x2, y2)
                    val eff = waitClickEffect(f)
                    return "已点击元素[$i]→重扫后[$j]「${e2.label}」(事件驱动闭环 @${x2},${y2})$eff"
                }
                return "元素[$i]「${e.label}」重扫后[$j]「${e2.label}」定位仍失败($s2${if (d2.isNotBlank()) ":$d2" else ""}), 未点击, 请重新 scan"
            }
            status == "MISMATCH" || status == "IDMISMATCH" || status == "NOT_IN_VIEW" || status == "TIMEOUT" -> {
                if (attempt >= 3) {
                    return "元素[$i]「${e.label}」点击前校验未通过($status@$vx,$vy${if (detail.isNotBlank()) ":$detail" else ""}), 已重试${attempt}次, 未点击, 请重新 scan"
                }
                // 渲染中途抖动: 不等待的连续重试会打在同一帧, 小睡一拍让页面先稳定再校验
                Thread.sleep(400)
            }
            else -> return "元素[$i]「${e.label}」异常状态($status:$detail), 未点击"
        }
    }
    return "元素[$i]「${e.label}」点击失败, 未点击"
}

/** 注入滚动-稳定-校验 JS 并同步等待结果; 返回 (状态, 视口x, 视口y, 细节) */
internal fun BrowserPage.runScrollCheckJs(idx: Int, e: Element): JsCheckResult {
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    val snapKey = e.label.replace(Regex("\\s+"), " ").trim().take(12)
    val snapJson = "\"" + snapKey.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val js = buildScrollCheckJs(idx, snapJson)
    act.runOnUiThread { web.evaluateJavascript(js, null) }
    try { latch.await(6, java.util.concurrent.TimeUnit.SECONDS) } catch (e2: InterruptedException) {}
    val raw = actionResult
    if (raw.isBlank()) return JsCheckResult("TIMEOUT", 0, 0, "no-result")
    val m = Regex("^(OK|LOST|NOT_IN_VIEW|TIMEOUT|MISMATCH|IDMISMATCH)(?::([0-9]+),([0-9]+)(?::(.*))?)?$").find(raw.trim())
    if (m == null) return JsCheckResult("UNKNOWN", 0, 0, raw.take(60))
    return when (m.groupValues[1]) {
        "OK" -> JsCheckResult("OK", m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 0, "")
        else -> JsCheckResult(m.groupValues[1], m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 0, m.groupValues[4].take(60))
    }
}

/** 构造事件驱动滚动-校验 JS: scrollIntoView→MutationObserver+rAF 稳定→elementFromPoint+身份校验→返回状态 */
private fun buildScrollCheckJs(idx: Int, snapJson: String): String = """
(function(){
var i=$idx, snap=$snapJson;
function findScan(i,doc){
  var el=doc.querySelector('[data-scan="'+i+'"]');
  if(el) return el;
  var fs=doc.querySelectorAll('iframe');
  for(var j=0;j<fs.length;j++){
    try{var inner=findScan(i,fs[j].contentDocument); if(inner) return inner;}catch(e){}
  }
  return null;
}
function findScrollableAncestor(el){
  var cur=el.parentElement;
  while(cur&&cur!==document.documentElement){
    var st=getComputedStyle(cur);
    var oy=st.overflowY;
    if(oy==='scroll'||oy==='auto'||oy==='overlay'){return cur;}
    cur=cur.parentElement;
  }
  return null;
}
function docTxt(el){return ((el.innerText||el.getAttribute('aria-label')||'').replace(/\[object[^\]]*\]/g,'').trim()).replace(/\s+/g,' ');}
var el=findScan(i,document);
if(!el){daBridge.onActionResult('LOST');return;}
var scroller=findScrollableAncestor(el);
try{el.scrollIntoView({block:'center',inline:'nearest',behavior:'instant'});}catch(e){try{el.scrollIntoView(true);}catch(e2){}}
var dirty=false;
var observer=null;
try{
  observer=new MutationObserver(function(muts){
    for(var k=0;k<muts.length;k++){
      var m=muts[k];
      if(m.type==='childList'){
        for(var j=0;j<m.removedNodes.length;j++){
          var n=m.removedNodes[j];
          if(n===el||(n.contains&&n.contains(el))){dirty=true;}
        }
      }
      if(m.type==='attributes'&&m.target===el&&m.attributeName==='data-scan'){dirty=true;}
    }
  });
  observer.observe(el,{childList:true,subtree:true,attributes:true,attributeFilter:['data-scan']});
  if(scroller&&scroller!==document.documentElement){
    observer.observe(scroller,{childList:true,subtree:true});
  }
}catch(e){}
var stable=0,last=null,frames=330,ended=false,hitFail=0;
function finish(s){if(ended)return;ended=true;try{if(observer)observer.disconnect();}catch(e){}daBridge.onActionResult(s);}
function check(){
  if(ended)return;
  var cur=findScan(i,document);
  if(!cur){finish('LOST');return;}
  if(dirty){dirty=false;stable=0;}
  var r=cur.getBoundingClientRect();
  if(r.width<1&&r.height<1){stable=0;}
  else if(last&&Math.abs(r.top-last.top)<1&&Math.abs(r.left-last.left)<1){
    stable++;
    if(stable>=2){
      var vx=Math.round(r.left+r.width/2);
      var vy=Math.round(r.top+r.height/2);
      var vw=window.innerWidth||document.documentElement.clientWidth||360;
      var vh=window.innerHeight||document.documentElement.clientHeight||603;
      if(!(vx>=0&&vx<vw&&vy>=0&&vy<vh)){finish('NOT_IN_VIEW');return;}
      var hit=document.elementFromPoint(vx,vy);
      var hs=null;
      if(hit){var h2=hit;while(h2&&h2!==document.documentElement){if(h2.hasAttribute&&h2.hasAttribute('data-scan')){hs=h2.getAttribute('data-scan');break;}h2=h2.parentElement;}}
      if(hs!==null&&hs===String(i)){
        if(snap){
          var now=docTxt(cur).slice(0,120);
          if(now&&now.indexOf(snap)<0){finish('IDMISMATCH:'+vx+','+vy+':'+now.slice(0,30));return;}
        }
        finish('OK:'+vx+','+vy); return;
      }
      // 命中点暂未落到目标(懒加载占位/覆盖层): 等待其消失, 连续失败超阈值才判 MISMATCH
      hitFail++;
      if(hitFail>=100){finish('MISMATCH:'+vx+','+vy+':'+(hs||'none'));return;}
      last=null; stable=0;
      if(--frames<=0){finish('TIMEOUT');return;}
      requestAnimationFrame(check); return;
    }
  }else{stable=0;}
  last={top:r.top,left:r.left};
  if(--frames<=0){finish('TIMEOUT');return;}
  requestAnimationFrame(check);
}
requestAnimationFrame(check);
setTimeout(function(){finish('TIMEOUT');},6000);
})();
""".trimIndent()

/** 直接按视口坐标物理注入一次触摸(DOWN+UP), 不做滚动; 供事件驱动路径在落点校验通过后调用 */
internal fun BrowserPage.physicalTapViewport(vx: Int, vy: Int): Boolean {
    val gate = CountDownLatch(1)
    act.runOnUiThread {
        try {
            val vw = web.width; val vh = web.height
            if (vw <= 0 || vh <= 0) { paintStatus(act.getString(R.string.br_click_view_not_ready)); return@runOnUiThread }
            val s = web.scale.toFloat()
            val sx = (vx * s).roundToInt().coerceIn(0, vw - 1)
            val sy = (vy * s).roundToInt().coerceIn(0, vh - 1)
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, sx.toFloat(), sy.toFloat(), 0)
            val up = MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, sx.toFloat(), sy.toFloat(), 0)
            web.onTouchEvent(down)
            web.onTouchEvent(up)
            down.recycle(); up.recycle()
            paintStatus(act.getString(R.string.br_tapped, sx, sy))
        } finally { gate.countDown() }
    }
    try { gate.await(1, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    return true
}

/** 向浏览器页第 N 个已识别元素(输入框)输入文本; data-scan 标记优先定位, 兜底按扫描时视口坐标 elementFromPoint(仅接受输入类元素)。
 *  普通 input/textarea 走原生 value setter+input/change(受控组件兼容); contenteditable 富文本(TipTap/ProseMirror 等)
 *  走选区全选+execCommand insertText(经编辑器自身事务, value setter 对非输入元素抛 Illegal invocation)。同步返回真实回执。 */
