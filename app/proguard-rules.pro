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
-keep class com.doudi.module.ConfigProvider { *; }
-keep class com.doudi.module.AliveReceiver { *; }

# 资源名是运行时拼出来的（getIdentifier），名字不能被裁掉。
-keep class com.doudi.module.R$* { *; }

# dexkit 有 native 实现，Java 侧回调靠签名匹配，整包保留最稳。
-keep class org.luckypray.dexkit.** { *; }
-keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** { native <methods>; }

# 泛型签名 / 注解 / 内部类信息：宿主那边不少反射取值要靠这些属性。
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions

# 不要打日志把类名/行号暴露出来。
-renamesourcefileattribute SourceFile
# 保留行号对排查崩溃有帮助；要彻底匿名就改成下面这行注释掉的写法。
-keepattributes SourceFile,LineNumberTable

# 关掉对反射用不到的警告，避免构建被无意义的 note 打断。
-dontwarn org.luckypray.dexkit.**
-dontwarn io.github.libxposed.**
