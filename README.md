# GitDock

一款面向 Android 的开源应用仓库追踪与更新助手：自动扫描本机已安装应用并匹配其 GitHub 仓库，支持手动添加、版本更新检测、直链/镜像加速下载与更新日志预览。

## 核心功能

- **本机应用自动识别**：每次打开应用时扫描已安装应用，自动匹配对应的 GitHub 仓库并加入追踪列表。
- **灵活手动添加**：支持直接输入完整 GitHub 仓库链接或 `owner/repo` 简写格式。
- **启动自动检查更新**：打开应用后自动查询列表中各仓库的最新 Release，直观展示可更新状态。
- **直链与镜像加速下载**：提供 GitHub 官方直链下载及可切换/自定义的镜像加速源下载。
- **更新日志查看**：支持在应用内阅读各版本 Release Notes（Markdown 排版）。
- **现代化 Android UI**：参考 GitHub 热门高颜值开源 Android 应用的 Material 3 / Material You 设计规范。
- **纯云端构建**：通过 GitHub Actions 自动编译并产出 APK，无需在本地环境编译。

## 安装与云端发布

支持 Android 8.0 及以上版本。在 GitHub Actions 的「Android 云端构建」中手动触发，或推送到 `main`、创建面向 `main` 的拉取请求。流水线使用 Java 17 和 Gradle 8.11.1，依次执行单元测试、Lint、Debug 与 Release 构建，成功后在 Artifacts 中提供两种 APK。仓库不包含 Gradle Wrapper 二进制文件。

推送 `v*` 标签会创建 GitHub Release 并附带 Release APK。正式发布前，请在仓库的 Actions Secrets 配置 `KEYSTORE_BASE64`（签名文件的 Base64）、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。未提供签名文件或在拉取请求中构建时使用临时调试签名；标签发布会以 `GitDock-<tag>-debug-signed.apk` 命名并在发布说明中提示，**不同运行之间不能保证覆盖安装**。发布新版本还需更新应用模块中的版本号和版本代码。

## 权限与数据

- 应用列表用于在本机匹配仓库，开启在线匹配时会逐个向 GitLab 查询未匹配包名的 F-Droid 元数据，可在设置中关闭。只有能识别 GitHub 来源的条目才会自动加入追踪。
- 可选 GitHub Token 保存在应用私有的 DataStore 中，不随 APK 链接发送给镜像。建议使用仅可读取公开信息的令牌。选择第三方镜像前请确认其可信度。
- APK 大小与包结构检查不能证明来源可信。系统安装器仍需用户授权并确认安装，GitDock 不会静默安装应用。

## 项目文档

- 需求与技术规格说明见 [`docs/SPEC.md`](docs/SPEC.md)。
