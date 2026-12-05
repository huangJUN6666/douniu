# 抖牛（DouNiu）

抖音的 Xposed 模块，形态参考当年微信的「微 X」：在**抖音设置页注入一行自己的入口**，点进去是模块的配置页。

- 模块 ID：`com.doudi.module`
- 框架：libxposed **API 102**（Vector 2.x / LSPosed 现代版都支持）
- 作用域：`com.ss.android.ugc.aweme`
- 当前功能：**私信群红包自动领取**

## 功能

### 1. 设置页入口

挂 `com.ss.android.ugc.aweme.setting.ui.DouYinSettingNewVersionActivity#onCreate`，执行完后往设置列表
（NestedScrollView 里的竖排 LinearLayout）第 1 个位置插一行。优先用抖音自己的
`com.bytedance.ies.dmt.ui.common.views.CommonItemView` 造这一行，所以外观和「账号与安全」那几行完全一致；
拿不到该类时退化成自绘行。点击用显式 ComponentName 拉起模块自己的 `ConfigActivity`。

### 2. 私信红包自动领取

抖音的红包是一条 `message_type == 74` 的 IM 消息，`content` 是 JSON，里面有 `order_no`（订单号）和
`open_command`（口令）。处理链路：

1. 用 DexKit 在抖音 dex 里按日志字符串定位两个点：
   - 消息入口：同时用到 `s:basic_ext_info` / `orderIndex fix before:` / `ConvertUtils.convert` 的方法；
   - 红包请求：用到 `RedPacketApi request params invalid, request=` 的类。
2. 挂住消息入口，收消息后判断类型是不是 74、解析 `order_no`、过一遍跳过词。
3. 延迟 `delay_ms` 后在后台线程反射调用
   `openRedPacket(orderNo, "0", msgId, 0, 0, "8.0.6")`，再对返回对象调 `subscribe()`，等价于手点「开」。

### 3. 主题系统（1.18.0 重做）

之前「主题色」只改一个 accent 变量，页面主体仍是白卡片堆白卡片，观感就是"一整片白"。
1.18.0 换成**预设 = 主色 + 副色 + 背景渐变**三件套（`ui/Theme.java`）：

| 预设 | 主色 | 观感 |
| --- | --- | --- |
| 抖音红 | `#FE2C55 → #FF7A45` | 官方红，默认 |
| 极光蓝 | `#2F6BFF → #00C2FF` | 冷、通透 |
| 星夜紫 | `#7A5AF8 → #B56BFF` | 高级感 |
| 落日橙 | `#F97316 → #FFB020` | 温暖有活力 |
| 青碧 | `#0EA37F → #35D07F` | 清爽 |
| 樱花粉 | `#EC4899 → #FF9BC4` | 柔和 |
| 石墨灰 | `#475569 → #94A3B8` | 克制 |
| 幻彩 | `#FF3B6B → #7A5AF8` | 多色渐变，最跳 |

同时上色的地方：首屏英雄卡（整块渐变）、三个统计块（同色淡底 + 描边）、
分类图标块（每个分类固定色相）、分区标题色条（主→副渐变）、Tab 选中胶囊、明细页图标（跟主色）。

### 4. 广告模式（1.18.0 新增）

> 先说清楚：**信息流出哪条广告是服务端竞价决定的，客户端没有「强制刷出 0.01 广告」的开关。**
> 任何号称能强制刷出的做法都是改请求参数伪造流量，属于作弊，账号风险极高，本模块不做。

能做的是**喂信号**：推荐系统看的是完播率与停留时长。一条广告 1 秒划走，
系统就认为你不感兴趣；反过来遇到 0.01 广告就完整看完，同类广告曝光概率会上去。
`AdModeHook` 因此做三件事：

1. **筛**：非广告内容 1.5 秒就放过（留最小停留，避免机器节奏），把时间留给广告；
2. **停**：命中目标广告（默认文案含 `0.01 / 1分钱 / 0元购` 等）停住 3~60 秒（默认 10）看完；
3. **记**：把命中的广告写进「0.01 广告记录」，面板里可查、可清空。

