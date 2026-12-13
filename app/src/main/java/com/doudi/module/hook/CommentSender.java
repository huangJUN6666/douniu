package com.doudi.module.hook;

import com.doudi.module.util.Logs;

import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 后台直发评论：不点输入框、不弹键盘、不找发送按钮。
 *
 * <p>为什么要有这条路：UI 点击在抖音 41.5 上已经证明不可靠 ——
 * 评论面板是独立 Window，模块拿到的控件坐标少了窗口偏移（真机差 1280px），
 * 键盘永远弹不起来；按屏高比例又是写死的像素表，换机型就失准。
 * 用户的要求是「所有手机通用」，那就只剩一条路：**直接调抖音自己的发布接口**。
 *
 * <p>入口（来自 DouAi 的规则表，41.0.0 / 41.3.0 实测）：
 * <pre>
 *   com.ss.android.ugc.aweme.comment.data.publish.CommentPublishRequest
 *     LJIILLIIL(评论模型)Z      提交，返回是否被接受
 *     LJIJI(响应, 评论模型)V     成功回调
 *     LJIJ(异常)V               失败回调
 *   评论模型字段：a = 正文，y = work context（由 Aweme 生成）
 * </pre>
 * 这个类名**没有被 R8 改名**，所以不需要 DexKit 猜，直接 Class.forName。
 * 换版本时如果方法名变了，这里按「返回 boolean + 一个对象参数」的特征兜底找。
 */
public final class CommentSender {

    private static final String REQ_CLASS =
            "com.ss.android.ugc.aweme.comment.data.publish.CommentPublishRequest";
    /** 作品模型：Aweme 的类名和描述符在抖音各版本里都没变过，是天然锚点。 */
    private static final String AWEME_CLASS = "com.ss.android.ugc.aweme.feed.model.Aweme";
    private static final String AWEME_DESC = "Lcom/ss/android/ugc/aweme/feed/model/Aweme;";

    private static Class<?> sReqCls;
    private static Method sSubmit;
    private static Class<?> sModelCls;
    private static Constructor<?> sModelCtor;
    private static Field sModelText;
    private static Field sModelContext;
    private static Method sContextFactory;
    private static Method sAwemeResolver;
    private static ClassLoader sLoader;
    private static String sApkPath;
    private static boolean sFactoryTried;
    private static Method sSuccessCb;
    private static Method sFailCb;
    private static Object sModelProbe;
    private static boolean sReady;
    private static String sWhy = "未初始化";

    // ── 2026-12-10 新增：服务端确认通道 ────────────────────────────────
    //
    // 真机日志定案：「直发评论：真实提交 a=就一句口号 糊弄谁呢」之后
    // 紧接着「宿主回调 成功 code=0 cid=7717555334868943674」——
    // 也就是说**评论早就上墙了**，服务器连 cid 都给了。
    // 但发送方（UI 三招：回车 / 几何点位 / 输入法动作）判定成功的依据是
    // 「输入框里的字消失」，而这条路上字是停在框里的（抖音换了输入框实例，
    // 原实例的 CharSequence 还在），于是判定失败 → 重试 → **重复提交 3~4 条**。
    //
    // 现在把「真实提交」和「成功回调」这两个宿主信号接回来：
    // 提交时按文本登记，成功回调时盖章，FatFishHook 直接查这个章，
    // 不再靠 UI 猜。submitTimes() 是防重复提交的硬闸。
    private static volatile String sExpectText;
    private static volatile long sExpectAt;
    private static volatile long sLastSubmitAt;
    private static volatile int sSubmitCount;
    private static volatile long sOkAt;

    private CommentSender() {
    }

    /**
     * 登记「本次要发的文本」。发送前调用一次，之后宿主侧的提交/成功回调会自动匹配它。
     */
    public static void expect(String text) {
        sExpectText = text == null ? null : text.trim();
        sExpectAt = android.os.SystemClock.elapsedRealtime();
        sLastSubmitAt = 0L;
        sSubmitCount = 0;
        sOkAt = 0L;
    }

