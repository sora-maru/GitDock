# GitDock

一款面向 Android 的开源应用仓库追踪与更新助手：自动扫描本机已安装应用并匹配其 GitHub 仓库，支持手动添加、版本更新检测、直链/镜像加速下载与更新日志预览。

## 核心功能

- **本机应用自动识别**：每次打开应用时扫描已安装应用，自动匹配对应的 GitHub 仓库并加入追踪列表。
- **深度识别**：索引未命中时，从 APK 中提取 GitHub 更新接口和仓库链接，结合包名与个人仓库核验 Release 中的 APK。仅自动追踪唯一高置信匹配，其他有效候选在船坞总览下方审核。
- **未识别应用**：在船坞总览搜索本机应用，单独重试扫描，或带入应用信息手动绑定。
- **添加与编辑仓库**：支持 GitHub 链接或 `owner/repo` 简写。可从卡片菜单或详情页修改显示名、仓库链接及预发布设置，换链保留应用关联并重新检查版本。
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
- 在线索引开关同时控制 GitHub 包名反推。APK 深度扫描与个人仓库匹配可分别关闭；APK 仅在本机限量读取，按应用更新时间缓存，不上传文件，只向 GitHub 核验候选仓库。单独扫描可重试七天内未命中的索引。
- 配置 Token 后可匹配本人拥有或协作的最近更新的 100 个公开或私有仓库。仅授予必要的读取权限；Token 用 Android Keystore 加密保存，不写入备份，也不会发送给下载镜像。私有仓库可追踪，但需要身份验证的 APK 链接可能无法直接下载。
- 包名与签名检查不能证明首次安装的 APK 来源可信，请使用可信镜像。系统仍需用户授权并确认安装，GitDock 不会静默安装应用。

## 项目文档

- 需求与技术规格说明见 [`docs/SPEC.md`](docs/SPEC.md)。
