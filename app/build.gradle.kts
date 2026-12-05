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
        minSdk = 28
        targetSdk = 35
        versionCode = 228
        versionName = if (hostOnly) "1.42-host" else "1.42"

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
    // 运行时在抖音的 dex 里按字符串特征定位混淆后的类。
    implementation("org.luckypray:dexkit:2.3.0")
}
