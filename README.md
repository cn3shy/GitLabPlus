# GitLabPlus (IntelliJ IDEA 插件)

[![Build](https://github.com/cn3shy/GitLabPlus/actions/workflows/build.yml/badge.svg)](https://github.com/cn3shy/GitLabPlus/actions/workflows/build.yml)
[![Version](https://img.shields.io/jetbrains/plugin/v/34316.svg?label=version)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)
[![Downloads](https://img.shields.io/jetbrains/plugin/d/34316.svg?label=downloads)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)
[![Rating](https://img.shields.io/jetbrains/plugin/r/stars/34316.svg?label=rating)](https://plugins.jetbrains.com/plugin/34316-gitlabplus?noRedirect=true)

在 IntelliJ IDEA 中快速管理 GitLab

## 功能

- 自动识别当前项目的 GitLab 远程仓库（支持 HTTPS / SSH URL）
- 基于 Personal Access Token 认证（Token 保存在插件本机配置文件中，升级插件无需重新配置）
- 自动获取远程分支列表和项目成员列表
- 多行批量创建 MR：每行独立选项目与源/目标分支、单独填写标题，行内 🔄 按分支差异刷新标题，底部"生成全部标题"逐条生成
- 底部"分支历史"下拉：选中即把历史分支组合填入所有行（跨项目共享）
- 基于源/目标分支差异 commit 自动生成 MR 标题（自动过滤 merge / jenkins / update 开头的提交）
- 分支规则校验：主干分支（develop / release / master）只能作为目标分支
- 记住上次使用的分支和审核人，下次自动填充
- 下拉选择审核人（自动匹配项目成员，支持输入搜索）
- 查看 Merge Request：查询配置服务器上**我创建的**与**指给我的** MR，在 IDE 侧边栏工具窗口中按目录（Group）分组展示，双击直达 MR 页面
  - 支持范围单选（我创建的 / 指给我的）、状态筛选（已打开 / 已合并 / 已关闭）与远程目录过滤
  - 已合并状态只查询前 100 条（按更新时间倒序）
  - 树上方提供全部展开 / 全部收缩；鼠标悬停 MR 显示浮动详情（作者 / 指派给 / 分支 / 目录 / 链接）
  - 右下角"重启窗口"按钮可重建该窗口（重新读取设置并重新查询），等同关闭后重新打开
- 从 GitLab 批量克隆组内项目：选择服务器与组（下拉列出你所在的组，含子组），勾选仓库或一键全选本组，指定分支与目标目录后克隆；并发数可配置（1–8），每个仓库在右下角状态栏有独立进度；按子组层级落盘（不含所选组名）；目标目录默认当前项目根目录，目录已存在自动跳过，指定分支不存在时回退默认分支并标注；克隆完成后 origin 地址自动清除 Token

## 入口

- **顶部工具栏**：主工具栏右侧的"创建 Merge Request"按钮（保持独立按钮，不进分组）
- **主菜单 / 项目右键菜单**：Git（VCS）菜单与 Project 视图右键 → Git → **创建 Merge Request**（直接位于 Git 菜单下，无子菜单）
- **查看 Merge Request**：IDE 右侧边栏 **GitLabPlus** 工具窗格按钮（插件图标，未激活自动灰化 / 激活显示彩色；也可双击侧边栏按钮打开），面板可停靠 / 拖放，与 Project 视图同款交互；面向设置页配置列表中已保存 Token 的 GitLab 服务器查询（不依赖当前项目），支持多服务器切换。
- **克隆 GitLab 项目**：Git 主菜单 / 项目视图右键 → Git → **克隆 GitLab 项目**；或点击 GitLabPlus 工具窗顶部的 **克隆项目** 按钮。

## 克隆 GitLab 项目

1. 在 **Settings → 其他设置 → GitLabPlus → Access Token** 中配置好服务器的 Personal Access Token（需 `api` 权限）。
2. 打开"克隆 GitLab 项目"对话框，选择服务器；在"组"下拉框中选择目标组（列表为 GitLab 的 Groups，只显示最上层组，父组下的子组不重复出现；组内项目会连同所有子组一起加载）。
3. 在项目树中勾选需要克隆的仓库，或点"全选本组"；已归档项目默认隐藏，可勾选"显示已归档"。
4. 选择分支（留空 = 各仓库默认分支；指定分支在某个仓库不存在时自动回退并标注）和目标目录（默认当前项目根目录）；可勾选"并行克隆"并设置并发数（1–8，默认 4）。
5. 点"开始克隆"：按 `<目标目录>/<相对所选组的路径>` 落盘（不包含所选组名，保留子组层级）；每个仓库在 IDEA 右下角状态栏显示独立的克隆进度（点击进度区域可查看全部任务），可单独取消。
6. 结束后弹出结果汇总：成功 / 成功（分支回退）/ 跳过（目录已存在）/ 失败 / 已取消，可一键打开目标目录。

说明：

- 目标目录中已存在的仓库目录会被跳过，不会删除或覆盖。
- 克隆使用 HTTPS + Token；完成后自动把 origin 地址改回不含凭据的地址。
- 上次使用的服务器、组、分支、并行设置会被记住，下次打开自动带出；目标目录默认当前项目根目录。

## 构建

```bash
# 需要 JDK 17+
./gradlew buildPlugin
```

构建产物在 `build/distributions/` 目录下，可直接在 IDEA 中安装。

## 安装

### 方式一：JetBrains Marketplace（推荐，自动更新）

插件主页：[JetBrains Marketplace](https://plugins.jetbrains.com/plugin/34316-gitlabplus) https://plugins.jetbrains.com/plugin/34316-gitlabplus  

1. 打开插件主页点 **Install to IDE**，或 IDEA → Settings → Plugins → **Marketplace** → 搜索 `GitLabPlus` → 安装
2. 之后每次发版，IDE 会自动检测并提示更新

### 方式二：手动安装

1. 从 [Releases](https://github.com/cn3shy/GitLabPlus/releases) 下载 zip
2. IDEA → Settings → Plugins → ⚙ → Install Plugin from Disk → 选择 zip 文件
3. 重启 IDEA

## 配置

### Access Token
Token 统一在 **Settings → Other Settings(其他设置)→ GitLabPlus → Access Token** 中配置(需在 GitLab → 用户设置 → Access Tokens 中创建,勾选 `api` 权限)。

### 项目记忆 
各项目上次使用的源 / 目标分支与审核人,可编辑或清除
### 定时提醒
定时查询"指给我的 Merge Request",有新指派或有更新时弹通知(默认关闭,间隔可配置;查询的是"查看 MR"窗口上次使用的那台服务器)

**通知方式**(可多选,**仅作用于定时提醒**;创建 MR 成功的通知固定用 notice 气泡):

| 方式 | 说明 |
| --- | --- |
| notice 气泡通知 | IDE 右上角弹出气泡,几秒后自动消失(**默认**) |
| IDEA 窗口弹窗通知 | 弹出的提醒窗口一直留在屏幕上,不自动消失,需手动关闭;非模态、不抢焦点(不会把 IDEA 顶到前台) |
| 系统通知 + 任务栏闪烁 | IDE 不在前台时发到操作系统通知中心(纯文本、没有按钮),同时任务栏上的 IDEA 图标闪动,直到切回 IDE(闪烁仅 Windows) |

通知上的按钮(打开 MR / 查看列表)点过之后不会失效,可以继续点。

## 技术栈

- Kotlin + Gradle (Kotlin DSL)
- IntelliJ Platform SDK 2025.3+
- Gson (JSON 解析)
- Java HttpClient (网络请求)
