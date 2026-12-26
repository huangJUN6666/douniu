# ---------------------------------------------------------------------------
# 抖牛混淆规则
#
# 这个模块有点特殊：它的代码不在自己的进程里跑，而是被框架加载进抖音进程。
# 框架只按「字符串」找类，R8 一改名就对不上，所以下面这些必须原样保留。
# ---------------------------------------------------------------------------

# 框架入口：META-INF/xposed/java_init.list 里写死了这个类名，改名 = 模块直接不加载。
-keep class com.doudi.module.DouDiModule { *; }
# 兜底：任何继承框架 XposedModule 的类都不许动（含构造器、回调）。
-keep class * extends io.github.libxposed.api.XposedModule { *; }
-keep interface io.github.libxposed.api.** { *; }

# 四大组件 + 桌面 alias 的目标页：清单里按类名引用，且抖音设置入口按类名直接拉起。
-keep class com.doudi.module.ui.ConfigActivity { *; }
-keep class com.doudi.module.ui.VpnActivity { *; }
-keep class com.doudi.module.ui.ScanActivity { *; }
-keep class com.doudi.module.vpn.DouDiVpnService { *; }
# hev-socks5-tunnel 的 JNI_OnLoad 按固定类名 hev/sockstun/TProxyService 注册 native 方法，
# 包名/类名/方法签名一个都不能改，否则 System.loadLibrary 时 FindClass 失败、VPN 直接起不来。
-keep class hev.sockstun.TProxyService { *; }
-keep class com.doudi.module.ConfigProvider { *; }
-keep class com.doudi.module.AliveReceiver { *; }

# 资源名是运行时拼出来的（getIdentifier），名字不能被裁掉。
-keep class com.doudi.module.R$* { *; }

# dexkit 有 native 实现，Java 侧回调靠签名匹配，整包保留最稳。
-keep class org.luckypray.dexkit.** { *; }
-keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** { native <methods>; }

# 泛型签名 / 注解 / 内部类信息：宿主那边不少反射取值要靠这些属性。
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions

# 把剩下的类全部压进默认包：混淆后的路径从「Lb/A0;」变成「La;」这种，
# 结构上不再暴露 hook / ui / util 的分层，反编译时看不出模块有哪些子系统。
# 被 -keep 钉住的类（框架入口、四大组件、R）不受影响，仍保留原包名。
-repackageclasses ''

# 成员名全局唯一：默认 R8 会让不同类的字段复用 a/b/c，靠重名能反推出
# 「这几个 a 是同一个类型」。加上这条，每个成员名只属于一个类。
-useuniqueclassmembernames

# 不要打日志把类名/行号暴露出来。
# 2026-12-26 加固：反编译后的「compiled from」统一伪装成授权校验源文件名；
# 类名本身已被字典混淆，这个属性只是再加一层误导（不影响行号与运行）。
-renamesourcefileattribute LicenseGuard.java
# 保留行号对排查崩溃有帮助；要彻底匿名就改成下面这行注释掉的写法。
-keepattributes SourceFile,LineNumberTable

# 关掉对反射用不到的警告，避免构建被无意义的 note 打断。
-dontwarn org.luckypray.dexkit.**
-dontwarn io.github.libxposed.**

# ---------------------------------------------------------------------------
# 加固层（2026-12-13）：只影响「反编译后好不好读」，不改任何运行时行为。
# ---------------------------------------------------------------------------

# 类名/成员名不再用 a/b/c，改成一组「授权 + 加密」词。
# 反编译产物看起来就是一套授权系统，hook 逻辑藏在里面反而不好定位。
# 被 -keep 钉住的入口/组件不受影响，框架照旧按字符串能找到。
-classobfuscationdictionary proguard-dictionary.pro
-obfuscationdictionary proguard-dictionary.pro

# 授权校验核心：JNI 按「包名_类名_方法名」找实现，类名/方法名一个都不能被 R8 改掉。
# 里面的 nativeVerifyToken / nativeSelfTest 必须原样保留，否则所有 VIP 验签都会失败。
-keep class com.doudi.module.guard.LicenseGuard { *; }

# 假 native 桥（LicenseGuard.verifyNative）的方法名保留：
# 让 so 线索看起来真实。它没有任何实现，也没有任何调用点，纯装饰。
# 不能带 allowshrinking：那是「允许把未使用的成员删掉」，假 native 正好没调用点，
# 一开就被裁了（上一版构建里 verifyNative 就是这样消失的）。
-keepclassmembers class * { native <methods>; }

# 误导层的字符串必须活下来（R8 会裁掉未使用的常量）。
# LicenseGuard.touch() 在启动时打一条日志，引用 ENDPOINT / SALT / 错误码，
# 所以这四个常量会保留；这里再兜一层，避免以后改日志时被优化掉。
-keepclassmembers class com.doudi.module.guard.** {
    public static final java.lang.String *;
}

