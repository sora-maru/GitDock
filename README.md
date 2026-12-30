# GitDock

一款面向 Android 的开源应用仓库追踪与更新助手：自动扫描本机已安装应用并匹配其 GitHub 仓库，支持手动添加、版本更新检测、直链/镜像加速下载与更新日志预览。

## 核心功能

- **本机应用自动识别**：每次打开应用时扫描已安装应用，自动匹配对应的 GitHub 仓库并加入追踪列表。
- **灵活手动添加**：支持直接输入完整 GitHub 仓库链接或 `owner/repo` 简写格式。
- **启动自动检查更新**：打开应用后自动查询列表中各仓库的最新 Release，直观展示可更新状态。
- **直链与镜像加速下载**：支持镜像测速、自定义镜像和下载失败自动回退；覆盖安装前校验包名与签名。
- **配置备份与恢复**：可导出 GitDock JSON 备份，并导入 GitDock 或 Obtainium 的追踪配置。
- **更新日志查看**：支持在应用内阅读各版本 Release Notes（Markdown 排版）。
- **现代化 Android UI**：参考 GitHub 热门高颜值开源 Android 应用的 Material 3 / Material You 设计规范。
- **纯云端构建**：通过 GitHub Actions 自动编译并产出 APK，无需在本地环境编译。

## 安装与云端发布

支持 Android 8.0 及以上版本。在 GitHub Actions 的「Android 云端构建」中手动触发，或推送到 `main`、创建面向 `main` 的拉取请求。流水线使用 Java 17 和 Gradle 8.11.1，依次执行单元测试、Lint、Debug 与 Release 构建，成功后在 Artifacts 中提供两种 APK。仓库不包含 Gradle Wrapper 二进制文件。

推送 `v*` 标签会创建 GitHub Release 并附带 Release APK。正式发布前，请在仓库的 Actions Secrets 配置 `KEYSTORE_BASE64`（签名文件的 Base64）、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。未提供签名文件或在拉取请求中构建时使用临时调试签名；标签发布会以 `GitDock-<tag>-debug-signed.apk` 命名并在发布说明中提示，**不同运行之间不能保证覆盖安装**。发布新版本还需更新应用模块中的版本号和版本代码。

## 权限与数据

- 开启在线匹配时，未匹配的包名会先查 F-Droid，再查 IzzyOnDroid；查询结果缓存七天，可在设置中关闭在线匹配，或从 GitHub 官方直链更新本机映射库。
- 可选 GitHub Token 使用 Android Keystore 加密保存，不写入配置备份，也不会发送给下载镜像。建议使用仅可读取公开信息的令牌。
- 包名与签名检查不能证明首次安装的 APK 来源可信，请使用可信镜像。系统仍需用户授权并确认安装，GitDock 不会静默安装应用。

## 项目文档

- 需求与技术规格说明见 [`docs/SPEC.md`](docs/SPEC.md)。