    /** 清掉登记，避免后续无关的成功回调被误算到这条上。 */
    public static void clearExpect() {
        sExpectText = null;
        sExpectAt = 0L;
        sLastSubmitAt = 0L;
        sSubmitCount = 0;
        sOkAt = 0L;
    }

    /**
     * 宿主侧「真实提交」钩子调用：判断这次提交是不是我们登记的那条。
     *
     * <p>模型里正文在混淆过的 String 字段上（字段名随版本变，41.5 是 {@code a}），
     * 所以不认字段名，直接把所有 String 字段拿来和期望文本比。
     *
     * @return true = 这就是我方这条，已计数
     */
    public static boolean matchSubmit(Object model) {
        String want = sExpectText;
        if (want == null || want.isEmpty() || model == null) {
            return false;
        }
        String norm = normalize(want);
        Class<?> c = model.getClass();
        int level = 0;
        while (c != null && c != Object.class && level < 4) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(model);
                    if (v == null) {
                        continue;
                    }
                    if (normalize(String.valueOf(v)).equals(norm)) {
                        sSubmitCount++;
                        sLastSubmitAt = android.os.SystemClock.elapsedRealtime();
                        Logs.add("直发评论：命中我方提交（第 " + sSubmitCount + " 次）");
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
            level++;
        }
        return false;
    }

    // ── 2026-12-10 新增：一级评论保险丝 ──────────────────────────────
    //
    // 真机病根（日志铁证）：面板打开时输入框 hint 已经是「回复 @春杪.」，
    // 清不掉 → 抖音自己组模型时把「父评论 p」和「被回复人」一起带上 →
    // 服务端当然记成一条回复。用户看到的就是「永远只评第一条评论，没评视频本身」。
    //
    // 清 UI 状态这条路已经试过三招（点标题 / 收键盘 / 系统级 BACK）全部无效，
    // 但模型是可控的：**提交前把父评论抹掉**，服务端收到的就是一级评论，
    // UI 怎么显示都不影响结果。这是最后一道保险，和 UI 状态解耦。
    private static volatile boolean sKeepReply;

    /** 本轮是否「真的要对某条评论回复」。false = 抹掉父评论，发成一级评论。 */
    public static void setKeepReply(boolean keep) {
        sKeepReply = keep;
    }

    public static boolean keepReply() {
        return sKeepReply;
    }

    /**
     * 抹掉提交模型里的父评论，让它变成一条一级评论。
     *
     * <p>只动「类型是评论模型」的字段（41.5 是 {@code p}），不碰 User / String：
     * 那些字段里混着作品作者、来源标记，动了会被服务器拒（error_code=5）。
     *
     * @return 被抹掉的字段清单（空串 = 本来就没有父评论）
     */
    public static String stripReplyTarget(Object model) {
        if (model == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        Class<?> c = model.getClass();
        int level = 0;
        while (c != null && c != Object.class && level < 5) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                String tn = f.getType().getName();
                boolean isComment = tn.endsWith(".comment.model.Comment")
                        || "Comment".equals(f.getType().getSimpleName());
                if (!isComment) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(model);
                    if (v == null) {
                        continue;
                    }
                    f.set(model, null);
                    sb.append(f.getName()).append(' ');
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
            level++;
        }
        return sb.toString().trim();
    }

    /** 宿主侧「成功回调」钩子调用：给刚提交过的那条盖章。 */
    public static void noteOk() {
        if (sExpectText == null) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        // 只认「提交后 12 秒内」的那次成功：超时说明是别处（用户手动 / 群聊）发出去的
        if (sLastSubmitAt > 0 && now - sLastSubmitAt <= 12_000L) {
            sOkAt = now;
            Logs.add("直发评论：服务端已确认我方这条（" + (now - sLastSubmitAt) + "ms 后回调）");
        }
    }

