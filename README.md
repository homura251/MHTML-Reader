# MHTML Reader

[![Android CI](https://github.com/homura251/MHTML-Reader/actions/workflows/android-ci.yml/badge.svg)](https://github.com/homura251/MHTML-Reader/actions/workflows/android-ci.yml)

一个面向 Android 的离线 MHTML 扫描浏览器。重点解决 Android Chrome 保存网页时“文件没有 `.mhtml` 后缀”和部分查看器把 UTF-8 错读成 Latin-1/Windows-1252 的问题。

## 核心能力

- **按文档结构识别**：先探测开头 4 KiB，普通非网页不再读取较大的前缀；疑似网页最多读 32 KiB。MHTML 验证顶层 multipart/related、真实边界和带来源的 HTML 部件；HTML 验证开头的文档标记，而不是在任意位置匹配标签。无后缀的 Chrome 网页存档仍可识别。
- **首屏只看 Downloads 本层**：启动时只显示下载目录中的直属网页，不展开子文件夹，不混入其他来源。Android 11+ 可以授予“所有文件访问”，也可以仅使用系统选择器（SAF）。
- **管理文件夹**：添加并记住所选文件夹，单独扫描或一起扫描，支持排除和取消排除整个子树。排除优先，不删除文件。手动打开过的文档单独列出。
- **扫描全部**：由用户明确发起；递归搜索当前可访问的共享存储、可用存储卷及授权文件夹。不越过 Android 私有目录限制。未授予所有文件访问时仅扫描已授权的文件夹。系统外部存储提供方的路径及同提供方文档 ID 用于去重；第三方不透明文档 ID 无法可靠对应本地路径，排除规则可能仅适用于该提供方。可中途取消，返回键回到 Downloads。成功读完 Downloads 本层的全量扫描会同步更新首屏，取消、失去权限或只扫描其他目录不会清空首屏。首次必须枚举并检查文件；之后缓存网页及未命中记录（大范围扫描最多缓存 12,000 条未命中，实际扫描数量不限），大小和修改时间未变化时直接复用。有些提供方不返回可靠元数据，这些文件仍会检查。
- **直接打开任意文件**：文件选择器使用 `*/*`，所以无后缀 Chrome 存档也可以选择；打开后再做内容 sniff。
- **正确处理 MHTML MIME**：支持 quoted-printable、base64、7bit/8bit/binary，按 MIME boundary 拆分资源。
- **编码不靠 WebView 猜**：根 HTML 的字符集优先级是 `Content-Type charset` → BOM → HTML `<meta charset>` → 严格 UTF-8；解析成 Unicode 后统一重新输出 UTF-8，并注入第一条 `<meta charset="utf-8">`。
- **编码人工覆盖**：UTF-8、GB18030/GBK、Big5、Shift_JIS、EUC-KR、Windows-1252。
- **完整离线资源**：HTML/CSS/图片等通过 `Content-Location` / `Content-ID` 映射给 WebView，不需要把源文件重命名成 `.mhtml`。
- **默认安全**：应用不声明 `INTERNET` 权限；WebView 禁止 file/content 访问；JavaScript 默认关闭；未包含在存档中的 HTTP/HTTPS 请求返回离线 404；主页面的 file/content/intent/自定义协议跳转也会被拦截。
- **Material 3 Expressive / Material You**：书库按 MHTML、HTML 及后缀筛选并显示数量；书库和编码设置使用分段列表；扫描慢速波浪与实时计数，在系统关闭动画时显示静态提示。Android 12+ 使用系统动态色；包含明暗主题、原生 ripple/overscroll、M3 container color roles、圆角层级、页内搜索与底部设置 sheet。采用官方 MaterialExpressiveTheme、弹性动效、变形按钮、分组文件列表、波浪进度和变形加载指示器。

## 已用真实 Chrome MHTML 验证编码

本工程的 `MhtmlParser` 已对提供的 11 MB Chrome/Blink MHTML 进行烟雾测试，结果：

```text
title=Free & unlimited Avatar/World ripping! | RipperStore Forums
charset=UTF-8
parts=40
containsChinese=true
containsMojibake=false
```

测试明确找到正常中文：`你好！看起来您对这段对话很感兴趣……`，且没有出现 `ä½...` 形式的 mojibake。

## 项目结构

```text
app/src/main/java/com/example/mhtmllens/
├── MainActivity.kt            # Compose App、文件选择、权限入口
├── MainViewModel.kt           # 扫描/打开状态
├── browser/
│   └── ArchiveWebView.kt      # 离线 WebView、资源拦截、UTF-8 重发射
├── mhtml/
│   └── MhtmlParser.kt         # MIME/MHTML 与编码解析核心
├── model/
│   └── ArchiveItem.kt
├── scanner/
│   └── ArchiveScanner.kt      # 无后缀扫描、SAF/Downloads
└── ui/theme/
    └── Theme.kt               # Material You 动态色与 Typography
```

## 应用标识

![MHTML Reader icon](design/app-icon.svg)

桌面名称、应用内标题、文档与发布命名统一为 MHTML Reader。保留原 applicationId `com.example.mhtmllens`，确保同签名升级时继续使用已有数据。启动图标使用 108×108 dp 自适应图层，彩色前景和 Android 13+ 主题图标共用居中的 66 dp 圆形安全区；背景保持铺满。CI 会检查普通、圆形和主题图标资源。

## 构建

建议环境：

- Android Studio 2026.x
- JDK 17 或更高
- Android SDK 37.1
- Android Gradle Plugin 9.3.3
- Gradle 9.5.0
- Kotlin 2.2.10
- Compose BOM 2026.12.00
- Material 3 1.5.0

仓库包含 `gradle-wrapper.properties`，但当前没有提交 Gradle wrapper JAR。GitHub Actions 使用 `gradle/actions/setup-gradle` 固定安装 Gradle 9.5.0，因此 CI 不依赖 wrapper；本地可直接用 Android Studio，或者安装 Gradle 后运行：

```bash
gradle wrapper --gradle-version 9.5.0
./gradlew assembleDebug
```

APK 通常生成在：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## GitHub Actions

`.github/workflows/android-ci.yml` 会在 `main` 分支 Push、Pull Request 和手动触发时运行：安装 JDK 17、Gradle 9.5.0、Android SDK 37.1，执行 Debug 单元测试及 Debug / Release 构建，验证 APK 签名、R8 mapping 与实测体积，在确认签名证书连续性后才会自动发布优化后的 Release APK。

单元测试包含无后缀 Blink MHTML 内容识别，以及 quoted-printable UTF-8 中文防 mojibake 回归测试。

## Android 11+ 的 Downloads 限制

Android 11+ 明确禁止通过 `ACTION_OPEN_DOCUMENT_TREE` 授权整个 `Download` 根目录，所以“自动扫描 Chrome 下载的无后缀文件”不能只靠普通 SAF 文件夹权限。本项目因此把“所有文件访问”作为自动扫描模式；单文件打开仍然走 SAF，不需要全盘权限。

如果准备发布到 Google Play，请先检查 `MANAGE_EXTERNAL_STORAGE` 的 Play 政策适用性；个人使用、企业分发或侧载不受商店审核流程影响。

## 编码策略为什么能避免 `ä½ å¥½...`

`ä½...` 的本质是 UTF-8 字节先被错误解码成单字节字符。本项目不会让 WebView直接猜原始 MHTML 字节：

1. 先按 MIME 的 `Content-Transfer-Encoding` 还原原始字节；
2. 再从 MIME/BOM/HTML meta 判定字符集；
3. 在 Kotlin 层正确解码成 Unicode；
4. 移除可能冲突的旧 charset meta；
5. 统一编码成 UTF-8 后喂给 WebView。

因此“传输编码”和“字符编码”不会混在一起处理。

## 安全取舍

离线存档属于不可信输入，所以默认关闭 JavaScript，而且不提供 `addJavascriptInterface`。如果用户手动开启脚本，外部网络请求仍由 `WebViewClient` 拦截；应用本身也没有 INTERNET 权限。这样能兼顾多数 Chrome 静态快照和本地浏览安全。

## Release 瘦身与签名

AGP 9.3 的 `optimization { enable = true }` 开启 R8 Full Mode、代码优化与混淆、优化型资源压缩及默认 keep 规则。只保留 14 个实际使用的 Material Rounded 矢量图标（许可见 `licenses/`）；不限制语言或 ABI。WebView 的离线网络限制、存档 CSP 和默认关闭 JavaScript 的策略不变。

```bash
gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
python3 tools/apk_size_report.py app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release.apk
```

CI 与历史 pre-60（20,082,871 bytes）及本次 Debug APK 比较实测体积，发布 APK 和体积报告，另存 R8 mapping。

未配置稳定签名时，CI 仅提供 Debug 签名的优化测试包作为 Actions Artifact，不自动发布 GitHub Release。不同 CI 运行的 debug keystore 不保证一致，覆盖升级取决于证书是否相同。稳定签名可在 GitHub Actions Secrets 中配置 `MHTML_SIGNING_KEYSTORE_BASE64`、`MHTML_SIGNING_STORE_PASSWORD`、`MHTML_SIGNING_KEY_ALIAS`、`MHTML_SIGNING_KEY_PASSWORD`，仅 main 使用签名 secrets。仓库 Actions Variables 还需用 `MHTML_RELEASE_CERT_SHA256` 明确记录已分发版本的预期证书 SHA-256；签名缺失或指纹不符时只保留测试包，不发布覆盖升级。不要为了让流程通过而改用新指纹。本地构建使用 `MHTML_SIGNING_KEYSTORE` 指向私有 keystore，并提供后三个环境变量。不要提交私钥或密码。签名不一致时，请先备份数据，勿直接卸载旧版。