判定走 `FeedFilter.snapshot()`（`isAd` / `awemeRawAd` / `gdAd` 字段），和内容过滤同一套取数，
轮询 900ms，不 hook 任何方法。

### 5. 后台监控（1.17.0 新增）

旧版只在消息列表绑定气泡时才问「这条是什么类型」（`Message#getMsgType`），
抖音退到后台列表不渲染，于是红包消息到了没人问 —— 表现就是**必须把抖音切回前台才能领**。

`RedPacketWatcher` 把触发点从「界面」搬到「消息内容写入」，抖音在后台也照走：

| 通道 | 挂点 | 判据 |
| --- | --- | --- |
| 内容（主力） | `Message#setContent(String)` | 字符串里有 `order_no` 且有 `open_command` / `redpacket_*` |
| 类型 | `Message#setMsgType(int)` | 参数 == 74，延迟一拍再读内容 |
| 构造 | `Message` 全部构造器 | 构造参数或构造完的 `msgType` == 74 |

三条都只做一次字符串查找 / 一次 int 比较，命中才排队，IM 线程上察觉不到。

面板「支付」页 → **后台监控** 里能看到每条通道的命中数、其中多少次发生在后台、
最近一次捕获时间 —— 后台有没有真在干活，看数字，不用猜。

## 构建

```bash
# 需要 JDK 17+ 与 Android SDK（compileSdk 35）
export JAVA_HOME=<你的 JDK>
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

本机实测用的命令：

```bash
export JAVA_HOME=/d/AndroidStudio/android-studio/jbr
<cached-gradle>/bin/gradle :app:assembleDebug
```

## 安装与启用

1. `adb install -r app-debug.apk`（或直接点 APK 安装）。
2. 打开模块管理器（Vector / LSPosed）→ 模块 → **抖牛** → 启用。
3. 作用域勾选**抖音**（模块自带 `scope.list`，`staticScope=true`）。
4. 强制停止抖音再打开（必要，hook 在进程启动时安装）。
5. 抖音 → 我 → 右上角 → 设置，第一屏应出现「抖牛」一行，点进去配置。

## 配置项

| 键 | 说明 |
| --- | --- |
| `auto_grab` | 是否自动领红包，默认关 |
| `bg_watch` | 后台监控（不依赖界面识别红包），默认开 |
| `theme_preset` | 主题预设 id（douyin/aurora/…），见 `ui/Theme` |
| `ad_mode` | 广告模式，默认关 |
| `ad_hold_seconds` | 命中目标广告后停留秒数，默认 10 |
| `ad_only_cheap` | 只盯 0.01 类低价广告，默认开 |
| `delay_ms` | 领取延迟，0–10000ms，默认 500 |
| `skip_words` | 口令含这些词就不领，逗号/换行分隔 |

配置存在模块自己的 `shared_prefs/doudi.xml`，抖音进程通过框架的
`getRemotePreferences("doudi")` 读同一份。**改完配置需要重启抖音**（v1 的已知限制）。

## 已知限制（重要）

- **版本绑定**：红包的检索锚点来自抖音 39.7–41.x 的实现。抖音 37.x 及更老版本里这些字符串可能不存在，
  日志会打印「没定位到消息入口方法」，此时设置页入口仍然正常，只有红包功能不可用。
- 设置页 Activity 类名会随版本改名，`SettingsEntryHook#SETTINGS_ACTIVITIES` 里是候选列表，命中不了看日志
  `没有命中任何已知设置页 Activity`，把新类名补进去即可。
- DexKit 首次扫描全量 dex 需要几秒，放在后台线程，不影响抖音启动，但首条红包可能来得比扫描早而漏掉。
- 领取走的是抖音自己的 IM 接口，服务端有频控与风控；**自动领取属于对平台的自动化操作，有被限流/封号的风险**，
  只建议在自己的账号上试，风险自担。

## 后台领取的边界（务必看）

