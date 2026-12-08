# GitLabPlus · 从 GitLab 批量克隆组内项目 — 设计文档

- 日期：2026-12-08
- 状态：已确认
- 目标版本：2612.08.1

## 1. 意图与背景

公司内自建 GitLab（`git.dev.pansofthk.com`；443 端口 HTTPS 证书有效，9000 端口为明文 HTTP）。新同事入职时需要一次性把某个组（含子组）下的多个仓库拉到本地，保留组/子组目录结构，并按指定分支检出。

GitLabPlus 已有：按服务器保存 PAT 的配置服务、GitLab REST API 封装（HttpUtils + Gson）、DialogWrapper 表单（创建 MR）、侧边栏工具窗。本功能复用这些基础设施，在 IDE 内完成"选服务器 → 选组 → 勾选仓库或全选 → 选分支 → 选目标目录 → 批量克隆 → 结果汇总"。

## 2. 目标

- 一次操作克隆一个组（含所有子组）内任意数量的仓库。
- 保留组内子组层级：`<目标目录>/<相对所选组的路径>`，不包含所选组自身的名字。
- 支持为所有仓库指定同一分支；缺失该分支时回退默认分支并明确标注。
- 并行克隆（并发数可配置 1–8）、逐仓库进度、可取消、逐仓库结果（成功 / 跳过 / 失败原因）。
- 复用现有 PAT；不改动现有 MR 功能。

## 3. 非目标 / 反目标

非目标：OAuth 登录；SSH 克隆；子模块初始化；仓库定期同步 / 批量更新；欢迎页入口；共享项目（`with_shared=false`）。

反目标（绝对不做）：删除或覆盖已存在的目标目录；把 Token 留在 `.git/config` 或日志里；一个仓库失败中断整批；静默使用错误分支。

## 4. 约束

- Kotlin，IntelliJ Platform 2025.3（sinceBuild 253），JVM toolchain 17；沿用现有依赖（Gson、Git4Idea）。
- 只支持 GitLab v4 API（与现有代码一致）。
- 认证用现有 Access Token 设置页中的 PAT（需 `api` 权限，README 已要求）。
- 组 / 项目 / 分支 API 走服务器级 API 客户端（参考 `GitLabServerApi` 的 https→http 探测方式）。
- 克隆调用系统 git（与 `MrRepoGateway.originUrl` 一致），不引入新依赖。
- UI 用 Swing + IntelliJ UI 组件，风格与现有对话框 / 工具窗一致；中文文案。

## 5. 方案取舍

| 方案 | 结论 | 原因 |
|---|---|---|
| A 向导式对话框 + 后台克隆任务 | 采用 | 与"创建 MR"交互一致，改动集中；一次性入职场景足够 |
| B 工具窗第二个页签 | 不采用 | 改动大、侧边栏空间有限；留待未来"批量更新"场景 |
| 克隆走 Git4Idea API | 不采用 | 目标目录通常在项目外，无需注册仓库；需处理凭据与仓库注册，复杂度高 |
| 克隆走系统 git 子进程 + 并行 4 | 采用 | 与现有代码一致；HTTPS + PAT 行为可控 |
| OAuth | 不采用 | 插件已有 PAT 管理，OAuth 需注册应用 + 本地回调，纯重复 |

## 6. 交互设计

### 6.1 入口

- Git 主菜单、项目视图右键 Git 子菜单："克隆 GitLab 项目"（与"创建 Merge Request"并列）。
- GitLabPlus 工具窗顶部工具栏新增"克隆项目"按钮，打开同一对话框。
- 入口在已打开项目内可用；不依赖当前项目是否为 Git 仓库。

### 6.2 对话框

```
┌─ 从 GitLab 克隆项目 ─────────────────────────────────────┐
│ 服务器 [git.dev.pansofthk.com ▼]   组 [pansofthk/backend ▼]│
├──────────────────────────────────────────────┬───────────┤
│ ☑ 全选本组（含子组，N 个仓库）                 │ 已选 12 个 │
│ ▾ pansofthk/backend                          │           │
│    ▾ 订单                             [全选]  │ 分支:     │
│       ☑ api-service   默认 develop            │ [develop▼]│
│       ☐ web-admin     默认 master             │           │
│    ▸ 基础平台                                 │ 目标目录: │
│                                              │ [D:\work…]│
│                                              │ [浏览...] │
├──────────────────────────────────────────────┴───────────┤
│ 将克隆到 D:\work\订单\api-service …                       │
│                                      [开始克隆] [取消]     │
└──────────────────────────────────────────────────────────┘
```

布局细节：

