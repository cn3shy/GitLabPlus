package com.gitlabmr.notify

import com.gitlabmr.api.ApiException
import com.gitlabmr.api.GitLabServerApi
import com.gitlabmr.api.TokenInvalidException
import com.gitlabmr.config.GitLabMrConfigService
import com.gitlabmr.model.MrItem
import com.gitlabmr.model.MrNote
import com.gitlabmr.model.MrScopes
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 一个"有新评论"的 MR: MR 本身 + 本次新的他人评论 (已提醒过的 id 之后的评论)
 */
data class CommentedMr(
    val mr: MrItem,
    val notes: List<MrNote>,
) {
    /** 本次新评论里最大的一条 id,用于记录已提醒位置 */
    val maxNoteId: Long get() = notes.maxOfOrNull { it.id } ?: 0L
}

/**
 * 一次评论检查的结果 (设置页"立即检查"展示用)
 *
 * @param host  实际查询的服务器 (未选择服务器时为 null)
 * @param total 服务器上"我提交的、状态为已打开"的 MR 总数
 * @param fresh 本次需要提醒的 (有新评论的 MR)
 * @param error 失败原因 (未选择服务器 / Token / 网络等),成功时为 null
 */
data class CommentNotifyCheckResult(
    val host: String?,
    val total: Int,
    val fresh: List<CommentedMr>,
    val error: String?,
)

/**
 * 评论提醒服务 (APP 级,整个 IDE 只跑一个)
 *
 * 每 [GitLabMrConfigService.commentNotifyIntervalMinutes] 分钟检查一次"我提交的 Merge Request":
 * 查询上次"查看 MR"用的那台服务器 (scope=created_by_me, state=opened),
 * 逐个 MR 拉取评论 (notes),过滤掉系统消息和自己发的评论,
 * 与本地已提醒的最大评论 id 比对,有新的他人评论就弹通知。
 *
 * 默认关闭 ([GitLabMrConfigService.isCommentNotifyEnabled]);开关与间隔在
 * Settings → Other Settings → GitLabPlus → 评论提醒 中配置。
 */
@Service(Service.Level.APP)
class MrCommentNotifyService : Disposable {

    private var future: ScheduledFuture<*>? = null

    /**
     * 启动轮询 (幂等)。首次检查延迟 [FIRST_CHECK_DELAY_SECONDS] 秒,避开 IDE 启动高峰;
     * 间隔在调度时确定,改间隔后需要 [restart] 才会生效。
     */
    fun start() {
        if (future?.isCancelled == false) return
        val intervalMinutes = GitLabMrConfigService.getInstance().commentNotifyIntervalMinutes()
        future = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
            { runCheck() },
            FIRST_CHECK_DELAY_SECONDS,
            intervalMinutes.toLong() * 60,
            TimeUnit.SECONDS,
        )
        LOG.info("评论提醒已调度:每 $intervalMinutes 分钟检查一次\"我提交的 MR\"评论(开关:${GitLabMrConfigService.getInstance().isCommentNotifyEnabled()})")
    }

    /** 设置页改间隔 / 开关后调用:按新配置重新调度 */
    fun restart() {
        stop()
        start()
    }

    fun stop() {
        future?.cancel(false)
        future = null
    }

    override fun dispose() {
        stop()
    }

    /** 定时轮询入口:开关关闭时直接跳过 (不改动调度,开关随时可切换) */
    private fun runCheck() {
        try {
            if (!GitLabMrConfigService.getInstance().isCommentNotifyEnabled()) return
            checkOnce(notify = true)
        } catch (t: Throwable) {
            LOG.warn("定时检查\"我提交的 MR\"评论失败: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /**
     * 检查一次 (查询 + 必要时弹通知 + 记录已提醒)
     *
     * 任何网络 / Token 问题都收敛成 [CommentNotifyCheckResult.error],不向外抛异常,
     * 方便设置页"立即检查"直接展示结果。
     *
     * @param notify 是否真的弹通知 (设置页手动检查时也弹,保证"所见即所得")
     */
    fun checkOnce(notify: Boolean = true): CommentNotifyCheckResult {
        val config = GitLabMrConfigService.getInstance()
        val host = config.loadLastViewHost().trim()
        if (host.isEmpty()) {
            return CommentNotifyCheckResult(null, 0, emptyList(), "尚未选择服务器:请先在 GitLabPlus 工具窗口查询一次")
        }
        val token = config.loadToken(host)
        if (token.isNullOrBlank()) {
            return CommentNotifyCheckResult(host, 0, emptyList(), "尚未配置 \"${host}\" 的 Token")
        }

        return try {
            val api = GitLabServerApi(host, token)
            val me = api.resolveCurrentUser()
            val mrs = api.fetchMergeRequests(MrScopes.CREATED_BY_ME, "opened")
            val fresh = mutableListOf<CommentedMr>()
            for (mr in mrs) {
                val projectPath = mr.projectPath() ?: continue
                val notes = try {
                    api.fetchMergeRequestNotes(projectPath, mr.iid)
                } catch (e: TokenInvalidException) {
                    throw e
                } catch (e: Exception) {
                    // 单个 MR 拉评论失败不影响其他 MR,记日志后跳过
                    LOG.warn("查询 MR !${mr.iid} 评论失败: ${e.javaClass.simpleName}: ${e.message}")
                    continue
                }
                // 只算别人的评论 (系统消息已在解析时过滤)
                val others = notes.filter { it.authorUsername.isNotEmpty() && it.authorUsername != me.username }
                if (others.isEmpty()) continue
                val lastId = config.lastNotifiedCommentId(mr.webUrl) ?: 0L
                val newOnes = others.filter { it.id > lastId }
                if (newOnes.isNotEmpty()) fresh.add(CommentedMr(mr, newOnes))
            }
            if (fresh.isNotEmpty()) {
                // 一条通知通道都没勾时提醒并没有发出去,这时不能记为"已提醒" ——
                // 否则用户之后打开通道,这几条评论就永远不会再被提醒了
                val delivered = !notify || MrNotifications.notifyCommentedMrs(host, fresh)
                if (delivered) {
                    for (item in fresh) config.markCommentNotified(item.mr.webUrl, item.maxNoteId)
                }
            }
            CommentNotifyCheckResult(host, mrs.size, fresh, null)
        } catch (e: TokenInvalidException) {
            CommentNotifyCheckResult(host, 0, emptyList(), "Token 无效或已过期,请在 Access Token 页更新")
        } catch (e: ApiException) {
            CommentNotifyCheckResult(host, 0, emptyList(), e.message ?: "查询失败")
        } catch (e: Exception) {
            LOG.warn("检查\"我提交的 MR\"评论失败", e)
            CommentNotifyCheckResult(host, 0, emptyList(), "查询失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    companion object {
        /** 启动后首次检查延迟 (秒) */
        private const val FIRST_CHECK_DELAY_SECONDS = 30L

        private val LOG = logger<MrCommentNotifyService>()

        fun getInstance(): MrCommentNotifyService =
            ApplicationManager.getApplication().getService(MrCommentNotifyService::class.java)
    }
}
