# 微澜 · Glimpse

基于 **Kotlin Multiplatform + Compose Multiplatform** 构建的跨平台（Android / Windows）社交媒体无损媒体提取与下载工具。

---

## 核心特性

- **双平台媒体解析**：
  - **抖音（Douyin）**：支持图文、实况照片（Live Photo）与高码率视频无水印解析。
  - **X（Twitter）**：支持图片原图、GIF 动图、视频多码率流及敏感/受限推文解析；内置登录态 GraphQL `queryId` 动态自愈发现机制与免登录 Syndication 平滑回退。
- **无损与多格式导出**：
  - 支持最高画质优先（H.265 / 4K 原画流）与自定义多档位切换；
  - 支持实况照片原生双标准 XMP 单文件 `.jpg` 封装与 `MVIMG_` 命名兼容；
  - 支持动图（GIF）多格式导出封装（`.gif` / `.webp` / `.mp4` / 双份导出）。
- **灵活的账号凭证导入**：
  - 支持直接粘贴 Cookie 串、DevTools `cURL`、Netscape `cookies.txt` 导入（自动白名单提纯与 ASCII 校验）；
  - Android 端内置 WebView 辅助登录与提取；
  - 默认直连系统网络栈，无需额外繁琐配置。
- **本地安全与外观定制**：
  - 凭证本地加密保存，支持动态莫奈调色板与自定义相册保存子目录。

---

## 工程模块结构

- `:core:model`：跨平台通用媒体与平台枚举模型
- `:core:network`：基于 Ktor + OkHttp 的统一网络层
- `:core:media`：下载管理、动图编码封装、XMP 实况封装与双端存储实现
- `:core:database`：DataStore 设置持久化与加密凭证存储
- `:extractor:api`：提取器统一接口契约
- `:extractor:douyin`：抖音媒体提取器
- `:extractor:x`：X（Twitter）GraphQL / Syndication 提取器与动态自愈发现
- `:composeApp`：Compose Multiplatform 共享 UI 与桌面（Windows）打包入口
- `:androidApp`：Android 应用入口与内置 WebView 登录模块

---

## 构建与测试

```bash
# 运行全量核心单元测试
.\gradlew.bat :core:model:desktopTest :core:media:desktopTest :extractor:x:desktopTest :composeApp:desktopTest --no-daemon

# 构建 Android Release APK
.\gradlew.bat :androidApp:assembleRelease --no-daemon

# 构建 Windows 桌面发行目录 / 安装包
.\gradlew.bat :composeApp:createDistributable --no-daemon
```

---

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源。仅供个人学习与技术交流使用，请遵守各内容平台的服务条款与版权规范。