- 顶部：服务器下拉（有 Token 的 host，默认上次使用）、组选择（普通下拉，直接列出当前用户在 GitLab `/dashboard/groups` 可见的组，显示 `full_path`）。
- 中部：项目复选树。根 = 选中组；子组为中间节点；项目为叶子（显示名称 + 默认分支；空仓库 / 归档有标注）。勾选子组 = 全选其下项目；"全选本组 / 全不选"；"显示已归档"复选框；已选 N/共 M。
- 底部：分支（可编辑下拉，候选来自第一个勾选项目的远端分支；空 = 各仓库默认分支）、目标目录（文本框 + 浏览按钮，默认当前 IDEA 项目根目录）、并行克隆开关 + 并发数（1–8）、路径预览（前 3 个）、开始克隆 / 取消。
- 加载态：组加载中 / 项目加载中显示文字并禁用相关控件；请求带序号防止过期结果覆盖。
- 校验：未选服务器 / 组 / 仓库、未填目标目录、目录不可写时在对话框内提示，不关闭。
- 无 Token：服务器下拉里没有可选服务器时提示先到设置页配置。

### 6.3 克隆过程与结果

- 点"开始克隆"后对话框关闭；每个仓库启动一个独立的 `Task.Backgroundable`（可单独取消），调度器保证同时运行数不超过配置的并发数。
- 右下角状态栏的后台任务区逐仓库显示进度：任务标题 `克隆 <相对路径>`，进度条由 git `--progress` 输出驱动（Receiving / Resolving / Updating files），点击进度区域可查看全部仓库任务。
- 结束弹出结果对话框：表格 仓库 | 状态 | 说明；状态：成功 / 成功（分支回退）/ 跳过（目录已存在）/ 失败 / 已取消；顶部汇总成功 / 失败 / 跳过数；按钮"打开目标目录"、"关闭"。
- 失败说明取 git stderr 的最后一条有效信息（≤300 字符，Token 脱敏）。

## 7. 功能细节

### 7.1 服务器与组

- 服务器候选 = `knownHosts()` 中有非空 Token 的 host，排序；默认 `lastCloneHost`（若仍存在）否则第一项。
- 组列表：`GET /api/v4/groups?membership=true&order_by=name&sort=asc&per_page=100&page=n`（对应 GitLab `/dashboard/groups`），普通下拉列出，无搜索输入框；只保留最上层组——父组已在列表时子组（如 `CGN/OTMSWEB`）不重复显示，选父组即包含其下全部子组项目。
- 记住上次组：`lastCloneGroupId`；打开时加载组列表后按 id 选中，找不到则不选。
- 选组后加载其项目：`GET /groups/{id}/projects?include_subgroups=true&with_shared=false&per_page=100&page=n`。

### 7.2 项目树

- 由 `path_with_namespace` 相对所选组路径构建树：最后一段为项目，其余为子组路径。
- 归档项目默认隐藏，"显示已归档"开关显示并标注"已归档"。
- 空仓库（`empty_repo=true`）照常显示，标注"空仓库"。
- 默认全不选。可全选本组、按子组全选。已选数量实时更新。

### 7.3 分支

- 选中项目变化时，取第一个勾选项目（按树顺序）的远端分支：`GET /projects/{id}/repository/branches?per_page=100&page=n`（分页，同一次打开对话框内缓存）。
- 可编辑下拉：候选更新时不覆盖用户已输入文本。
- 默认值优先级：上次使用的 `lastCloneBranch`（非空）→ 选中项目共同的 `default_branch`（全都相同才算）→ 空（各仓库默认分支）。
- 分支为空：git clone 不带 `--branch`。
- 指定分支在个别仓库不存在时：去掉 `--branch` 重试一次，成功后状态标"成功（分支回退）"，说明"指定分支 X 不存在，已使用默认分支"。若重试仍失败，标失败。

### 7.4 目标目录与结构

- 目标目录：文本框 + 浏览（目录选择器）；默认当前 IDEA 项目根目录（`project.basePath`，无项目时退回上次使用目录 / 用户主目录）。
- 克隆路径 = `<目标目录>/<相对所选组的路径>`，例如组 `pansofthk/backend` 下的 `pansofthk/backend/订单/api-service` 克隆到 `D:\work\订单\api-service`；不包含所选组自身的名字，子组层级保留。
- 已存在同名目录：跳过，不删除、不覆盖、不进入；状态"跳过（目录已存在）"。
- 父目录不存在时创建。

### 7.5 克隆执行

