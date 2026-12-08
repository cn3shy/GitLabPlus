package com.gitlabmr.api

import com.gitlabmr.model.CloneOutcome
import com.gitlabmr.model.CloneStatus
import com.gitlabmr.model.RemoteProject
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import java.io.BufferedReader
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private val LOG = logger<CloneGateway>()

/**
 * 单仓库克隆执行器: 调用系统 git，并把 git 的 --progress 输出映射到 ProgressIndicator。
 *
 * 并发调度由调用方负责 (每个仓库一个后台任务)，本类只执行单个仓库:
 * - 目标目录已存在一律跳过，不删除不覆盖。
 * - 指定分支克隆失败且错误表明"远端分支不存在"时，去掉 --branch 重试一次 (分支回退)。
 * - 克隆结束后把 origin URL 改回不含 Token 的地址；git 命令失败时直接改写
 *   .git/config 兜底，保证 Token 不留在本地配置里。
 * - 取消: 轮询 ProgressIndicator.isCanceled，必要时 destroyForcibly 进程；
 *   本操作中由失败 / 取消产生的半成品目录 (开始前不存在) 会被清掉。
 */
class CloneGateway(
    /** 形如 https://host[:port]，协议与 API 探测结果一致 */
    private val serverBase: String,
    private val token: String,
) {

    data class CloneTask(
        val project: RemoteProject,
        /** 相对所选组的路径 (如 订单/api-service), 决定 <目标目录>/<relativePath> 的落盘位置 */
        val relativePath: String,
        val targetRoot: File,
        val branch: String?,
    )

    /**
     * 克隆单个仓库 (阻塞；由后台任务调用)。
     *
     * indicator 同时用作:
     * - 取消信号 (isCanceled)
     * - 右下角状态栏的进度条 (fraction) 与当前 git 阶段 (text2)
     */
    fun cloneOne(task: CloneTask, indicator: ProgressIndicator): CloneOutcome {
        indicator.isIndeterminate = false
        indicator.fraction = 0.0
        indicator.text = task.relativePath
        indicator.text2 = "准备克隆..."

        val targetDir = targetDir(task)
        if (targetDir.exists()) {
            indicator.fraction = 1.0
            return skippedOutcome(task, targetDir)
        }

        return try {
            targetDir.parentFile?.mkdirs()
            val branch = task.branch?.trim()?.takeIf { it.isNotEmpty() }

            val first = runGitClone(task, targetDir, branch, indicator)
            if (first.cancelled || indicator.isCanceled) {
                resetOriginUrl(task, targetDir)
                cleanupIncomplete(targetDir)
                indicator.fraction = 1.0
                return cancelledOutcome(task, targetDir)
            }
            if (first.success) {
                resetOriginUrl(task, targetDir)
                indicator.fraction = 1.0
                return successOutcome(task, targetDir)
            }

            // 指定分支不存在 → 去掉 --branch 重试一次；其他错误不重试，避免掩盖真实原因
            if (branch != null && looksLikeMissingBranch(first.error)) {
                cleanupIncomplete(targetDir)
                indicator.fraction = 0.0
                indicator.text2 = "指定分支 $branch 不存在，改用默认分支重试..."
                val retry = runGitClone(task, targetDir, null, indicator)
                if (retry.cancelled || indicator.isCanceled) {
                    resetOriginUrl(task, targetDir)
                    cleanupIncomplete(targetDir)
                    indicator.fraction = 1.0
                    return cancelledOutcome(task, targetDir)
                }
                if (retry.success) {
                    resetOriginUrl(task, targetDir)
                    indicator.fraction = 1.0
                    return fallbackOutcome(task, targetDir, "指定分支 $branch 不存在，已使用默认分支")
                }
                cleanupIncomplete(targetDir)
                return failedOutcome(task, sanitize(retry.error ?: first.error ?: "未知错误"), targetDir)
            }

            cleanupIncomplete(targetDir)
            failedOutcome(task, sanitize(first.error ?: "未知错误"), targetDir)
        } catch (e: Exception) {
            cleanupIncomplete(targetDir)
            failedOutcome(task, sanitize(e.message ?: e.javaClass.simpleName), targetDir)
        }
    }

    private fun runGitClone(
        task: CloneTask,
        targetDir: File,
        branch: String?,
        indicator: ProgressIndicator,
    ): Attempt {
        val command = mutableListOf("git", "clone", "--progress")
        if (!branch.isNullOrBlank()) {
            command.add("--branch")
            command.add(branch)
        }
        command.add(authUrl(task.project))
        command.add(targetDir.path)

        val builder = ProcessBuilder(command)
        builder.environment()["GIT_TERMINAL_PROMPT"] = "0"  // 缺凭据时立即失败，不等待输入
        val process = builder.start()

        val errorLines = mutableListOf<String>()
        try {
            val out = Thread {
                drain(process.inputStream.bufferedReader()) { /* 正常输出丢弃 */ }
            }.apply { isDaemon = true }
            val err = Thread {
                drain(process.errorStream.bufferedReader()) { line ->
                    errorLines.add(line)
                    if (errorLines.size > MAX_ERROR_LINES) errorLines.removeAt(0)
                    updateIndicatorProgress(line, indicator)
                }
            }.apply { isDaemon = true }
            out.start()
            err.start()

            var exitCode = -1
            var cancelled = false
            while (true) {
                if (indicator.isCanceled) {
                    cancelled = true
                    try {
                        process.destroyForcibly()
                    } catch (_: Exception) {
                        // 进程已退出
                    }
                    process.waitFor()
                    break
                }
                if (process.waitFor(CANCEL_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    exitCode = process.exitValue()
                    break
                }
            }
            out.join(STREAM_JOIN_MILLIS)
            err.join(STREAM_JOIN_MILLIS)

            if (cancelled) return Attempt(false, "已取消", cancelled = true)
            return if (exitCode == 0) {
                Attempt(true, null)
            } else {
                Attempt(false, lastMeaningfulLine(errorLines))
            }
        } finally {
            if (process.isAlive) {
                try {
                    process.destroyForcibly()
                } catch (_: Exception) {
                    // 进程已退出
                }
            }
        }
    }

    /**
     * 把 git --progress 的一行映射成进度:
     * Receiving objects → 5%..90%, Resolving deltas → 90%..96%, Updating files → 96%..100%。
     */
    private fun updateIndicatorProgress(line: String, indicator: ProgressIndicator) {
        val text = line.trim()
        if (text.isEmpty()) return
        val match = GIT_PROGRESS.find(text) ?: return
        val phase = match.groupValues[1]
        val percent = match.groupValues[2].toIntOrNull() ?: return
        val p = (percent / 100.0).coerceIn(0.0, 1.0)
        val local = when (phase) {
            "Receiving objects" -> 0.05 + 0.85 * p
            "Resolving deltas" -> 0.90 + 0.06 * p
            "Updating files", "Checking out files" -> 0.96 + 0.04 * p
            else -> 0.01 + 0.04 * p
        }
        indicator.fraction = local.coerceIn(0.0, 1.0)
        indicator.text2 = if (text.length > MAX_PROGRESS_TEXT) text.take(MAX_PROGRESS_TEXT) else text
    }

    // ------------------------------------------------------------------ //
    //  工具
    // ------------------------------------------------------------------ //

    private fun targetDir(task: CloneTask): File =
        File(task.targetRoot, task.relativePath.replace('/', File.separatorChar))

    /** 克隆地址: 协议 + oauth2:<urlencoded token> + 项目路径 */
    private fun authUrl(project: RemoteProject): String {
        val scheme = serverBase.substringBefore("://", "https")
        val authority = serverBase.substringAfter("://")
        val encodedToken = URLEncoder.encode(token, Charsets.UTF_8)
        return "$scheme://oauth2:$encodedToken@$authority/${project.pathWithNamespace}.git"
    }

    /** 不含凭据的克隆地址 (写回 origin) */
    private fun cleanUrl(project: RemoteProject): String =
        "$serverBase/${project.pathWithNamespace}.git"

    /**
     * 把 origin 改回不含 Token 的地址。
     *
     * 先走 git 命令；若失败 (如克隆未完成、.git 不完整)，直接把 .git/config 中
     * 带凭据的 URL 文本替换掉，保证 Token 不会留在本地配置里。
     */
    private fun resetOriginUrl(task: CloneTask, targetDir: File) {
        val auth = authUrl(task.project)
        val clean = cleanUrl(task.project)
        try {
            val process = ProcessBuilder(
                "git", "-C", targetDir.path, "remote", "set-url", "origin", clean
            ).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
        } catch (_: Exception) {
            // 兜底见下
        }
        val configFile = File(targetDir, ".git" + File.separator + "config")
        if (!configFile.isFile) return
        try {
            val text = configFile.readText()
            val replaced = text.replace(auth, clean)
            if (replaced != text) configFile.writeText(replaced)
        } catch (e: Exception) {
            LOG.warn("清理 origin 凭据失败: ${e.javaClass.simpleName}")
        }
    }

    /** 清理本次克隆产生的半成品目录 (开始前已确认不存在) */
    private fun cleanupIncomplete(targetDir: File) {
        try {
            if (targetDir.exists()) targetDir.deleteRecursively()
        } catch (e: Exception) {
            LOG.warn("清理半成品目录失败: ${e.javaClass.simpleName}")
        }
    }

    /**
     * 从 stderr 行中取最后一条有效错误；跳过 git --progress 的进度行
     * (Counting / Compressing / Receiving / Resolving / Checking out 等)。
     */
    private fun lastMeaningfulLine(lines: List<String>): String? {
        for (line in lines.asReversed()) {
            val text = line.trim()
            if (text.isEmpty()) continue
            if (PROGRESS_LINE.containsMatchIn(text)) continue
            return text
        }
        return null
    }

    /** 错误文本脱敏 (Token → ***) 并截断，避免把凭据带进界面 / 日志 */
    private fun sanitize(message: String): String {
        var text = message
        if (token.isNotBlank()) {
            text = text.replace(token, "***")
            try {
                text = text.replace(URLEncoder.encode(token, Charsets.UTF_8), "***")
            } catch (_: Exception) {
                // 编码失败时上面的明文替换已生效
            }
        }
        text = text.trim()
        return if (text.length > MAX_ERROR_LENGTH) text.take(MAX_ERROR_LENGTH) + "…" else text
    }

    private fun looksLikeMissingBranch(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        val lower = error.lowercase()
        return (lower.contains("remote branch") && lower.contains("not found")) ||
            lower.contains("couldn't find remote ref") ||
            lower.contains("not found in upstream")
    }

    private fun drain(reader: BufferedReader, onLine: (String) -> Unit) {
        try {
            reader.useLines { lines -> lines.forEach(onLine) }
        } catch (_: Exception) {
            // 进程被强制结束时管道可能提前关闭
        }
    }

    // ------------------------------------------------------------------ //
    //  结果构造
    // ------------------------------------------------------------------ //

    private fun successOutcome(task: CloneTask, targetDir: File): CloneOutcome =
        CloneOutcome(task.project, CloneStatus.SUCCESS, "", targetDir)

    private fun fallbackOutcome(task: CloneTask, targetDir: File, message: String): CloneOutcome =
        CloneOutcome(task.project, CloneStatus.SUCCESS_FALLBACK, message, targetDir)

    private fun skippedOutcome(task: CloneTask, targetDir: File): CloneOutcome =
        CloneOutcome(task.project, CloneStatus.SKIPPED_EXISTS, "目录已存在，已跳过", targetDir)

    private fun failedOutcome(task: CloneTask, message: String, targetDir: File): CloneOutcome =
        CloneOutcome(task.project, CloneStatus.FAILED, message, targetDir)

    private fun cancelledOutcome(task: CloneTask, targetDir: File): CloneOutcome =
        CloneOutcome(task.project, CloneStatus.CANCELLED, "已取消", targetDir)

    private class Attempt(
        val success: Boolean,
        val error: String?,
        val cancelled: Boolean = false,
    )

    companion object {
        /** 并行克隆数上限 (对话框可配置 1–8) */
        const val MAX_CONCURRENCY: Int = 8

        private const val CANCEL_POLL_MILLIS: Long = 200
        private const val STREAM_JOIN_MILLIS: Long = 3_000
        private const val MAX_ERROR_LINES: Int = 200
        private const val MAX_ERROR_LENGTH: Int = 300
        private const val MAX_PROGRESS_TEXT: Int = 140

        private val PROGRESS_LINE = Regex(
            """(?i)^(remote:\s*)?(counting|compressing|receiving|resolving|checking|updating|enumerating)\b"""
        )

        private val GIT_PROGRESS = Regex(
            """(Receiving objects|Resolving deltas|Updating files|Checking out files|Counting objects|Compressing objects|Enumerating objects):\s+(\d+)%"""
        )

        /** 启动一批克隆前统一检查 git 是否可用 (不存在时整批中止) */
        fun ensureGitAvailable() {
            val ok = try {
                val process = ProcessBuilder("git", "--version").redirectErrorStream(true).start()
                process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor() == 0
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                throw IllegalStateException("未找到可用的 git 命令，请确认已安装 Git 并加入 PATH")
            }
        }
    }
}