- **进程还活着才谈得上「后台领取」**。抖音被系统杀掉（从最近任务里划掉、OPPO 的
  「深度睡眠/自动清理」下手）之后，任何 hook 都不会跑。要稳，把抖音加入
  「电池不优化」「允许后台活动」「最近任务加锁」。
- 屏幕锁着、锁屏 5 分钟以上的场景，系统会把进程冻结（Cached Apps Freezer），
  表现为心跳中断、解锁后才补领。这是系统行为，模块内绕不过去。
- 后台捕获本身不受影响：消息走 IM 长连接进进程，`setContent` 一样被调用。

## 参考的开源项目

- [NukeApp-OSS](https://github.com/dartcv/NukeApp-OSS)（模块本体 MIT，修补器 GPL-3.0）：设置页注入的视图策略、红包的消息类型 74 /
  `order_no` / `openRedPacket(..., "8.0.6")` 调用形状、DexKit 字符串锚点，均参考该项目。
- [抖仙人 douyim](https://github.com/1zzzzzlll/douyim)：libxposed API 102 模块的工程结构与元数据格式
  （`META-INF/xposed/{module.prop,java_init.list,scope.list}`），以及内容过滤的取数路径
  （播放面板 `getCurrentAweme()` + 可见 `VerticalViewPager` 兜底、滑动直接投递给 pager）。
  **该仓库未附 LICENSE、README 也没有许可条款，按默认“保留所有权利”处理，因此只参考思路，
  没有复制任何源码**；本工程 `FeedFilter` 为独立实现。

补充一句许可证的事实：NukeApp-OSS 的**模块本体是 MIT**，只有内置了 LSPatch 的修补器
（`apps/patcher`）才是 GPL-3.0。本工程没有使用修补器代码，并不受 GPL 约束；
这里的 GPL-3.0 是本工程自己的选择（想换 MIT 只需改 LICENSE 与本节）。

---

## 当前状态（2026-11-29 01:12 收尾）

已实现并装到真机（OPPO Reno8 5G / 抖音 41.3.0 / Vector 2.2）：

| 能力 | 状态 |
| --- | --- |
| 设置页注入「插件 / 抖牛」 | ✅ 已验证出现 |
| 点入口弹面板（无第三方跳转提示） | ✅ 已验证 |
| 面板读写在宿主与模块进程间同步 | ✅ 改走 ContentProvider，`content call` 返回 `auto_grab=true` |
| 防撤回 | ✅ hook `Message#isRecalled` 已挂接，待真机撤回验证 |
| 自定义骰子 | ✅ 正式版 / 极速版均可用。长按骰子选点数，选完直接发 |
| 自动抢红包 | ⚠️ hook 已挂到 `Message#getMsgType`（type 74），**尚未抓到真实红包消息**，待验证 |
| 后台红包监控（1.17.0） | ✅ 真机验证：`内容✓ 类型✓ 3/3构造`，抖音切后台后仍打印「后台监控捕获 … 后台」 |

### 踩过的坑（后续维护必看）

1. **更新模块后必须先在 Vector 管理器里刷新一次**，否则抖音主进程不注入，只有 `:sandboxed_process0` 加载 —— 表现是「功能全没反应」。
2. `XposedModule.getRemotePreferences()` 是**只读**实现：`edit()` 抛 `UnsupportedOperationException`（会让抖音直接崩），且读到的可能是**旧快照**（文件是 true，读出来 false）。配置一律走 `com.doudi.module.config` 这个 ContentProvider。
3. `onPackageReady` 阶段 `ActivityThread.currentApplication()` 还是 null，取 Context 必须懒加载。
4. 抖音启动时会恢复上次的设置页（早于 hook），并且会在数据回来后重建列表 —— 用 `Instrumentation.callActivityOnResume` + Activity 栈扫描 + 全局布局监听补注入。
5. 红包触发点不要用 `s:basic_ext_info` 那个方法（旁路，不触发），用 `Message#getMsgType()`。
