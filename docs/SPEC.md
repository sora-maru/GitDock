# RepoRadar 项目规格说明书

## 1. 项目定位

- **平台**：Android APK（Kotlin + Jetpack Compose + Material 3）
- **本地目录**：`C:\work\RepoRadar`
- **远程仓库**：`https://github.com/sora-maru/RepoRadar`（公开仓库）
- **编译方式**：全程使用 GitHub Actions 云端编译（不在本地执行 Gradle / Android SDK 编译）

## 2. 核心需求清单

1. **Android APK 形态**
   - 原生 Kotlin + Jetpack Compose 实现，支持 Android 8.0+（API 26+），适配 Material You 动态取色与深浅色主题。
2. **启动自动扫描本机应用并匹配 GitHub 仓库**
   - 每次打开应用时扫描设备已安装的用户应用（获取包名、应用名、版本号、图标）。
   - 通过内置精选开源应用包名映射表 + 在线索引/仓库匹配机制（例如基于包名、应用元数据、F-Droid/IzzyOnDroid/开源索引映射及 GitHub 检索兜底）自动识别对应 GitHub 仓库，并将新识别到的应用加入追踪列表（支持用户忽略/移除，避免误报重复添加）。
3. **手动添加仓库**
   - 提供便捷的手动添加输入框，自动解析并校验以下格式：
     - 完整链接：`https://github.com/{owner}/{repo}`（兼容末尾 `/`、`.git`、`/releases` 等路径后缀）
     - 简写格式：`{owner}/{repo}`
   - 支持将手动添加的仓库与本机已安装应用自动或手动关联包名，以准确比对本地与远端版本。
4. **打开应用自动查询新版本**
   - 应用启动后自动并发查询追踪列表中各仓库的 GitHub Latest Release（合理处理 API 限流、ETag/缓存、可选配置 GitHub Token 提额）。
   - 清晰区分「有新版本」「已是最新」「未安装 / 仅追踪」「检查失败」等状态，支持下拉刷新与单条重检。
5. **直链下载与镜像加速源下载**
   - 自动识别 Release Assets 中的合适 APK（结合设备 ABI，如 `arm64-v8a` / `universal` 优先，同时允许展开选择其他 APK 资产）。
   - 下载方式支持：
     - GitHub 官方直链下载
     - 内置多个常用 GitHub 加速镜像源切换 + 支持用户自定义镜像前缀
   - 支持显示下载进度、断点/取消、APK 校验及唤起系统安装器（`FileProvider` + `REQUEST_INSTALL_PACKAGES`）。
6. **更新日志查看**
   - 支持在详情页或底部抽屉中查看最新版本及历史版本的 Release Notes，支持 Markdown 渲染（标题、列表、代码块、链接跳转等）与发布时间/文件大小展示。
7. **UI 设计参考**
   - 参考 GitHub 热门且公认高颜值的开源 Android 应用（如 **Seal**、**Obtainium**、**Read You**、**Droid-ify**、**Mihon** 等）的 Material 3 Expressive 风格：
     - 干净克制的卡片层级与大圆角、柔和的 tonal surface 配色、动态取色（Dynamic Color）
     - 清晰的信息密度：应用图标、仓库标识、本地版本 → 最新版本徽章、快捷更新/日志入口
     - 流畅的动效过渡、底部导航/筛选标签（全部 / 可更新 / 已扫描发现）、空状态与加载骨架屏
8. **GitHub 公开仓库与云端编译**
   - 源码托管于公开 GitHub 仓库 `sora-maru/RepoRadar`。
   - 配置 GitHub Actions 工作流（`.github/workflows/android-build.yml`），在 push / 手动触发 / tag 发布时自动执行 Kotlin/Android 编译、Lint/测试与 APK 构建，上传 Artifact 并在打 Tag 时自动发布 GitHub Release（附带可安装的签名 APK）。

## 3. 架构与交付建议（供新会话开展实施）

- **技术栈**：Kotlin、Jetpack Compose、Material 3、Coroutines + Flow、Room（本地持久化追踪列表/缓存/忽略列表）、Ktor 或 OkHttp + Retrofit + Kotlinx Serialization、Coil（图标加载）、Compose Markdown 渲染库。
- **CI 策略**：因为本地不编译，每次完成里程碑代码后提交并推送至 GitHub，利用 GitHub Actions 日志验证编译、静态检查与单测，直至工作流全绿并产出可安装 APK。