- 并发数在对话框配置（1–8，1 = 逐个克隆；默认 4），选择会被记住；超出并发上限的仓库排队，等前一个完成后启动。
- 单仓库命令：`git clone --progress [--branch <branch>] <authUrl> <targetDir>`
  - `authUrl = <scheme>://oauth2:<urlencoded token>@<host[:port]>/<path_with_namespace>.git`
  - scheme 采用服务器 API 探测成功的协议（https 优先，失败回退 http）。
  - 环境变量 `GIT_TERMINAL_PROMPT=0`，避免等待输入。
  - 持续消费 stderr（含 --progress 输出），保存最后有效错误行。
- 成功后执行 `git -C <targetDir> remote set-url origin <cleanUrl>`，`cleanUrl` 不含 Token；失败也尽力清理（部分克隆可能已写入 `.git/config`）。
- 取消：停止派发新任务，`destroyForcibly` 正在运行的进程；未开始的标"已取消"。
- 单仓库失败不影响其他仓库。
- git 不存在（IOException）：整批中止并提示"未找到 git 命令"。

### 7.6 持久化

在 `GitLabMrConfigService.State` 新增：`lastCloneHost`、`lastCloneGroupId`、`lastCloneGroupPath`、`lastCloneBranch`、`lastCloneTargetDir`、`lastCloneParallel`、`lastCloneConcurrency`（均有默认值，向后兼容）。不新增设置页。

### 7.7 认证与安全

- Token 来源仅 `GitLabMrConfigService.loadToken(host)`。
- Token 不写入日志、不显示在 UI；错误文本脱敏（出现即替换为 `***`）。
- 克隆完成后 origin URL 必须不含凭据。
- API 401 → 提示 Token 无效并给"打开设置"；克隆 403 → 提示 Token 可能缺少 `api` 权限。

## 8. 代码结构

新增：

- `model/CloneModels.kt`：`GitLabGroupItem`、`RemoteProject`、`CloneStatus`、`CloneOutcome`。
- `api/GitLabGroupApi.kt`：服务器级（host + token），探测 API base；`fetchMyGroups`、`fetchGroupProjects`、`fetchProjectBranches`。
- `api/CloneGateway.kt`：单仓库克隆执行器；ProcessBuilder、进度映射、取消、结果收集；构建 auth / clean URL。
- `ui/CloneReposDialog.kt`：选择对话框（DialogWrapper）。
- `ui/CloneResultDialog.kt`：结果表格。
- `action/CloneProjectsAction.kt`：入口 action、启动器、按并发上限调度每个仓库的后台任务、结果汇总。
- `resources/icons/cloneProjects.svg`：入口图标。

修改：

- `config/GitLabMrConfigService.kt`：新增字段与访问器。
- `ui/GitLabMrToolWindowPanel.kt`：工具栏加"克隆项目"按钮。
- `src/main/resources/META-INF/plugin.xml`：action 注册、change-notes。
- `README.md`：功能与用法。

## 9. 错误处理

- 网络 / 超时：API 调用失败显示可读原因，可重试（重新选组 / 重新打开对话框）。
- Token 无效：401 提示 + 设置入口。
- 组无项目：空状态提示。
- 目标目录冲突：跳过并计入结果。
- 大组：分页加载；克隆并发可配置（1–8）；每个仓库一个后台任务，进度独立显示。
- Windows 长路径：路径超 240 字符时仍尝试，失败时在结果中提示（不改系统设置）。
- 取消：结果对话框展示已完成 / 已取消。

## 10. 验证

- 构建：`D:\Env\jdk\jdk17` 下 `./gradlew buildPlugin`。
- 手工验证（需真实 Token）：
  1. 选组 → 勾选 3 个仓库 → 指定分支 → 克隆到空目录，结构正确。
  2. 全选本组（含子组）。
  3. 指定不存在的分支 → 回退默认分支且结果标注。
  4. 目标目录已存在 → 跳过。
  5. Token 错误 → 提示与设置入口。
  6. 克隆中取消。
  7. 断网 / 单仓库失败 → 其他仓库继续，失败原因可读。
  8. 并发数改为 1 → 串行克隆；右下角每个仓库有独立进度，取消其中一个任务后其余继续。
- 现有 MR 功能回归：创建 MR 对话框、工具窗查询不受影响。

## 11. 风险与待定

- 组列表分页加载（100 条/页，翻页上限 50 页）；组成员关系变化后重新打开对话框即可刷新。
- 大量并发克隆受磁盘 / 网络限制，并发数默认 4、上限 8。
- 归档 / 空仓库的显示策略可在实现时微调。
- 版本号 / change-notes 的具体文案按发布流程补充。
