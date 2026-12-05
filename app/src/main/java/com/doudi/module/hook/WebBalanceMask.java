package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

/**
 * 「总资产」详情页（抖音零钱 / 我的收入 / 活动红包）的余额伪装。
 *
 * 这一页和钱包首页完全是两套技术：
 *   钱包首页 = Lynx（native 自绘，Java 侧拦不到，只能像素覆盖）
 *   总资产页 = com.ss.android.ugc.aweme/.bullet.ui.BulletContainerActivity
 *              内部是 SSWebView，也就是 H5 网页
 *
 * 既然是网页，最干净的改法就是注入 JavaScript：
 * 直接改 DOM 里的文本节点，页面自己重排，字号、颜色、对齐全都天然正确，
 * 不存在覆盖方案的坐标错位问题，也不怕换机型换分辨率。
 *
 * 为什么不用 evaluateJavascript 直接改某个 class/id：
 * 这类页面的 DOM 结构由前端打包产物决定，class 名是随机的（如 a1b2c3），
 * 按选择器写死等于把版本号焊死在代码里。所以这里改成「按文本内容匹配」——
 * 只要某个叶子节点的文字整体是一个金额（0.00 / 1,234.56 这种），就替换掉。
 */
public final class WebBalanceMask {

    private static final String TAG = "DouDi/Web";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 已经注入过的 WebView，避免重复注入导致 observer 越挂越多。 */
    private static volatile WebView injected;

    private WebBalanceMask() {
    }

    /** 页面恢复时调用：找到 WebView 就注入。 */
    public static void apply(Activity activity) {
        if (activity == null || !Config.balanceMasked()) {
            return;
        }
        String value = Config.balanceMaskedValue();
        if (value == null) {
            return;
        }
        // H5 是异步渲染的，页面刚起来时 DOM 还没建好，所以隔几段时间多试几次。
        for (long delay : new long[]{0, 80, 160, 260, 400, 600, 900, 1300, 1800, 2500, 3400}) {
            MAIN.postDelayed(() -> inject(activity, value), delay);
        }
    }

    public static void reset() {
        injected = null;
    }