    /** 宿主侧「失败回调」：把盖章撤掉，让上层知道这次真没成。 */
    public static void noteFail() {
        sOkAt = 0L;
    }

    /** 我方这条是否已经被服务端确认。 */
    public static boolean confirmed(String text) {
        String want = sExpectText;
        if (want == null || text == null) {
            return false;
        }
        return want.equals(text.trim()) && sOkAt > 0 && sOkAt >= sExpectAt;
    }

    /** 这条被提交了几次。>0 就绝不能再次点击发送 —— 一次提交就是一条评论。 */
    public static int submitTimes() {
        return sSubmitCount;
    }

    private static String normalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!Character.isWhitespace(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** 解析入口。失败时把原因留在 {@link #why()}，面板/日志里能直接看到。 */
    public static synchronized boolean init(ClassLoader loader, String apkPath) {
        if (sReady) {
            return true;
        }
        sLoader = loader;
        sApkPath = apkPath;
        try {
            sReqCls = Class.forName(REQ_CLASS, false, loader);
        } catch (Throwable t) {
            sWhy = "找不到 " + REQ_CLASS + "（" + t.getClass().getSimpleName() + "）";
            return false;
        }
        try {
            // ① 提交方法：实例方法、返回 boolean、只有一个对象参数
            Method best = null;
            StringBuilder cand = new StringBuilder();
            for (Method m : sReqCls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                cand.append("\n  ").append(m.getName()).append("(");
                Class<?>[] ps = m.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) {
                        cand.append(",");
                    }
                    cand.append(ps[i].getSimpleName());
                }
                cand.append(")").append(m.getReturnType().getSimpleName());
                if (m.getReturnType() != boolean.class || m.getParameterCount() != 1) {
                    continue;
                }
                Class<?> p = m.getParameterTypes()[0];
                if (p.isPrimitive() || p == String.class) {
                    continue;
                }
                if ("LJIILLIIL".equals(m.getName())) {
                    best = m;
                    break;
                }
                if (best == null) {
                    best = m;
                }
            }
            Logs.add("直发评论：CommentPublishRequest 方法" + cand);
            if (best == null) {
                sWhy = "没找到提交方法（返回 boolean + 对象参数）";
                return false;
            }
            best.setAccessible(true);
            sSubmit = best;
            sModelCls = best.getParameterTypes()[0];
            sModelCtor = sModelCls.getConstructor();
            sModelCtor.setAccessible(true);
            try {
                sModelProbe = sModelCtor.newInstance();
            } catch (Throwable ignored) {
            }
            Logs.add("直发评论：选中 " + best.getName() + "，模型 " + sModelCls.getName()
                    + " 字段" + describeFields(sModelCls));

            // 成功/失败回调：提交只是「被接受」，真结果在这两个方法里。
            // Hook 它们就能确证评论到底发出去没有，不用靠肉眼看评论区。
            for (Method m : sReqCls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if ("LJIJI".equals(m.getName()) && m.getParameterCount() == 2) {
                    sSuccessCb = m;
                } else if ("LJIJ".equals(m.getName()) && m.getParameterCount() == 1) {
                    sFailCb = m;
                }
            }
            Logs.add("直发评论：回调 成功=" + (sSuccessCb == null ? "无" : sSuccessCb.getName())
                    + " 失败=" + (sFailCb == null ? "无" : sFailCb.getName()));

            // ② 正文字段：模型里类型是 String 的那个（优先 a）
            sModelText = findTextField(sModelCls);
            if (sModelText == null) {
                sWhy = "模型里没找到 String 字段";
                return false;
            }

            // ③ work context 字段：优先 y，其次按「类型 = 某静态方法返回类型」反推
            try {
                Field y = sModelCls.getDeclaredField("y");
                y.setAccessible(true);
                sModelContext = y;
            } catch (Throwable ignored) {
            }
            if (sModelContext != null) {
                // 工厂**不在这里扫**：init 跑在宿主 Application.onCreate 上，
                // 全 dex 扫描会把启动拖出 ANR。推迟到第一次真正发送时再做。
                Logs.add("直发评论：context 类型 " + sModelContext.getType().getName()
                        + describeCtor(sModelContext.getType()));
            }

            sReady = true;
            sWhy = "ok";
            return true;
        } catch (Throwable t) {
            sWhy = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    /**
     * 找正文字段。
     *
     * <p>41.5 的模型 {@code X.0ZFH} 把正文放在**父类**的 {@code a} 上（本类只有 context/回复目标
     * 这些业务字段），所以必须顺着父类链找 —— 只扫 getDeclaredFields 会漏掉，
     * 日志里就是「模型里没找到 String 字段」。字段名 {@code a} 和 41.0 一致。
     */
    private static Field findTextField(Class<?> model) {
        Class<?> c = model;
        int level = 0;
        while (c != null && c != Object.class && level < 4) {
            try {
                Field a = c.getDeclaredField("a");
                if (a.getType() == String.class) {
                    a.setAccessible(true);
                    return a;
                }
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
            level++;
        }
        // 兜底：整个继承链里唯一的 String 字段
        Field only = null;
        int count = 0;
        c = model;
        level = 0;
        while (c != null && c != Object.class && level < 4) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                count++;
                only = f;
            }
            c = c.getSuperclass();
            level++;
        }
        if (count == 1 && only != null) {
            only.setAccessible(true);
            return only;
        }
        return null;
    }

    /**
     * 找「Aweme → work context」的工厂方法（静态 + 1 个 Aweme 参数 + 返回 context）。
     *
     * <p>★ 2026-12-08 从 DouAi 的规则表（41.3.0 原包实测）拿到了准确答案：
     * <pre>
     *   auto_comment_work_context  LX/0fdk;  LIZ  (Lcom/.../feed/model/Aweme;)LX/0fg0;
     *   portrait_comment_aweme_resolver  LX/0fs3;  LIZLLL  (LX/0fg0;)Lcom/.../feed/model/Aweme;
     * </pre>
     * 也就是说：**工厂既不在 context 类里，也不在模型类/附件类里，而在第三个毫不相干的类**。
     * 之前只在这两处找，永远返回 null，只能退回 {@code new Context(aid, "")} ——
     * 而那条路抖音服务器回 {@code error_code=5}（参数不合法），
     * 因为 context 里的来源字段全是空的。
     *
     * <p>混淆类名每个版本都会变（41.3 是 0fdk，41.5 又是别的），
     * 唯一稳定的判据是**方法描述符**，所以这里用 DexKit 按描述符扫全 dex。
     */
    private static Method findContextFactory(Class<?> contextType) {
        // ① 快速路径：context 类自己 / 模型附件类里有没有现成的
        Method quick = findStaticFactory(contextType, contextType);
        if (quick != null) {
            return quick;
        }
        try {
            Field attach = sModelCls.getDeclaredField("A");
            quick = findStaticFactory(attach.getType(), contextType);
            if (quick != null) {
                return quick;
            }
        } catch (Throwable ignored) {
        }
        // ② 慢路径：DexKit 按描述符扫（唯一稳定的判据）
        return scanStatic(descOf(contextType) /* 返回类型 */,
                AWEME_DESC /* 参数类型 */,
                contextType, true);
    }

    /** 在 {@code holder} 自己声明的方法里找「静态 + (Aweme) → context」。 */
    private static Method findStaticFactory(Class<?> holder, Class<?> contextType) {
        try {
            for (Method m : holder.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1) {
                    continue;
                }
                if (!AWEME_CLASS.equals(m.getParameterTypes()[0].getName())) {
                    continue;
                }
                if (!contextType.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                m.setAccessible(true);
                Logs.add("直发评论：context 工厂 = " + holder.getName() + "." + m.getName() + "(Aweme)");
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 按描述符在全局 dex 里找静态方法。
     *
     * @param returnDesc 返回类型描述符，如 {@code LX/0Z8q;}
     * @param paramDesc  唯一参数的类型描述符
     * @param wantReturn 期望的返回类型（反射比对，防止描述符撞车）
     * @param awemeParam true 表示参数必须是 Aweme，false 表示参数必须是 {@code wantReturn} 之外的 context
     */
    private static Method scanStatic(String returnDesc, String paramDesc,
                                     Class<?> wantReturn, boolean awemeParam) {
        String apk = DexKit.path();
        if (apk == null || apk.isEmpty()) {
            apk = sApkPath;
        }
        if (apk == null || apk.isEmpty()) {
            Logs.add("直发评论：没有 apk 路径，扫不了 context 工厂");
            return null;
        }
        String want = "(" + paramDesc + ")" + returnDesc;
        try {
            MethodMatcher mm = new MethodMatcher().descriptor(want);
            MethodDataList list = DexKit.findMethod(apk, new FindMethod().matcher(mm));
            Logs.add("直发评论：扫 " + want + " 命中 " + list.size() + " 条");
            for (int i = 0; i < list.size(); i++) {
                MethodData data = (MethodData) list.get(i);
                Method m = resolve(data, wantReturn, awemeParam);
                if (m != null) {
                    Logs.add("直发评论：命中 " + data.getDeclaredClassName() + "." + data.getName()
                            + data.getDescriptor());
                    return m;
                }
            }
        } catch (Throwable t) {
            Logs.add("直发评论：扫 " + want + " 失败 " + t.getClass().getSimpleName());
        }
        return null;
    }

    /** 把 DexKit 的扫描结果落成可调用的 {@link Method}，并把类型逐项核对一遍。 */
    private static Method resolve(MethodData data, Class<?> wantReturn, boolean awemeParam) {
        try {
            Class<?> owner = Class.forName(data.getDeclaredClassName(), false, sLoader);
            for (Method m : owner.getDeclaredMethods()) {
                if (!m.getName().equals(data.getName()) || m.getParameterCount() != 1) {
                    continue;
                }
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?> p = m.getParameterTypes()[0];
                if (awemeParam) {
                    if (!AWEME_CLASS.equals(p.getName())) {
                        continue;
                    }
                    if (m.getReturnType() != wantReturn) {
                        continue;
                    }
                } else {
                    if (p != wantReturn) {
                        continue;
                    }
                    if (!AWEME_CLASS.equals(m.getReturnType().getName())) {
                        continue;
                    }
                }
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String descOf(Class<?> c) {
        return "L" + c.getName().replace('.', '/') + ";";
    }

    /**
     * 首次发送前补扫一次 context 工厂。
     *
     * <p>不放在 init 里：init 跑在宿主 Application.onCreate 上，全 dex 扫描会拖出 ANR。
     * 这里由 RemoteCmd 的后台线程触发，慢一点无所谓。
     */
    private static void ensureFactory() {
        if (sFactoryTried || sModelContext == null) {
            return;
        }
        sFactoryTried = true;
        Class<?> ctxType = sModelContext.getType();
        sContextFactory = findContextFactory(ctxType);
        if (sContextFactory != null) {
            // 反向解析：context → Aweme，用来做回环校验（工厂拿错作品能立刻发现）
            sAwemeResolver = scanStatic(AWEME_DESC, descOf(ctxType), ctxType, false);
        }
        Logs.add("直发评论：context 工厂=" + (sContextFactory == null ? "未找到（发送会被服务器拒绝）"
                : sContextFactory.getDeclaringClass().getName() + "." + sContextFactory.getName())
                + " 回环解析=" + (sAwemeResolver == null ? "无" : "有"));
    }

    /** 诊断：把评论模型的字段全列出来（名字 + 类型），定位 context 字段用。 */
    public static String describeModel() {
        if (sModelCls == null) {
            return "模型类未解析";
        }
        return sModelCls.getName() + " 字段：" + describeFields(sModelCls);
    }

    /**
     * 造一个 work context。
     *
     * <p>**必须走抖音自己的工厂**（见 {@link #findContextFactory}）：context 里除了作品 ID，
     * 还带着来源场景等一串参数，手搓只能填 ID，服务器一校验就是 {@code error_code=5}。
     *
     * <p>工厂拿到之后还要做一次回环校验：{@code resolveAweme(context).getAid() == 当前作品}。
     * 对不上说明工厂拿错了作品（比如缓存了上一条），这时宁可报错也不发 ——
     * 发错视频比不发严重得多。
     */
    private static Object buildContext(Object aweme) throws Exception {
        Class<?> ctxType = sModelContext.getType();
        String aid = aidOf(aweme);
        if (sContextFactory != null) {
            Object ctx = sContextFactory.invoke(null, aweme);
            if (ctx == null) {
                return null;
            }
            if (sAwemeResolver != null) {
                try {
                    Object back = sAwemeResolver.invoke(null, ctx);
                    String backAid = aidOf(back);
                    if (!backAid.isEmpty() && !backAid.equals(aid)) {
                        Logs.add("直发评论：context 回环对不上（" + backAid + " ≠ " + aid + "），放弃发送");
                        return null;
                    }
                } catch (Throwable t) {
                    Logs.add("直发评论：context 回环校验异常 " + t.getClass().getSimpleName());
                }
            }
            Logs.add("直发评论：context = 工厂生成 " + ctxType.getSimpleName()
                    + " [" + describeContext(ctx) + "]");
            return ctx;
        }
        // 兜底：手搓。服务器多半回 error_code=5，只在老版本上碰运气。
        Constructor<?> cc = ctxType.getDeclaredConstructor(String.class, String.class);
        cc.setAccessible(true);
        Object ctx = cc.newInstance(aid, "");
        Logs.add("直发评论：context = new " + ctxType.getSimpleName() + "(" + aid
                + ", \"\")【手搓，服务器可能拒绝】");
        return ctx;
    }

    /** 读 Aweme 的作品 ID（getAid 是 Aweme 的公开方法，各版本都在）。 */
    private static String aidOf(Object aweme) {
        if (aweme == null) {
            return "";
        }
        try {
            Method g = aweme.getClass().getMethod("getAid");
            Object v = g.invoke(aweme);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 把 context 里的非空字段打成一行，日志里能看清工厂到底填了什么。 */
    private static String describeContext(Object ctx) {
        StringBuilder sb = new StringBuilder();
        Class<?> c = ctx.getClass();
        int level = 0;
        while (c != null && c != Object.class && level < 3) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(ctx);
                    if (v == null) {
                        continue;
                    }
                    String s = String.valueOf(v);
                    if (s.isEmpty()) {
                        continue;
                    }
                    if (s.length() > 32) {
                        s = s.substring(0, 32) + "…";
                    }
                    sb.append(f.getName()).append("=").append(s).append(" ");
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
            level++;
        }
        return sb.toString().trim();
    }

    /** 诊断：context 类的构造器与字段（判断能不能手动 new 出来）。 */
    private static String describeCtor(Class<?> cls) {
        StringBuilder sb = new StringBuilder(" 构造器：");
        try {
            for (Constructor<?> c : cls.getDeclaredConstructors()) {
                sb.append("\n  <init>(");
                Class<?>[] ps = c.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) {
                        sb.append(",");
                    }
                    sb.append(ps[i].getName());
                }
                sb.append(")");
            }
            sb.append("\n 字段：");
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                sb.append("\n  ").append(f.getName()).append(" : ").append(f.getType().getName());
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static String describeFields(Class<?> cls) {        StringBuilder sb = new StringBuilder();
        try {
            Class<?> c = cls;
            int level = 0;
            while (c != null && c != Object.class && level < 3) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    sb.append("\n  ").append(level == 0 ? "" : "↑")
                            .append(f.getName()).append(" : ").append(f.getType().getName());
                    // 构造后立刻读一次默认值：正文槽通常是 null/""，能一眼看出来
                    try {
                        f.setAccessible(true);
                        Object v = f.get(sModelProbe);
                        if (v != null) {
                            String s = String.valueOf(v);
                            if (s.length() > 40) {
                                s = s.substring(0, 40) + "…";
                            }
                            sb.append(" = ").append(s);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                c = c.getSuperclass();
                level++;
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    public static boolean ready() {
        return sReady;
    }

    public static Method successCallback() {
        return sSuccessCb;
    }

    public static Method failureCallback() {
        return sFailCb;
    }

    /** 提交方法本身，用来挂「真实评论观察钩子」。 */
    public static Method submitMethod() {
        return sSubmit;
    }

    /**
     * 把一个评论模型的所有非空字段导成一行文本。
     *
     * <p>用来抓「抖音自己发评论时」的完整数据：对比我们手搓的模型，
     * 缺哪个字段一眼就能看出来（服务器现在只回 error_code=5，不说是哪个参数）。
     */
    public static String dumpModel(Object model) {
        if (model == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(model.getClass().getName());
        Class<?> c = model.getClass();
        int level = 0;
        while (c != null && c != Object.class && level < 4) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(model);
                    if (v == null) {
                        continue;
                    }
                    String s = String.valueOf(v);
                    if ("false".equals(s) || "0".equals(s) || "".equals(s)) {
                        continue;
                    }
                    if (s.length() > 60) {
                        s = s.substring(0, 60) + "…";
                    }
                    sb.append(" ").append(f.getName()).append("=").append(s);
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
            level++;
        }
        return sb.toString();
    }

    public static String why() {
        return sWhy;
    }

    /**
     * 直发一条一级评论。
     *
     * @param text 正文
     * @return 空串表示成功提交；否则是失败原因
     */
    public static String send(String text) {
        if (!sReady) {
            return "未就绪：" + sWhy;
        }
        if (text == null || text.trim().isEmpty()) {
            return "正文为空";
        }
        try {
            // 首次发送时才扫 context 工厂：全 dex 扫描不能放在宿主启动路径上
            ensureFactory();
            Object aweme = FeedFilter.currentAwemeModel();
            if (aweme == null) {
                return "拿不到当前作品";
            }
            String aid = aidOf(aweme);
            if (aid.isEmpty()) {
                return "当前作品没有 aid";
            }
            if (sModelContext == null) {
                return "模型里没有 context 字段，发出去也会被丢弃";
            }
            if (sContextFactory == null) {
                // 手搓 context 一定会被服务器拒（error_code=5），不发，直接报原因
                return "没找到 context 工厂（DexKit 未命中），发送会被服务器拒绝";
            }
            Object model = sModelCtor.newInstance();
            sModelText.set(model, text);
            // 来源标记：DouAi 用 "douai_auto"，抖音靠它区分自动/手动评论。
            // 41.5 里字段 n 是 String、默认空串，不设也能提交，但设上更接近原生链路。
            try {
                Field n = sModelCls.getDeclaredField("n");
                if (n.getType() == String.class) {
                    n.setAccessible(true);
                    n.set(model, "doudi_auto");
                }
            } catch (Throwable ignored) {
            }
            if (sModelContext != null) {
                try {
                    Object ctx = buildContext(aweme);
                    if (ctx == null) {
                        return "work context 生成失败";
                    }
                    sModelContext.set(model, ctx);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    return "填 context 失败：" + c.getClass().getSimpleName()
                            + (c.getMessage() == null ? "" : "：" + c.getMessage());
                }
            }
            Object req = sReqCls.getConstructor().newInstance();
            Object ok = sSubmit.invoke(req, model);
            Logs.add("直发评论：提交返回 " + ok + "（aid=" + aid + "）");
            return Boolean.TRUE.equals(ok) ? "" : "宿主拒绝了提交";
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            return c.getClass().getSimpleName() + ": " + c.getMessage();
        }
    }
}
