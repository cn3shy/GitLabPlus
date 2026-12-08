package com.gitlabmr.api

import com.gitlabmr.model.GitLabGroupItem
import com.gitlabmr.model.RemoteProject
import com.gitlabmr.util.HttpUtils
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger

private val LOG = logger<GitLabGroupApi>()

/**
 * GitLab 服务器级 API: 组搜索 / 组内项目 / 项目分支。
 *
 * 与 [GitLabServerApi] 相同,协议在首次调用时探测 (https 优先,失败回退 http),
 * 认证用 Personal Access Token;仅支持 v4 API。
 * 组 / 项目 / 分支的查询与克隆目标 URL 使用同一台服务器与同一套探测结果。
 */
class GitLabGroupApi(
    private val host: String,
    private val token: String,
) {

    /** 探测成功后的 API 基础地址, 如 https://git.example.com/api/v4 */
    private var apiBase: String? = null

    /**
     * 探测可用协议并校验 Token;结果缓存,后续调用零网络开销。
     *
     * @throws TokenInvalidException Token 无效
     * @throws ApiException 无法连接 (网络错误 / 非 v4 服务)
     */
    fun resolveBase(): String {
        apiBase?.let { return it }

        val errors = mutableListOf<String>()
        for (scheme in listOf("https", "http")) {
            val base = "$scheme://$host/api/v4"
            try {
                val (code, body) = HttpUtils.get("$base/user", headers())
                when {
                    code == 200 -> {
                        apiBase = base
                        return base
                    }
                    code == 401 -> throw TokenInvalidException("Token 无效或已过期")
                    else -> errors.add("$scheme HTTP $code")
                }
            } catch (e: TokenInvalidException) {
                throw e
            } catch (e: Exception) {
                LOG.warn("连接 GitLab [${base}] 失败: ${e.javaClass.simpleName}: ${e.message}")
                errors.add("$scheme ${e.javaClass.simpleName}")
            }
        }
        throw ApiException(
            "无法连接 GitLab 服务器 \"${host}\" (${errors.joinToString("; ")})，" +
                "请检查地址、网络或 GitLab 版本 (仅支持 v4 API)。"
        )
    }

    /** 克隆用的服务器根地址 (不含 /api/v4), 协议与 API 探测结果一致 */
    fun serverBase(): String = resolveBase().removeSuffix("/api/v4")

    /**
     * 当前用户所在的组列表 (对应 GitLab 侧栏 Groups, 即 /dashboard/groups 页)
     *
     * @param maxPages 翻页上限 (默认 50 页 = 最多 5000 条)
     */
    fun fetchMyGroups(maxPages: Int = 50): List<GitLabGroupItem> {
        val url = "${resolveBase()}/groups"
        return fetchPaged(
            url,
            mapOf("membership" to "true", "order_by" to "name", "sort" to "asc"),
            maxPages,
        ) { obj -> parseGroup(obj) }
    }

    /** 组内全部项目 (含子组, 不含共享项目) */
    fun fetchGroupProjects(groupId: Int): List<RemoteProject> {
        val url = "${resolveBase()}/groups/$groupId/projects"
        return fetchPaged(
            url,
            mapOf(
                "include_subgroups" to "true",
                "with_shared" to "false",
                "order_by" to "path",
                "sort" to "asc",
            ),
        ) { obj -> parseProject(obj) }
    }

    /** 项目的远端分支名列表 (分页) */
    fun fetchProjectBranches(projectId: Int): List<String> {
        val url = "${resolveBase()}/projects/$projectId/repository/branches"
        return fetchPaged(url, emptyMap()) { obj ->
            obj.get("name")?.asString?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    // ------------------------------------------------------------------ //
    //  内部
    // ------------------------------------------------------------------ //

    private fun headers(): Map<String, String> = mapOf(
        "PRIVATE-TOKEN" to token,
        "Authorization" to "Bearer $token",
    )

    /** 分页拉取 (per_page=100, 不足一页即结束;maxPages 上限防死循环) */
    private fun <T> fetchPaged(
        url: String,
        params: Map<String, String>,
        maxPages: Int = 100,
        parse: (JsonObject) -> T?,
    ): List<T> {
        val result = mutableListOf<T>()
        var page = 1
        while (page <= maxPages) {
            val query = params + mapOf("per_page" to "100", "page" to page.toString())
            val (code, body) = HttpUtils.get(url, headers(), query)
            when {
                code == 401 -> throw TokenInvalidException("Token 无效或已过期")
                code != 200 -> throw ApiException("请求失败: HTTP $code")
            }
            val arr = JsonParser.parseString(body).asJsonArray
            for (elem in arr) {
                parse(elem.asJsonObject)?.let { result.add(it) }
            }
            if (arr.size() < 100) break  // 不足一页，说明已是最后一页
            page++
        }
        return result.distinct()
    }

    private fun parseGroup(obj: JsonObject): GitLabGroupItem? {
        val id = obj.get("id")?.asInt ?: return null
        val fullPath = obj.get("full_path")?.asString?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return GitLabGroupItem(
            id = id,
            fullPath = fullPath,
            name = obj.get("name")?.asString?.trim().orEmpty(),
        )
    }

    private fun parseProject(obj: JsonObject): RemoteProject? {
        val id = obj.get("id")?.asInt ?: return null
        val pathWithNamespace = obj.get("path_with_namespace")?.asString?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        return RemoteProject(
            id = id,
            name = obj.get("name")?.asString?.trim().orEmpty(),
            pathWithNamespace = pathWithNamespace,
            defaultBranch = obj.get("default_branch")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty(),
            archived = obj.get("archived")?.asBoolean ?: false,
            emptyRepo = obj.get("empty_repo")?.asBoolean ?: false,
        )
    }
}
