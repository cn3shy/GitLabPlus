package com.gitlabmr.ui

import com.gitlabmr.api.ApiException
import com.gitlabmr.api.GitLabGroupApi
import com.gitlabmr.api.TokenInvalidException
import com.gitlabmr.config.GitLabMrConfigService
import com.gitlabmr.model.GitLabGroupItem
import com.gitlabmr.model.RemoteProject
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.CheckboxTree
import com.intellij.ui.CheckboxTreeBase
import com.intellij.ui.CheckboxTreeListener
import com.intellij.ui.CheckedTreeNode
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.io.File
import javax.swing.Box
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.SpinnerNumberModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/** 项目树中的子组节点 (userObject) */
private data class SubGroupNode(val path: String, val name: String)

/**
 * 克隆对话框最终提交的选择 (只有点了"开始克隆"且校验通过才非空)
 */
data class CloneDialogResult(
    val host: String,
    val serverBase: String,
    val group: GitLabGroupItem,
    val projects: List<RemoteProject>,
    val branch: String?,
    val targetRoot: File,
    /** 是否保持 GitLab 组层级 (false = 所有仓库直接放在目标目录下) */
    val keepStructure: Boolean,
    /** 是否并行克隆 */
    val parallel: Boolean,
    /** 并行数 (1–8;parallel=false 时实际按 1 执行) */
    val concurrency: Int,
)

/**
 * "从 GitLab 克隆项目" 选择对话框。
 *
 * 流程: 选服务器 → 选组 (下拉列出 /dashboard/groups 中的组) → 勾选组内项目 (含子组, 可全选)
 * → 选分支 / 目标目录 → 开始克隆。
 *
 * 克隆路径默认 = <目标目录>/<仓库路径名> (所有仓库平铺);
 * 勾选"保持目录结构一致"时 = <目标目录>/<相对所选组的路径> (不包含所选组自身的名字, 子组层级保留)。
 * 目标目录默认当前 IDEA 项目根目录, 之后记住上次使用的目录。
 *
 * 所有 API 调用在后台线程执行, 回写界面时带请求序号, 防止旧请求覆盖新结果;
 * 对话框是模态的, 回写 UI 使用 ModalityState.any(), 否则回调会被推迟到对话框关闭之后。
 */
