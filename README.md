# 思源笔记 · YouthLite Android（安卓端外壳仓库）

本仓库基于 [siyuan-android v3.9.0](https://github.com/siyuan-note/siyuan-android)（基线提交 `5b23b92`）创建 `android-lite` 分支，作为个人自用版 **YouthLite** 的 Android 原生宿主容器，配套前端与共用 Go 内核源码位于 [siyuan-YouthLite](https://github.com/git0207/siyuan-YouthLite)（`windows-lite` 分支）。

## 一、创建分支的目的

为配合 Windows 端 YouthLite 打造一致的个人双端笔记体验，本分支专注提供 Android 端的原生安全存储、异步桥接、生命周期同步与本地构建能力：

- **本地凭据硬件级保护**：通过 Android Keystore（AES-256-GCM）加密存储阿里云 OSS 的 AccessKey 与端到端加密主密钥，明文不落盘。
- **流畅的非阻塞桥接**：将 OSS 双向同步、加密备份、快照查询与恢复放到独立后台线程执行，避免阻塞 WebView 主线程导致界面卡顿。
- **切后台自动落盘同步**：在应用退到后台（`onStop`）时通知前端先完成编辑事务落盘并触发 OSS 自动同步，降低跨设备记账/记录遗漏。

## 二、目前已实现的功能

第 53 版双端已验收。Android 测试包基于本仓库 `71b5079`，沿用第 52 版的 `app.zip`，使用[主仓库第 53 版源码](https://github.com/git0207/siyuan-YouthLite/commit/c065bd89639bdfe939bb50e8ca37064539fdb754)重新构建 ARM64 `kernel.aar`。共享内核在 OSS 上传遇到临时网络故障时降低并发，对不可覆盖的数据块最多额外重试两次，连续成功后逐步恢复并发。

第 52 版双端已验收。Android 原生代码沿用 `f1eec9c`，构建时使用[主仓库第 52 版源码](https://github.com/git0207/siyuan-YouthLite/commit/2added1b01820217baec252e4027e56c06895799)生成的 `kernel.aar` 和 `app.zip`，以保持移动端与桌面端的页面图标和引用统计规则一致。

配合主仓库 `windows-lite` 编译产出的 `kernel.aar`（ARM64 Go 内核）与 `app.zip`（移动端前端资源），安卓端完整支持以下能力：

1. **Android Keystore 加密配置存储**（`CloudBackupVaultStore.java`）：
   - 独立管理阿里云 OSS 区域、Endpoint、Bucket、对象前缀、仓库 ID、AccessKey ID/Secret 与加密主密钥；
   - 支持凭据脱敏展示、合并更新以及多仓库发现与直接切换（保留本地笔记，无需手动清目录）。
2. **非阻塞 `JSAndroid` 异步桥接**（`JSAndroid.java`）：
   - **云端加密备份与恢复**：`cloudBackupStatus`、`cloudBackupTestAsync`、`cloudBackupConfigureAsync`、`cloudBackupStart`、`cloudBackupSnapshotsAsync`、`cloudRetentionAsync`、`cloudBackupRestoreStart`、`cloudBackupClearIsolation`、`cloudBackupExportRecovery`。
   - **阿里云 OSS 自动双向同步**：`ossSyncStatus`、`ossSyncWorkspaceAsync`、`ossSyncReadRecovery`，内置独立异步执行器与 Wi-Fi / 有线网络状态检测。
3. **后台生命周期同步钩子**（`MainActivity.java`）：
   - 应用进入后台时向 WebView 触发同步钩子，等待编辑器落盘后尝试立即执行 OSS 同步。
4. **手机端专属界面与交互**（由主仓库移动端前端提供）：
   - 聚合首页（常用页面、年度目录、最近打开）、面包屑一键「返回上级」与「新建子文档」、父页面直属子页面展示与页内筛选、多维表格只读摘要（表格 / 月历时间轴 / 看板分类面板），以及移除官方账号/订阅/更新入口后的精简设置页。

## 三、相对原版 v3.9.0 做了哪些改动

| 文件 / 模块 | 相对原版 v3.9.0 的具体改动 |
|---|---|
| `app/src/main/java/org/b3log/siyuan/CloudBackupVaultStore.java` | **新增**：基于 Android Keystore（AES-256-GCM）的 OSS 凭据与主密钥安全存储模块，支持发现/切换仓库及配置合并。 |
| `app/src/test/java/org/b3log/siyuan/CloudBackupVaultStoreTest.java` | **新增**：覆盖凭据加解密、合并更新、掩码脱敏与仓库切换的 JVM 单元测试。 |
| `app/src/main/java/org/b3log/siyuan/JSAndroid.java` | **修改**：新增云端备份、空间统计、隔离恢复与阿里云 OSS 双向同步的后台异步桥接方法及 Wi-Fi 检测；移除此前过渡期引入的独立局域网同步桥接。 |
| `app/src/main/java/org/b3log/siyuan/MainActivity.java` | **修改**：在 `onStop` 生命周期接入阿里云 OSS 切后台同步钩子。 |
| `gradle.properties` | **修改**：适配 Windows 中文路径与本地离线构建环境配置（`android.overridePathCheck=true` 等）。 |
| 多语言文档 | 删除原版多语言 `README*.md`，统一为本中文项目说明文档。 |

## 许可证

本项目沿用上游 [siyuan-android](https://github.com/siyuan-note/siyuan-android) 的开源许可证，仅供个人学习与自用。
