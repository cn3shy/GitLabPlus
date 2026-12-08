package com.gitlabmr.model

import java.io.File

/**
 * 组搜索结果条目 (服务器级 group API)
 *
 * [fullPath] 是 GitLab 的 full_path，如 pansofthk/backend/订单；
 * 下拉展示与相对路径计算都以它为准。
 */
data class GitLabGroupItem(
    val id: Int,
    val fullPath: String,
    val name: String,
) {
    override fun toString(): String = fullPath
}

/**
 * 组内项目 (GET /groups/:id/projects 的精简模型)
 *
 * @param defaultBranch 空仓库 / 从未推送时为空串
 */
data class RemoteProject(
    val id: Int,
    val name: String,
    val pathWithNamespace: String,
    val defaultBranch: String,
    val archived: Boolean,
    val emptyRepo: Boolean,
) {
    /**
     * 相对所选组路径的层级: group/sub/project → sub/project。
     * 理论上 include_subgroups 返回的项目都在组下，防御性兜底为完整路径。
     */
    fun relativePath(groupPath: String): String = when {
        pathWithNamespace == groupPath -> name
        pathWithNamespace.startsWith("$groupPath/") -> pathWithNamespace.substring(groupPath.length + 1)
        else -> pathWithNamespace
    }
}

/** 单个仓库的克隆结果状态 */
enum class CloneStatus(val label: String) {
    SUCCESS("成功"),
    SUCCESS_FALLBACK("成功（分支回退）"),
    SKIPPED_EXISTS("跳过（目录已存在）"),
    FAILED("失败"),
    CANCELLED("已取消"),
}

/** 单个仓库的克隆结果 (结果对话框展示) */
data class CloneOutcome(
    val project: RemoteProject,
    val status: CloneStatus,
    val message: String,
    val targetDir: File,
)
