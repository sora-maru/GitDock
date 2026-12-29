# RepoRadar

一款面向 Android 的开源应用仓库追踪与更新助手：自动扫描本机已安装应用并匹配其 GitHub 仓库，支持手动添加、版本更新检测、直链/镜像加速下载与更新日志预览。

## 核心功能

- **本机应用自动识别**：每次打开应用时扫描已安装应用，自动匹配对应的 GitHub 仓库并加入追踪列表。
- **灵活手动添加**：支持直接输入完整 GitHub 仓库链接或 `owner/repo` 简写格式。
- **启动自动检查更新**：打开应用后自动查询列表中各仓库的最新 Release，直观展示可更新状态。
- **直链与镜像加速下载**：提供 GitHub 官方直链下载及可切换/自定义的镜像加速源下载。
- **更新日志查看**：支持在应用内阅读各版本 Release Notes（Markdown 排版）。
- **现代化 Android UI**：参考 GitHub 热门高颜值开源 Android 应用的 Material 3 / Material You 设计规范。
- **纯云端构建**：通过 GitHub Actions 自动编译并产出 APK，无需在本地环境编译。

## 项目文档

- 需求与技术规格说明见 [`docs/SPEC.md`](docs/SPEC.md)。
