import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

plugins {
    id("com.android.application")
}

// 编译这一刻的时间戳，供面板首页「构建时间」显示。写在配置阶段求值：
// 每次 assemble 都会重新配置一次，所以拿到的就是这次构建的时间。
val buildTime: String = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.CHINA).format(Date())

/*
 * 免 root 版开关。不传 -Phost=true 时和以前完全一样，编译命令、版本号、产物路径都不变：
 *
 *   gradle assembleRelease               常规版：1.40，带独立 App 面板 + 桌面图标
 *   gradle assembleRelease -Phost=true   免 root 版：1.40-host，面板全在宿主进程内，无桌面图标
 *
 * 免 root 版解决的是「设备上没有 com.doudi.module 这个包」：模块被 LSPatch 之类塞进宿主 APK 后，
 * 拿不到模块资源、拉不起模块 Activity、也发不了签名广播。这个开关只影响三件事——
 * 版本名后缀、HOST_ONLY 常量、桌面别名是否启用；功能代码一份，靠运行时兜底。
 */
val hostOnly: Boolean = (providers.gradleProperty("host").orNull ?: "false").toBoolean()

android {
    namespace = "com.doudi.module"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.doudi.module"
        minSdk = 26
        targetSdk = 35
        versionCode = 404
        versionName = if (hostOnly) "2.16-host" else "2.16"

        // 面板首页「构建时间」用：编译这一刻的时间戳，写死进 BuildConfig。
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("boolean", "HOST_ONLY", hostOnly.toString())

        // 免 root 版不装模块 App，桌面图标没有意义，直接把别名关掉。
        manifestPlaceholders["launcherEnabled"] = if (hostOnly) "false" else "true"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // 和发布版共用同一份证书：两边签名一致，开发版和正式版可以互相覆盖安装，
        // 不用每次卸载（卸载会把 LSPosed 里勾好的作用域清空）。
        create("release") {
            storeFile = file("../keystore/douniu.jks")
            storePassword = "douniu2026"
            keyAlias = "douniu"
            keyPassword = "douniu2026"
            // 三种签名一起出，缺一不可：
            //   v1（JAR）：Android 6 及更早的系统、以及大量国产 ROM 自带的安装器
            //             / 文件管理器解析 APK 时只认这一套。只带 v2 的包在它们那里
            //             会报「解析软件包时出现问题。packageInfo is null」，装都装不上。
            //   v2：Android 7~13 的校验主路径。
            //   v3：Android 9+ 的密钥轮换支持，缺了不影响安装，但留着更规范。
            // AGP 在 minSdk >= 24 时默认**关掉 v1**，所以必须在这里显式打开。
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
        release {
            // 正式包走 R8：压缩 + 混淆 + 资源裁剪。
            // 规则都在 proguard-rules.pro 里，改动前先看那里的注释——
            // 框架是按类名字符串找入口的，规则漏一条模块就整个不加载。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // LSPosed / Vector 从 APK 根目录的 META-INF/xposed 读取模块元数据，必须保留。
    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }

    lint {
        abortOnError = false
        // 离线构建时 lint-gradle 不在缓存里，会卡住 release 打包；
        // 这里只出包，静态检查交给 debug 包和代码本身。
        checkReleaseBuilds = false
    }
}

dependencies {
    // 框架 API 只在编译期可见，运行期由框架注入。
    compileOnly("io.github.libxposed:api:102.0.0")
    // 框架服务（XposedService）：模块 App 用它读作用域勾选列表、写远程 prefs。
    // 要打进 APK（模块 App 进程里没有框架的类），所以是 implementation。
    // 用本地 jar 而不是 maven 的 aar：aar 要求 compileSdk 37，本机只有 35；
    // jar 是 service:102.0.0 + interface:102.0.0 两个 aar 里的 classes.jar 合并来的，
    // Provider 声明已手动写进 AndroidManifest.xml。
    implementation(files("libs/libxposed-service-102.0.0.jar"))
    // 运行时在抖音的 dex 里按字符串特征定位混淆后的类。
    implementation("org.luckypray:dexkit:2.3.0")
    // 二维码解码（添加节点 → 二维码 导入订阅用）
    implementation(files("libs/zxing-core-3.5.3.jar"))
    // 仅 debug 包：面板预览页要脱离宿主单独渲染 PanelBuilder，模块 App 进程里
    // 没有框架注入的 xposed API 类，补一份本地 api/classes.jar 才能跑起来；release 不打进去。
    debugImplementation(files(rootProject.file("libs/api/classes.jar")))
}
