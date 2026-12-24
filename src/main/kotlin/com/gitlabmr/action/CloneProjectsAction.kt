package com.gitlabmr.action

import com.gitlabmr.api.CloneGateway
import com.gitlabmr.config.AccessTokenConfigurable
import com.gitlabmr.config.GitLabMrConfigService
import com.gitlabmr.model.CloneOutcome
import com.gitlabmr.model.CloneStatus
import com.gitlabmr.ui.CloneReposDialog
import com.gitlabmr.ui.CloneResultDialog
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import java.io.File

/**
 * 入口 Action: Git 菜单 / 右键 Git 子菜单 → "克隆 GitLab 项目"
 *
 * 与工具窗顶部的"克隆项目"按钮共用 [CloneProjectsLauncher]。
 */
class CloneProjectsAction : AnAction(
    "克隆 GitLab 项目",
    "从 GitLab 组批量克隆项目到本地",
    null,
) {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        CloneProjectsLauncher.open(project)
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }
}

/**
 * 克隆流程启动器: 打开选择对话框 → 按并发上限逐个 / 并行克隆 → 结果汇总。
 *
 * 每个仓库是一个独立的 Task.Backgroundable，因此 IDEA 右下角状态栏里
 * 每个仓库都有自己的进度条 (显示在后台任务区，点击可查看全部)。
 */
object CloneProjectsLauncher {

    fun open(project: Project) {
        val config = GitLabMrConfigService.getInstance()
        val hosts = config.knownHosts()
            .filter { !config.loadToken(it).isNullOrBlank() }
            .sorted()
        if (hosts.isEmpty()) {
            val notification = Notification(
                "GitLab MR",
                "GitLabPlus",
                "尚未配置任何 GitLab 服务器的 Access Token，无法克隆项目。",
                NotificationType.WARNING,
            )
            notification.addAction(object : AnAction("打开设置...") {
                override fun actionPerformed(e: AnActionEvent) {
                    ShowSettingsUtil.getInstance()
                        .showSettingsDialog(project, AccessTokenConfigurable::class.java)
                }
            })
            Notifications.Bus.notify(notification, project)
            return
        }

        val dialog = CloneReposDialog(project, hosts)
        if (!dialog.showAndGet()) return
        val selection = dialog.result() ?: return
        val token = config.loadToken(selection.host) ?: return

        config.saveClonePrefs(
            host = selection.host,
            groupId = selection.group.id,
            groupPath = selection.group.fullPath,
            branch = selection.branch.orEmpty(),
            targetDir = selection.targetRoot.path,
            keepStructure = selection.keepStructure,
            parallel = selection.parallel,
            concurrency = selection.concurrency,
        )

        try {
            CloneGateway.ensureGitAvailable()
        } catch (e: Exception) {
            Messages.showErrorDialog(project, e.message ?: "未找到可用的 git 命令", "GitLabPlus")
            return
        }

        val gateway = CloneGateway(selection.serverBase, token)
        val tasks = selection.projects.map { remoteProject ->
            CloneGateway.CloneTask(
                project = remoteProject,
                // 勾选: 不含所选组名, 只保留子组层级 (如 订单/api-service);
                // 不勾选: 所有仓库直接放在目标目录下 (如 api-service)
                relativePath = if (selection.keepStructure) {
                    remoteProject.relativePath(selection.group.fullPath)
                } else {
                    remoteProject.pathWithNamespace.substringAfterLast('/')
                },
                targetRoot = selection.targetRoot,
                branch = selection.branch,
            )
        }
        val concurrency = if (selection.parallel) {
            selection.concurrency.coerceIn(1, CloneGateway.MAX_CONCURRENCY)
        } else {
            1
        }
        BatchCloneRunner(project, gateway, tasks, selection.targetRoot, concurrency).start()
    }
}

/**
 * 批量克隆调度器: 同时最多 [concurrency] 个任务，每完成一个再启动下一个。
 *
 * 状态只在 EDT 上修改 (start / onFinished)；outcomes 由后台线程写入, 用锁保护。
 */
private class BatchCloneRunner(
    private val project: Project,
    private val gateway: CloneGateway,
    tasks: List<CloneGateway.CloneTask>,
    private val targetRoot: File,
    private val concurrency: Int,
) {

    private class IndexedTask(val index: Int, val task: CloneGateway.CloneTask)

    private val pending = ArrayDeque(tasks.mapIndexed { index, task -> IndexedTask(index, task) })
    private val outcomes = arrayOfNulls<CloneOutcome>(tasks.size)
    private val outcomesLock = Any()
    private var active = 0

    fun start() = pump()

    /** 在并发上限内尽量多启动任务 (EDT) */
    private fun pump() {
        while (active < concurrency && pending.isNotEmpty()) {
            active++
            launch(pending.removeFirst())
        }
    }

    private fun launch(item: IndexedTask) {
        val title = "克隆 ${item.task.relativePath}"
        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, title, true) {
                override fun run(indicator: ProgressIndicator) {
                    val outcome = try {
                        gateway.cloneOne(item.task, indicator)
                    } catch (e: Exception) {
                        CloneOutcome(
                            item.task.project,
                            CloneStatus.FAILED,
                            e.message ?: e.javaClass.simpleName,
                            File(targetRoot, item.task.relativePath),
                        )
                    }
                    synchronized(outcomesLock) { outcomes[item.index] = outcome }
                }

                override fun onFinished() {
                    active--
                    if (project.isDisposed) return
                    if (pending.isEmpty() && active == 0) {
                        val result = synchronized(outcomesLock) { outcomes.filterNotNull() }
                        if (result.isNotEmpty()) {
                            CloneResultDialog(project, result, targetRoot).show()
                        }
                    } else {
                        pump()
                    }
                }
            }
        )
    }
}
