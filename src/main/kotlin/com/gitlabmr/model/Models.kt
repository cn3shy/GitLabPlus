package com.gitlabmr.model

/**
 * GitLab 远程仓库信息
 *
 * @param scheme  协议 (https / http)
 * @param host    GitLab 主机地址
 * @param port    端口 (0 表示协议默认端口，如 http://host:9000 中的 9000)
 * @param projectPath 项目路径 (group/subgroup/project)
 */
data class GitLabInfo(
    val scheme: String,
    val host: String,
    val port: Int,
    val projectPath: String,
)

/**
 * 获取 project ID 后解析出的实际连接参数
 *
 * @param apiVersion GitLab API 版本 (v4 / v3)
 * @param usedScheme  实际成功访问的协议
 */
data class ProjectInfo(
    val projectId: Int,
    val apiVersion: String,
    val usedScheme: String,
)

/**
 * GitLab 项目成员
 */
data class Member(
    val id: Int,
    val username: String,
    val name: String,
)

/**
 * MR 提交结果
 */
data class MrResult(
    val success: Boolean,
    val webUrl: String?,
    val errorMessage: String?,
)

/**
 * 用于 UI 与 API 之间传递的 MR 创建参数
 */
data class MrCreateParams(
    val sourceBranch: String,
    val targetBranch: String,
    val title: String,
    val description: String,
    val assigneeUsernames: String,
    val reviewerUsernames: String,
)

/**
 * 批量创建中一行的结果 (Action → 通知 / 错误汇总传递)
 *
 * @param projectKey "$host/$projectPath", 成功后用于保存项目记忆
 * @param success    该行是否创建成功; 失败时 [errorMessage] 有原因
 */
data class MrCreateOutcome(
    val projectPath: String,
    val projectKey: String,
    val sourceBranch: String,
    val targetBranch: String,
    val title: String,
    /** 该行的审核人 username (每行可不同, 空表示未指定) */
    val reviewer: String,
    val success: Boolean,
    val webUrl: String?,
    val errorMessage: String?,
)

/**
 * 主干分支规则：只能作为 MR 的目标分支，不能作为源分支
 */
object TrunkBranches {
    val SET = setOf("develop", "release", "master")

    fun isTrunk(branch: String): Boolean = branch in SET
}

// ---------------------------------------------------------------------- //
//  查看 Merge Request
// ---------------------------------------------------------------------- //

/**
 * 当前登录用户 (GET /user)，Token 身份的展示与归属判断依据
 */
data class CurrentUser(
    val id: Int,
    val username: String,
    val name: String,
)

/**
 * 服务器级 MR 列表条目 (全局 /merge_requests 接口返回的精简模型)
 *
 * @param assigneeNames 指派给的人 (GitLab 允许多人指派，无指派时为空)
 * @param createdByMe  是否命中 "我创建的" (scope=created_by_me)
 * @param assignedToMe 是否命中 "指给我的" (scope=assigned_to_me)
 */
data class MrItem(
    val iid: Int,
    val title: String,
    val state: String,
    val webUrl: String,
    val sourceBranch: String,
    val targetBranch: String,
    val authorName: String,
    val updatedAt: String,
    val assigneeNames: List<String> = emptyList(),
    val createdByMe: Boolean = false,
    val assignedToMe: Boolean = false,
) {
    /**
     * 从 web_url 解析项目路径 (group/subgroup/project)。
     * web_url 形如 https://host/group/sub/project/-/merge_requests/12
     */
    fun projectPath(): String? {
        val idx = webUrl.indexOf("/-/")
        if (idx <= 0) return null
        val before = webUrl.substring(0, idx)
        val schemeIdx = before.indexOf("://")
        val authorityAndPath = if (schemeIdx >= 0) before.substring(schemeIdx + 3) else before
        val firstSlash = authorityAndPath.indexOf('/')
        return if (firstSlash > 0) authorityAndPath.substring(firstSlash + 1) else null
    }

    /** 顶层 Group 名 (项目路径第一段)，分组展示用 */
    fun groupName(): String = projectPath()?.substringBefore('/') ?: "其他"

    /** 更新时间的展示文本，如 "2024-05-01 12:34" */
    fun updatedAtText(): String = updatedAt.take(16).replace('T', ' ')

    /** 命中的查询范围标签 */
    fun scopeTags(): String = buildList {
        if (createdByMe) add("我创建")
        if (assignedToMe) add("指给我")
    }.joinToString(" / ")
}

/**
 * MR 评论 (notes 接口返回的一条非系统评论)
 *
 * @param id             评论 id (全局递增,用于判断"是否有新评论")
 * @param authorUsername 评论人 username (用于过滤自己发的评论)
 * @param authorName     评论人展示名 (优先 name, 退回 username)
 * @param body           评论正文
 * @param createdAt      创建时间
 */
data class MrNote(
    val id: Long,
    val authorUsername: String,
    val authorName: String,
    val body: String,
    val createdAt: String,
)

/**
 * "查看 Merge Request" 的范围过滤选项 (传给全局 /merge_requests 接口的 scope)
 */
object MrScopes {
    /** 全部 = 我创建的 + 指给我的 (两次查询合并) */
    const val ALL = "all"
    const val CREATED_BY_ME = "created_by_me"
    const val ASSIGNED_TO_ME = "assigned_to_me"
}

/**
 * "查看 Merge Request" 查询结果 (Action 与列表对话框之间传递)
 */
data class MrListResult(
    val user: CurrentUser?,
    val items: List<MrItem>,
    val error: String?,
    val tokenProblem: Boolean,
    /** 结果被截断 (已合并状态仅查询前 100 条) */
    val truncated: Boolean = false,
)