    private static void inject(Activity activity, String value) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        WebView webView = findWebView(activity);
        if (webView == null) {
            return;
        }
        try {
            webView.evaluateJavascript(buildScript(), null);
            if (injected != webView) {
                injected = webView;
                Logs.add("资产伪装：零钱=" + money(Config.assetChange())
                        + " 收入=" + money(Config.assetIncome())
                        + " 红包=" + money(Config.assetRedPacket())
                        + " 总资产=" + value);
            }
        } catch (Throwable t) {
            Logs.error("资产伪装注入失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 生成注入脚本。
     *
     * 页面上四个数字的关系是「总资产 = 抖音零钱 + 我的收入 + 活动红包」，
     * 所以这里**不各自独立赋值**，而是按配置的三项明细赋值、总资产等于三者之和，
     * 保证页面上任何一处数字都对得上账。
     *
     * 角色识别靠字号：这页「我的资产」的字号约为下面三行明细的 3 倍，
     * 是区分总资产和明细最稳定的特征（class 名是前端打包随机生成的，写死等于焊死版本号）。
     *
     * 明细之间按「行在页面上的先后顺序」对应：
     *   第一行 = 抖音零钱，第二行 = 我的收入，第三行 = 活动红包。
     * 这个顺序在页面上是固定的，比找文案匹配更省事也更快。
     */
    private static String buildScript() {
        String total = Config.balanceMaskedValue();
        if (total == null) {
            total = "";
        }
        return "(function(){"
                + "var TOTAL=" + quote(total) + ";"
                + "var MAP=[['\u6296\u97f3\u96f6\u94b1'," + item(Config.assetChange()) + "],"
                + "['\u6211\u7684\u6536\u5165'," + item(Config.assetIncome()) + "],"
                + "['\u6d3b\u52a8\u7ea2\u5305'," + item(Config.assetRedPacket()) + "]];"
                + "var AM=/^\\s*[\\d,]+(\\.\\d{1,2})?\\s*$/;"
                + "var WANT=(TOTAL?1:0);"
                + "for(var i=0;i<MAP.length;i++){if(MAP[i][1]!==null){WANT++;}}"
                + "if(!window.__doudiShield){"
                + "  window.__doudiShield=1;"
                + "  var off=function(){"
                + "    var el=document.getElementById('doudi-shield');"
                + "    if(!el){return;}"
                + "    el.style.opacity='0';"
                + "    setTimeout(function(){if(el.parentNode){el.parentNode.removeChild(el);}},200);"
                + "  };"
                + "  window.__doudiOff=off;"
                + "  var shield=document.createElement('div');"
                + "  shield.id='doudi-shield';"
                + "  shield.style.cssText='position:fixed;left:0;top:0;right:0;bottom:0;'"
                + "    +'z-index:2147483647;background:#f7f7fa;transition:opacity .16s linear;';"
                + "  (document.body||document.documentElement).appendChild(shield);"
                + "  setTimeout(off,6000);"
                + "}"
                + "function texts(){"
                + "  var a=[],w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null,false),n;"
                + "  while(n=w.nextNode()){if(n.nodeValue&&n.nodeValue.trim()){a.push(n);}}"
                + "  return a;"
                + "}"
                + "function amountIn(root,skip){"
                + "  var w=document.createTreeWalker(root,NodeFilter.SHOW_TEXT,null,false),n,best=null;"
                + "  while(n=w.nextNode()){"
                + "    if(n===skip){continue;}"
                + "    if(!AM.test(n.nodeValue||'')){continue;}"
                + "    var el=n.parentElement;"
                + "    if(!el||el.getClientRects().length===0){continue;}"
                + "    var r=el.getBoundingClientRect();"
                + "    var fs=0;"
                + "    try{fs=parseFloat(getComputedStyle(el).fontSize)||0;}catch(e){}"
                + "    var hit={n:n,left:r.left,fs:fs};"
                + "    if(!best||hit.fs>best.fs||(hit.fs===best.fs&&hit.left>best.left)){best=hit;}"
                + "  }"
                + "  return best;"
                + "}"
                + "function findLabel(label){"
                + "  var all=texts();"
                + "  for(var i=0;i<all.length;i++){"
                + "    if(all[i].nodeValue.trim().indexOf(label)===0){return all[i];}"
                + "  }"
                + "  return null;"
                + "}"
                // 总资产的兜底：找不到「我的资产」标签时，取全页字号最大的那个金额。
                // 明细的字号只有总资产的三分之一左右，所以只要字号明显大于其余金额才认。
                + "function biggest(){"
                + "  var all=texts(),best=null,bestFs=0,second=0;"
                + "  for(var i=0;i<all.length;i++){"
                + "    var n=all[i];"
                + "    if(!AM.test(n.nodeValue||'')){continue;}"
                + "    var el=n.parentElement;"
                + "    if(!el||el.getClientRects().length===0){continue;}"
                + "    var fs=0;"
                + "    try{fs=parseFloat(getComputedStyle(el).fontSize)||0;}catch(e){}"
                + "    if(fs>bestFs){second=bestFs;bestFs=fs;best=n;}else if(fs>second){second=fs;}"
                + "  }"
                + "  if(best&&bestFs>=24&&bestFs>=second*1.35){return best;}"
                + "  return null;"
                + "}"
                + "function patch(){"
                + "  var changed=0,found=0;"
                + "  for(var k=0;k<MAP.length;k++){"
                + "    var v=MAP[k][1];"
                + "    if(v===null){continue;}"
                + "    var label=findLabel(MAP[k][0]);"
                + "    if(!label){continue;}"
                + "    var el=label.parentElement,hit=null;"
                + "    for(var up=0;up<5&&el;up++){"
                + "      hit=amountIn(el,label);"
                + "      if(hit){break;}"
                + "      el=el.parentElement;"
                + "    }"
                + "    if(!hit){continue;}"
                + "    found++;"
                + "    if(hit.n.nodeValue.trim()!==v){hit.n.nodeValue=v;changed++;}"
                + "  }"
                + "  if(TOTAL){"
                + "    var tl=findLabel('\u6211\u7684\u8d44\u4ea7'),hit=null;"
                + "    if(tl){"
                + "      var e=tl.parentElement;"
                + "      for(var up=0;up<6&&e;up++){"
                + "        hit=amountIn(e,tl);"
                + "        if(hit){break;}"
                + "        e=e.parentElement;"
                + "      }"
                + "    }"
                + "    if(!hit){"
                + "      var b=biggest();"
                + "      if(b){hit={n:b};}"
                + "    }"
                + "    if(hit){"
                + "      found++;"
                + "      if(hit.n.nodeValue.trim()!==TOTAL){hit.n.nodeValue=TOTAL;changed++;}"
                + "    }"
                + "  }"
                // 只有配置过的每一项都改到位才撤遮罩。
                // 之前是 found>0 就撤，结果明细先渲染、总资产还没出来时遮罩就没了，
                // 真实总资产照样露一下再被改 —— 就是那一下「跳变」。
                // 页面上可能本来就没有某一项，所以再加一条：命中数 600ms 不再增长，也撤。
                + "  if(found>(window.__doudiFound||0)){window.__doudiFound=found;window.__doudiGain=Date.now();}"
                + "  if(found>0&&window.__doudiOff){"
                + "    var done=found>=WANT;"
                + "    var stall=window.__doudiGain&&(Date.now()-window.__doudiGain>600);"
                + "    if(done||stall){window.__doudiOff();}"
                + "  }"
                + "  return changed;"
                + "}"
                + "patch();"
                + "if(!window.__doudiObserved){"
                + "  window.__doudiObserved=1;"
                // 同步执行：数字滚动动画每帧都会重写文本，走 rAF 会晚一帧，
                // 那一帧露的就是真实值。直接改，渲染前生效。
                + "  var busy=false;"
                + "  var run=function(){"
                + "    if(busy){return;}"
                + "    busy=true;"
                + "    try{patch();}catch(e){}finally{busy=false;}"
                + "  };"
                + "  var obs=new MutationObserver(run);"
                + "  obs.observe(document.body,{childList:true,subtree:true,characterData:true});"
                + "  window.__doudiPatch=run;"
                // 有的页面用定时器直接改 data 再整体重排，Observer 抓不到，补一层兜底轮询。
                + "  var n=0,t=setInterval(function(){"
                + "    if(++n>200){clearInterval(t);return;}"
                + "    run();"
                + "  },300);"
                + "}"
                + "return 'ok';"
                + "})();";
    }

    private static String money(long fen) {
        if (fen < 0) {
            return "不动";
        }
        return java.math.BigDecimal.valueOf(fen)
                .movePointLeft(2)
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
    }

    private static String quote(String value) {
        if (value == null || value.isEmpty()) {
            return "''";
        }
        return "'" + value.replace("'", "") + "'";
    }

    /** 分 → JS 字面量；未配置返回 null（脚本里跳过这一项）。 */
    private static String item(long fen) {
        if (fen < 0) {
            return "null";
        }
        return "'" + java.math.BigDecimal.valueOf(fen)
                .movePointLeft(2)
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString() + "'";
    }

    /** 在视图树里找第一个 WebView（这页用的是 SSWebView，是 WebView 的子类）。 */
    private static WebView findWebView(Activity activity) {
        try {
            if (activity.getWindow() == null) {
                return null;
            }
            return findWebView(activity.getWindow().getDecorView(), 0);
        } catch (Throwable t) {
            return null;
        }
    }

    private static WebView findWebView(View view, int depth) {
        if (depth > 30 || view == null) {
            return null;
        }
        if (view instanceof WebView && view.getVisibility() == View.VISIBLE) {
            return (WebView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView found = findWebView(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