class CloneReposDialog(
    private val project: Project,
    private val hosts: List<String>,
) : DialogWrapper(project, true) {

    private val config get() = GitLabMrConfigService.getInstance()

    private var api: GitLabGroupApi? = null
    private var currentHost: String? = null
    private var currentToken: String? = null
    private var selectedGroup: GitLabGroupItem? = null
    private var groupProjects: List<RemoteProject> = emptyList()
    private var preferredBranch: String = ""

    private var treeRoot = CheckedTreeNode("")
    private var buildingTree = false
    private var disposed = false

    private var groupsSeq = 0
    private var projectsSeq = 0
    private var branchesSeq = 0
    private var branchSourceId = -1
    private val branchCache = HashMap<Int, List<String>>()

    /** 程序化重装组下拉时屏蔽 ActionEvent,避免把"装数据"当成"用户选组" */
    private var populatingGroups = false
    private var updatingBranch = false
    private var branchUserEdited = false

    // ------------------------------------------------------------------ //
    //  控件
    // ------------------------------------------------------------------ //

    private val comboHost = JComboBox<String>()

    /** 组下拉: 直接列出当前用户所在的组 (GitLab /dashboard/groups), 无搜索输入框 */
    private val comboGroup = JComboBox<GitLabGroupItem>()

    private val btnSelectAll = JButton("全选本组")
    private val btnSelectNone = JButton("全不选")
    private val chkShowArchived = JBCheckBox("显示已归档")
    private val lblSelected = JBLabel("已选 0 个")

    private val lblStatus = JBLabel(" ")
    private val lblPreview = JBLabel(" ")

    private val comboBranch = JComboBox<String>().apply { isEditable = true }
    private val fieldTarget = JBTextField()
    private val btnBrowse = JButton("浏览...")
    private val chkKeepStructure = JBCheckBox("保持目录结构一致")
    private val chkParallel = JBCheckBox("并行克隆")
    private val spinnerConcurrency = JSpinner(SpinnerNumberModel(4, 1, 8, 1))

    // ------------------------------------------------------------------ //
    //  项目复选树
    // ------------------------------------------------------------------ //

    private val treeRenderer = object : CheckboxTree.CheckboxTreeCellRenderer() {
        override fun customizeRenderer(
            tree: JTree,
            value: Any,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean,
        ) {
            val node = value as? CheckedTreeNode ?: return
            val renderer = textRenderer
            when (val obj = node.userObject) {
                is RemoteProject -> {
                    renderer.append(obj.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    val hints = buildList {
                        if (obj.defaultBranch.isNotBlank()) add("默认 ${obj.defaultBranch}")
                        if (obj.emptyRepo) add("空仓库")
                        if (obj.archived) add("已归档")
                    }
                    if (hints.isNotEmpty()) {
                        renderer.append("  " + hints.joinToString(" · "), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                }
                is SubGroupNode -> {
                    renderer.append(obj.name, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                    renderer.append(" (${countProjects(node)})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is String -> renderer.append(obj, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            }
        }
    }

    /** 三态勾选 + 父子联动: 勾子组 = 全选其下项目, 勾选状态向上汇总 */
    private val projectTree = CheckboxTree(
        treeRenderer,
        CheckedTreeNode(""),
        CheckboxTreeBase.CheckPolicy(true, true, true, true, true),
    ).apply {
        isRootVisible = true
        showsRootHandles = true
    }

    init {
        title = "从 GitLab 克隆项目"
        setOKButtonText("开始克隆")
        init()
        setupInitialState()
    }

    // ------------------------------------------------------------------ //
    //  UI 构建
    // ------------------------------------------------------------------ //

    override fun createCenterPanel(): JComponent {
        val panel = JPanel(BorderLayout(JBUI.scale(8), JBUI.scale(8)))
        panel.border = JBUI.Borders.empty(12)
        panel.add(buildTopPanel(), BorderLayout.NORTH)
        panel.add(buildTreePanel(), BorderLayout.CENTER)
        panel.add(buildSidePanel(), BorderLayout.EAST)
        panel.add(buildBottomPanel(), BorderLayout.SOUTH)
        panel.preferredSize = Dimension(JBUI.scale(1080), JBUI.scale(600))
        return panel
    }

    /** 顶部: 服务器 + 组 (直接列出所在组) */
    private fun buildTopPanel(): JComponent {
        val panel = JPanel(GridBagLayout())
        comboHost.toolTipText = "已配置 Token 的 GitLab 服务器"
        comboGroup.toolTipText = "你在该服务器上所在的组 (对应 GitLab 的 Groups 列表)"
        comboGroup.preferredSize = Dimension(JBUI.scale(460), comboGroup.preferredSize.height)

        val gbc = GridBagConstraints().apply {
            fill = GridBagConstraints.HORIZONTAL
            insets = Insets(2, JBUI.scale(4), 2, JBUI.scale(4))
            gridy = 0
        }
        gbc.gridx = 0; gbc.weightx = 0.0; panel.add(JLabel("服务器:"), gbc)
        gbc.gridx = 1; gbc.weightx = 0.3; panel.add(comboHost, gbc)
        gbc.gridx = 2; gbc.weightx = 0.0; panel.add(JLabel("组:"), gbc)
        gbc.gridx = 3; gbc.weightx = 0.7; panel.add(comboGroup, gbc)
        return panel
    }

    /** 中部: 工具栏 (全选 / 全不选 / 显示归档 / 已选数量) + 项目树 */
    private fun buildTreePanel(): JComponent {
        val panel = JPanel(BorderLayout(0, JBUI.scale(4)))
        val bar = JPanel(BorderLayout())
        val left = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)).apply {
            btnSelectAll.toolTipText = "勾选当前组 (含子组) 下所有可见项目"
            btnSelectNone.toolTipText = "取消所有勾选"
            add(btnSelectAll)
            add(btnSelectNone)
            add(chkShowArchived)
        }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0)).apply { add(lblSelected) }
        bar.add(left, BorderLayout.WEST)
        bar.add(right, BorderLayout.EAST)
        projectTree.toolTipText = "点击行勾选 / 取消; 勾选子组 = 勾选其下全部项目"
        panel.add(bar, BorderLayout.NORTH)
        panel.add(JBScrollPane(projectTree), BorderLayout.CENTER)
        return panel
    }

    /** 右侧: 分支 + 目标目录 */
    private fun buildSidePanel(): JComponent {
        val panel = JPanel(GridBagLayout())
        panel.preferredSize = Dimension(JBUI.scale(300), 0)
        panel.border = JBUI.Borders.emptyLeft(JBUI.scale(8))

        val gbc = GridBagConstraints().apply {
            fill = GridBagConstraints.HORIZONTAL
            insets = Insets(2, 2, 2, 2)
            gridx = 0
            weightx = 1.0
        }
        gbc.gridy = 0; panel.add(JBLabel("分支:"), gbc)
        gbc.gridy = 1; panel.add(comboBranch, gbc)
        gbc.gridy = 2
        panel.add(
            JBLabel("<html><small>留空 = 各仓库默认分支;指定分支不存在时自动回退并标注</small></html>")
                .apply { foreground = JBColor.GRAY },
            gbc,
        )
        gbc.gridy = 3; panel.add(Box.createVerticalStrut(JBUI.scale(8)), gbc)
        gbc.gridy = 4; panel.add(JBLabel("目标目录:"), gbc)
        gbc.gridy = 5
        val dirRow = JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
            add(fieldTarget, BorderLayout.CENTER)
            add(btnBrowse, BorderLayout.EAST)
        }
        panel.add(dirRow, gbc)
        gbc.gridy = 6
        chkKeepStructure.toolTipText = "勾选: 按组层级落盘 (如 子组/仓库); 取消: 所有仓库直接放在目标目录下 (如 仓库)"
        panel.add(chkKeepStructure, gbc)
        gbc.gridy = 7
        chkParallel.toolTipText = "勾选后最多同时克隆若干个仓库;取消勾选则逐个克隆"
        spinnerConcurrency.toolTipText = "同时克隆的仓库数 (1–8, 1 = 逐个)"
        val parallelRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)).apply {
            add(chkParallel)
            add(spinnerConcurrency)
            add(JLabel("个同时"))
        }
        panel.add(parallelRow, gbc)
        // 底部占位, 让控件贴顶
        panel.add(JPanel(), GridBagConstraints().apply {
            gridx = 0
            gridy = 8
            weighty = 1.0
            fill = GridBagConstraints.BOTH
        })
        return panel
    }

    /** 底部: 状态 / 错误 + 路径预览 */
    private fun buildBottomPanel(): JComponent {
        val panel = JPanel(BorderLayout(0, JBUI.scale(2)))
        panel.add(lblStatus, BorderLayout.NORTH)
        panel.add(lblPreview, BorderLayout.SOUTH)
        return panel
    }

    override fun getPreferredFocusedComponent(): JComponent = comboGroup

    // ------------------------------------------------------------------ //
    //  初始化
    // ------------------------------------------------------------------ //

    private fun setupInitialState() {
        comboHost.model = DefaultComboBoxModel(hosts.toTypedArray())
        // 目标目录默认当前 IDEA 项目根目录 (无项目时退回上次目录 / 用户主目录)
        fieldTarget.text = project.basePath
            ?: config.loadLastCloneTargetDir().takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        preferredBranch = config.loadLastCloneBranch()
        setBranchText(preferredBranch)
        chkKeepStructure.isSelected = config.loadLastCloneKeepStructure()
        chkParallel.isSelected = config.loadLastCloneParallel()
        spinnerConcurrency.value = config.loadLastCloneConcurrency().coerceIn(1, 8)
        spinnerConcurrency.isEnabled = chkParallel.isSelected
        updatePreview()

        comboHost.addActionListener { onHostChanged() }

        comboGroup.addActionListener {
            if (populatingGroups) return@addActionListener
            val group = comboGroup.selectedItem as? GitLabGroupItem ?: return@addActionListener
            if (group.id == selectedGroup?.id) return@addActionListener
            selectedGroup = group
            loadProjects(group)
        }

        btnSelectAll.addActionListener {
            projectTree.setNodeState(treeRoot, true)
            updateSelectionState()
        }
        btnSelectNone.addActionListener {
            projectTree.setNodeState(treeRoot, false)
            updateSelectionState()
        }
        chkShowArchived.addActionListener { rebuildTree(checkedProjectIds()) }
        chkKeepStructure.addActionListener { updatePreview() }
        chkParallel.addActionListener {
            spinnerConcurrency.isEnabled = chkParallel.isSelected
        }

        (comboBranch.editor.editorComponent as JTextField).document.addDocumentListener(
            object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent) = markBranchEdited()
                override fun removeUpdate(e: DocumentEvent) = markBranchEdited()
                override fun changedUpdate(e: DocumentEvent) = markBranchEdited()
            }
        )

        fieldTarget.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = updatePreview()
            override fun removeUpdate(e: DocumentEvent) = updatePreview()
            override fun changedUpdate(e: DocumentEvent) = updatePreview()
        })

        btnBrowse.addActionListener {
            val initial = try {
                LocalFileSystem.getInstance().findFileByIoFile(File(fieldTarget.text.trim()))
            } catch (e: Exception) {
                null
            }
            val chosen = FileChooser.chooseFile(
                FileChooserDescriptorFactory.createSingleFolderDescriptor(), project, initial
            )
            if (chosen != null) fieldTarget.text = chosen.path
        }

        projectTree.addCheckboxTreeListener(object : CheckboxTreeListener {
            override fun nodeStateChanged(node: CheckedTreeNode) {
                if (buildingTree) return
                updateSelectionState()
            }
        })

        val defaultHost = config.loadLastCloneHost().takeIf { it in hosts } ?: hosts.firstOrNull()
        if (defaultHost != null) {
            comboHost.selectedItem = defaultHost
            onHostChanged()
        } else {
            showStatus("没有已配置 Token 的服务器", error = true)
        }
    }

    private fun markBranchEdited() {
        if (!updatingBranch) branchUserEdited = true
    }

    // ------------------------------------------------------------------ //
    //  服务器 / 组 / 项目加载
    // ------------------------------------------------------------------ //

    private fun onHostChanged() {
        val host = comboHost.selectedItem as? String ?: return
        val token = config.loadToken(host)
        // 服务器变了,或同一服务器上的 Token 被改过,才重建客户端
        if (host == currentHost && token == currentToken) return
        currentHost = host
        currentToken = token
        groupsSeq++
        projectsSeq++
        branchesSeq++

        if (token.isNullOrBlank()) {
            api = null
            selectedGroup = null
            groupProjects = emptyList()
            clearGroupModel()
            rebuildTree()
            showStatus("尚未配置 \"$host\" 的 Token，请先在设置中配置", error = true)
            return
        }

        api = GitLabGroupApi(host, token)
        selectedGroup = null
        groupProjects = emptyList()
        branchCache.clear()
        branchSourceId = -1
        clearGroupModel()
        rebuildTree()
        loadMyGroups()
    }

    /** 加载当前用户所在的组 (GitLab /dashboard/groups), 并尝试恢复上次选择的组 */
    private fun loadMyGroups() {
        val api = api ?: return
        val seq = ++groupsSeq
        showStatus("正在加载组...")
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = try {
                Result.success(api.fetchMyGroups())
            } catch (e: Exception) {
                Result.failure(e)
            }
            invokeLater {
                if (disposed || seq != groupsSeq) return@invokeLater
                result.onSuccess { allGroups ->
                    // 下拉只显示最上层组: 父组已在列表中时, 子组 (如 CGN/OTMSWEB) 不再重复出现
                    val groups = topLevelGroups(allGroups)
                    populateGroups(groups)
                    val restoreId = if (currentHost == config.loadLastCloneHost()) {
                        config.loadLastCloneGroupId()
                    } else {
                        0
                    }
                    val restored = groups.firstOrNull { it.id == restoreId }
                    if (restored != null) {
                        populatingGroups = true
                        try {
                            comboGroup.selectedItem = restored
                        } finally {
                            populatingGroups = false
                        }
                        selectedGroup = restored
                        loadProjects(restored)
                    } else {
                        showStatus("共 ${groups.size} 个组")
                    }
                }.onFailure { showApiError(it, "加载组列表失败") }
            }
        }
    }

    /**
     * 只保留最上层组: 若某个上级组也在列表中 (用户是父组成员),
     * 则该子组不再单独显示 (如 CGN 存在时不显示 CGN/OTMSWEB);
     * 选父组已包含其下全部子组项目。上级组不在列表中的子组照常保留。
     */
    private fun topLevelGroups(groups: List<GitLabGroupItem>): List<GitLabGroupItem> {
        val paths = groups.mapTo(HashSet()) { it.fullPath }
        return groups.filter { group ->
            var parent = group.fullPath.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (parent in paths) return@filter false
                parent = parent.substringBeforeLast('/', "")
            }
            true
        }
    }

    private fun populateGroups(groups: List<GitLabGroupItem>) {
        populatingGroups = true
        try {
            comboGroup.model = DefaultComboBoxModel(groups.toTypedArray())
            comboGroup.selectedIndex = -1
        } finally {
            populatingGroups = false
        }
    }

    private fun clearGroupModel() {
        populatingGroups = true
        try {
            comboGroup.model = DefaultComboBoxModel<GitLabGroupItem>()
        } finally {
            populatingGroups = false
        }
    }

    private fun loadProjects(group: GitLabGroupItem) {
        val api = api ?: return
        val seq = ++projectsSeq
        groupProjects = emptyList()
        branchSourceId = -1
        rebuildTree()
        setTreeLoading(true)
        showStatus("正在加载 ${group.fullPath} 的项目...")
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = try {
                Result.success(api.fetchGroupProjects(group.id))
            } catch (e: Exception) {
                Result.failure(e)
            }
            invokeLater {
                if (disposed || seq != projectsSeq) return@invokeLater
                setTreeLoading(false)
                result.onSuccess { projects ->
                    groupProjects = projects
                    rebuildTree()
                    val archived = projects.count { it.archived }
                    val suffix = if (archived > 0) "（含已归档 $archived 个）" else ""
                    showStatus("共 ${projects.size} 个仓库$suffix")
                }.onFailure { showApiError(it, "加载组内项目失败") }
            }
        }
    }

    private fun setTreeLoading(loading: Boolean) {
        projectTree.isEnabled = !loading
        btnSelectAll.isEnabled = !loading
        btnSelectNone.isEnabled = !loading
        chkShowArchived.isEnabled = !loading
    }

    // ------------------------------------------------------------------ //
    //  项目树构建与选择
    // ------------------------------------------------------------------ //

    private fun visibleProjects(): List<RemoteProject> =
        groupProjects.filter { chkShowArchived.isSelected || !it.archived }

    /**
     * 按 path_with_namespace 相对所选组路径构建 组 → 子组 → 项目 树。
     * 默认全不选;重建后可恢复 [keepChecked] 中的项目勾选 (切换"显示已归档"时用)。
     */
    private fun rebuildTree(keepChecked: Set<Int> = emptySet()) {
        buildingTree = true
        try {
            val group = selectedGroup
            val root = CheckedTreeNode(group?.fullPath ?: "")
            if (group != null) {
                val subGroups = LinkedHashMap<String, CheckedTreeNode>()

                fun nodeFor(dir: String): CheckedTreeNode {
                    if (dir.isEmpty()) return root
                    subGroups[dir]?.let { return it }
                    val node = CheckedTreeNode(SubGroupNode(dir, dir.substringAfterLast('/')))
                    nodeFor(dir.substringBeforeLast('/', "")).add(node)
                    subGroups[dir] = node
                    return node
                }

                for (project in visibleProjects()) {
                    val relative = project.relativePath(group.fullPath)
                    val dir = relative.substringBeforeLast('/', "")
                    nodeFor(dir).add(CheckedTreeNode(project))
                }
            }
            treeRoot = root
            (projectTree.model as DefaultTreeModel).setRoot(root)
            expandAllNodes(root)
            if (keepChecked.isNotEmpty()) {
                applyChecked(root, keepChecked)
            }
        } finally {
            buildingTree = false
        }
        updateSelectionState()
    }

    private fun expandAllNodes(node: CheckedTreeNode) {
        if (node.isLeaf) return
        projectTree.expandPath(TreePath(node.path))
        for (i in 0 until node.childCount) {
            expandAllNodes(node.getChildAt(i) as CheckedTreeNode)
        }
    }

    private fun applyChecked(node: CheckedTreeNode, ids: Set<Int>) {
        val project = node.userObject as? RemoteProject
        if (project != null && project.id in ids) {
            projectTree.setNodeState(node, true)
        }
        for (i in 0 until node.childCount) {
            applyChecked(node.getChildAt(i) as CheckedTreeNode, ids)
        }
    }

    private fun checkedProjects(): List<RemoteProject> {
        val result = mutableListOf<RemoteProject>()

        fun walk(node: CheckedTreeNode) {
            val project = node.userObject as? RemoteProject
            if (project != null && node.isChecked) result.add(project)
            for (i in 0 until node.childCount) {
                walk(node.getChildAt(i) as CheckedTreeNode)
            }
        }
        walk(treeRoot)
        return result
    }

    private fun checkedProjectIds(): Set<Int> = checkedProjects().map { it.id }.toSet()

    private fun updateSelectionState() {
        val checked = checkedProjects()
        lblSelected.text = "已选 ${checked.size}/${visibleProjects().size}"
        updatePreview()
        updateBranchSuggestions(checked)
    }

    private fun countProjects(node: CheckedTreeNode): Int {
        var count = if (node.userObject is RemoteProject) 1 else 0
        for (i in 0 until node.childCount) {
            count += countProjects(node.getChildAt(i) as CheckedTreeNode)
        }
        return count
    }

    // ------------------------------------------------------------------ //
    //  分支
    // ------------------------------------------------------------------ //

    private fun currentBranchText(): String = (comboBranch.editor.item as? String).orEmpty().trim()

    private fun setBranchText(text: String) {
        updatingBranch = true
        try {
            comboBranch.editor.item = text
        } finally {
            updatingBranch = false
        }
    }

    /**
     * 勾选变化时更新分支候选与自动默认值:
     * 默认值优先级 = 上次使用的分支 → 所有勾选项目共同的默认分支 → 空 (各仓库默认分支);
     * 用户手动改过分支后不再自动覆盖。
     */
    private fun updateBranchSuggestions(checked: List<RemoteProject>) {
        if (!branchUserEdited) {
            val suggested = preferredBranch.takeIf { it.isNotBlank() }
                ?: checked.map { it.defaultBranch }.filter { it.isNotBlank() }.distinct().singleOrNull()
                ?: ""
            if (currentBranchText() != suggested) setBranchText(suggested)
        }

        val first = checked.firstOrNull()
        if (first == null || first.id == branchSourceId) return
        branchSourceId = first.id
        val api = api ?: return
        val seq = ++branchesSeq
        ApplicationManager.getApplication().executeOnPooledThread {
            val branches = branchCache[first.id] ?: run {
                val list = try {
                    api.fetchProjectBranches(first.id)
                } catch (e: Exception) {
                    emptyList()
                }
                branchCache[first.id] = list
                list
            }
            invokeLater {
                if (disposed || seq != branchesSeq) return@invokeLater
                populateBranchItems(branches)
            }
        }
    }

    private fun populateBranchItems(branches: List<String>) {
        val current = currentBranchText()
        updatingBranch = true
        try {
            comboBranch.removeAllItems()
            branches.forEach { comboBranch.addItem(it) }
            comboBranch.editor.item = current
        } finally {
            updatingBranch = false
        }
    }

    // ------------------------------------------------------------------ //
    //  预览 / 状态
    // ------------------------------------------------------------------ //

    private fun updatePreview() {
        val rootText = fieldTarget.text.trim()
        val checked = checkedProjects()
        val group = selectedGroup
        if (rootText.isBlank() || checked.isEmpty() || group == null) {
            lblPreview.text = " "
            lblPreview.toolTipText = null
            return
        }
        val root = File(rootText)
        val keepStructure = chkKeepStructure.isSelected
        val samples = checked.take(3).map {
            val relative = if (keepStructure) {
                it.relativePath(group.fullPath)
            } else {
                it.pathWithNamespace.substringAfterLast('/')
            }
            File(root, relative.replace('/', File.separatorChar)).path
        }
        lblPreview.text = "将克隆到: " + samples.joinToString("  ;  ") + if (checked.size > 3) "  …" else ""
        lblPreview.toolTipText = lblPreview.text
    }

    private fun showStatus(text: String, error: Boolean = false) {
        lblStatus.text = " $text"
        lblStatus.foreground = if (error) JBColor.RED else UIUtil.getLabelForeground()
    }

    private fun showApiError(e: Throwable, prefix: String) {
        val message = when (e) {
            is TokenInvalidException -> "Token 无效或已过期，请更新 Token 后重试"
            is ApiException -> e.message ?: prefix
            else -> "$prefix: ${e.message ?: e.javaClass.simpleName}"
        }
        showStatus(message, error = true)
    }

    private fun invokeLater(block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater(block, ModalityState.any())
    }

    // ------------------------------------------------------------------ //
    //  提交 / 校验 / 生命周期
    // ------------------------------------------------------------------ //

    override fun doOKAction() {
        val problems = buildList {
            if (comboHost.selectedItem == null) add("请选择服务器")
            if (selectedGroup == null) add("请选择组")
            if (checkedProjects().isEmpty()) add("请至少勾选一个仓库")
            targetRootProblem()?.let { add(it) }
        }
        if (problems.isNotEmpty()) {
            setErrorText(problems.joinToString("；"))
            return
        }
        setErrorText(null)
        super.doOKAction()
    }

    private fun targetRootProblem(): String? {
        val text = fieldTarget.text.trim()
        if (text.isEmpty()) return "请选择目标目录"
        val dir = File(text)
        if (dir.exists() && !dir.isDirectory) return "目标路径不是目录: $text"
        if (dir.exists()) {
            return if (dir.canWrite()) null else "目标目录不可写: $text"
        }
        var parent = dir.parentFile
        while (parent != null && !parent.exists()) {
            parent = parent.parentFile
        }
        if (parent == null) return "目标目录的上级目录不存在"
        return if (parent.canWrite()) null else "无法在 ${parent.path} 下创建目录"
    }

    /** 提交结果 (仅在 showAndGet() 返回 true 后有效) */
    fun result(): CloneDialogResult? {
        if (!isOK) return null
        val host = comboHost.selectedItem as? String ?: return null
        val group = selectedGroup ?: return null
        val api = api ?: return null
        return CloneDialogResult(
            host = host,
            serverBase = api.serverBase(),
            group = group,
            projects = checkedProjects(),
            branch = currentBranchText().takeIf { it.isNotBlank() },
            targetRoot = File(fieldTarget.text.trim()),
            keepStructure = chkKeepStructure.isSelected,
            parallel = chkParallel.isSelected,
            concurrency = ((spinnerConcurrency.value as? Int) ?: 4).coerceIn(1, 8),
        )
    }

    override fun dispose() {
        disposed = true
        super.dispose()
    }
}
