# GitLabPlus (IntelliJ IDEA 插件)

[![Build](https://github.com/cn3shy/GitLabPlus/actions/workflows/build.yml/badge.svg)](https://github.com/cn3shy/GitLabPlus/actions/workflows/build.yml)
[![Version](https://img.shields.io/jetbrains/plugin/v/34316.svg?label=version)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)
[![Downloads](https://img.shields.io/jetbrains/plugin/d/34316.svg?label=downloads)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)
[![Rating](https://img.shields.io/jetbrains/plugin/r/stars/34316.svg?label=rating)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)

在 IntelliJ IDEA 中创建、查看 GitLab Merge Request，并从 GitLab 组批量克隆项目。

## 功能特性

### 创建 Merge Request

- 自动识别当前项目的 GitLab 远程仓库（HTTPS / SSH；未注册 Git 根的目录也可识别）
- 多行批量创建：每行独立选择项目、源/目标分支与审核人，单独填写标题
- 项目候选来自 IDE 中已登记 / 打开的本地 Git 仓库；右键多选项目时自动建行
- 基于源/目标分支差异 commit 自动生成标题，自动过滤 merge / jenkins / update 开头的提交
- 行内 🔄 按当前行的分支差异刷新标题；底部“生成全部标题”逐条生成
- 底部“分支历史”可将历史分支组合一键填入所有行（跨项目共享）
- 审核人下拉自动匹配项目成员，支持输入搜索；审核人同时作为指派人
- 分支规则校验：develop / release / master 只能作为目标分支
- 创建成功后按行汇总结果，可一次打开全部 MR；失败行给出可读原因

### 查看 Merge Request

- IDE 右侧边栏 GitLabPlus 工具窗口，按 Group → 项目 → MR 三层展示
- 范围切换：我创建的 / 指给我的；状态筛选：已打开 / 已合并 / 已关闭
- 支持多服务器切换，查询设置页中已保存 Token 的服务器，不依赖当前项目
- 树上方全部展开 / 全部收缩；悬停显示作者、指派给、分支、目录与链接
- 双击 / 回车直达 MR 页面；右下角“重启窗口”重新读取设置并查询
- 已合并状态仅查询最近更新的前 100 条

### 批量克隆 GitLab 项目

- 选择服务器与组（下拉只列最上层组，组内项目连同子组一起加载）
- 勾选仓库或“全选本组”；已归档项目默认隐藏，可手动显示
- 指定分支（留空 = 各仓库默认分支；不存在时回退默认分支并标注）与目标目录
- 并行克隆 1–8 个仓库，每个仓库在右下角状态栏显示独立进度，可单独取消
- 默认把所有仓库直接平铺到目标目录；勾选“保持目录结构一致”则按子组层级落盘（不包含所选组名）；目标目录已存在的仓库自动跳过
- 完成后汇总成功 / 分支回退 / 跳过 / 失败 / 已取消，可一键打开目标目录
- 克隆使用 HTTPS + Token，完成后自动清除 origin 地址中的凭据

### 通知与配置

- 定时提醒：定时查询“指给我的”MR，有新指派或更新时通知（默认关闭，间隔可配置）
- 评论提醒：定时查询“我提交的”MR，有人发表新评论时通知（默认关闭，间隔可配置；不计自己的评论与系统消息）
- 通知方式可多选：IDE 气泡（默认）、IDEA 窗口弹窗、系统通知 + 任务栏闪烁（仅 Windows）
- 通知上的“打开 MR / 查看列表”按钮点击后不会失效
- 多服务器 Personal Access Token 统一管理，保存在本机插件配置中，升级插件无需重新配置

## 安装

**兼容性**：IntelliJ IDEA 2025.3（build 253）及以上，不设上限。

### JetBrains Marketplace（推荐，自动更新）

插件主页：[JetBrains Marketplace](https://plugins.jetbrains.com/plugin/34316-gitlabplus)

1. 打开插件主页点 **Install to IDE**，或 IDEA → Settings → Plugins → **Marketplace** → 搜索 `GitLabPlus` → 安装。
2. 之后发版时 IDE 会自动检测并提示更新。

### 手动安装

1. 从 [Releases](https://github.com/cn3shy/GitLabPlus/releases) 下载 zip。
2. IDEA → Settings → Plugins → ⚙ → Install Plugin from Disk → 选择 zip。
3. 重启 IDEA。

## 快速开始

在 **Settings → Other Settings（其他设置）→ GitLabPlus → Access Token** 中为 GitLab 服务器配置 Personal Access Token。Token 在 GitLab → 用户设置 → Access Tokens 中创建，需勾选 `api` 权限；保存在本机插件配置中，升级插件无需重新配置。

## 使用说明

### 创建 Merge Request

入口：顶部工具栏 **创建 Merge Request**；或 Git / VCS 主菜单（无 Git 管理的项目为 VCS 菜单）/ 项目视图右键 → Git → **创建 Merge Request**。

1. 每行对应一个 MR：选择项目、源分支、目标分支与审核人，填写标题。
2. 分支下拉会从对应项目拉取远端分支，也可直接输入；行内 🔄 按该行分支差异刷新标题。
3. 底部“分支历史”可把历史分支组合填入所有行；**+ 新增行** 添加 MR；**生成全部标题** 逐条生成。
4. 提交后按行汇总成功 / 失败；成功行可一次打开全部 MR。

说明：

- 最近使用的分支组合与审核人会记入跨项目共享的历史，下次自动带出；可在设置页 **历史记忆** 中编辑或删除。
- develop / release / master 只能作为目标分支。

### 查看 Merge Request

入口：IDE 右侧边栏 **GitLabPlus** 工具窗按钮。

- 顶部选择服务器、状态与范围后点 **查询**；窗口会记住上次的查询条件。
- MR 按 Group → 项目 → MR 分组展示，双击 / 回车在浏览器打开。
- 鼠标悬停在 MR 上显示作者、指派给、分支、目录与链接。
- 树上方可全部展开 / 全部收缩；右下角 **重启窗口** 重新读取设置并查询。

### 克隆 GitLab 项目

入口：Git / VCS 主菜单（无 Git 管理的项目为 VCS 菜单）/ 项目视图右键 → Git → **克隆 GitLab 项目**；或 GitLabPlus 工具窗顶部的 **克隆项目** 按钮。

1. 选择服务器；在“组”下拉中选择目标组（只显示最上层组，组内项目连同子组一起加载）。
2. 在项目树中勾选需要克隆的仓库，或点 **全选本组**；已归档项目可勾选 **显示已归档** 查看。
3. 选择分支（留空 = 各仓库默认分支）与目标目录（默认当前项目根目录）；可勾选 **并行克隆** 并设置并发数（1–8，默认 4）。
4. 点 **开始克隆**：默认按 `<目标目录>/<仓库名>` 平铺落盘；勾选 **保持目录结构一致** 则按 `<目标目录>/<相对所选组的路径>` 落盘（不包含所选组名，保留子组层级）。
5. 每个仓库在 IDEA 右下角状态栏显示独立进度，可单独取消；结束后查看结果汇总，可一键打开目标目录。

说明：

- 目标目录中已存在的仓库目录会被跳过，不会删除或覆盖。
- 克隆使用 HTTPS + Token；完成后自动把 origin 地址改回不含凭据的地址。
- 上次使用的服务器、组、分支、是否保持目录结构一致与并行设置会被记住。

## 设置

- **Access Token**：管理各 GitLab 服务器的 Personal Access Token。
- **历史记忆**：查看 / 编辑 / 删除跨项目共享的历史分支组合与审核人。
- **定时提醒**：定时查询“指给我的 MR”，有新指派或更新时通知（默认关闭，间隔可配置）。
- **评论提醒**：定时查询“我提交的 MR”的新评论，有人评论时通知（默认关闭，间隔可配置）。

通知方式（可多选，作用于定时提醒与评论提醒；创建 MR 成功的通知固定使用气泡）：

| 方式 | 说明 |
| --- | --- |
| IDE 气泡通知 | IDE 右上角弹出气泡，几秒后自动消失（默认） |
| IDEA 窗口弹窗 | 非模态弹窗，一直留在屏幕上，需手动关闭；不抢焦点 |
| 系统通知 + 任务栏闪烁 | IDE 不在前台时发送到系统通知中心，并闪烁任务栏图标直到切回 IDE（仅 Windows） |

## 构建

需要 JDK 17+：

```bash
./gradlew buildPlugin          # macOS / Linux
.\gradlew.bat buildPlugin      # Windows
```

产物在 `build/distributions/` 目录下，可直接在 IDEA 中安装。

## 反馈与许可

- 问题反馈：[GitHub Issues](https://github.com/cn3shy/GitLabPlus/issues)
- 许可证：[MIT License](LICENSE)
