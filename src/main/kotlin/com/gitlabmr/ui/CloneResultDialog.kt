package com.gitlabmr.ui

import com.gitlabmr.model.CloneOutcome
import com.gitlabmr.model.CloneStatus
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Desktop
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.io.File
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.table.DefaultTableModel

/**
 * 克隆结果对话框: 每个仓库一行 (仓库 / 状态 / 说明)
 *
 * 顶部汇总成功 / 跳过 / 失败 / 取消数量;左下角"打开目标目录"直达克隆根目录。
 */
class CloneResultDialog(
    project: Project?,
    private val outcomes: List<CloneOutcome>,
    private val targetRoot: File,
) : DialogWrapper(project, true) {

    init {
        title = "克隆结果"
        setOKButtonText("关闭")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val success = outcomes.count { it.status == CloneStatus.SUCCESS }
        val fallback = outcomes.count { it.status == CloneStatus.SUCCESS_FALLBACK }
        val skipped = outcomes.count { it.status == CloneStatus.SKIPPED_EXISTS }
        val failed = outcomes.count { it.status == CloneStatus.FAILED }
        val cancelled = outcomes.count { it.status == CloneStatus.CANCELLED }

        val summary = buildString {
            append("<html>共 ${outcomes.size} 个仓库 — ")
            append("成功 <b>${success + fallback}</b>")
            if (fallback > 0) append("（其中分支回退 $fallback）")
            append(" · 跳过 $skipped · 失败 <b>$failed</b>")
            if (cancelled > 0) append(" · 已取消 $cancelled")
            append("</html>")
        }

        val model = object : DefaultTableModel(arrayOf("仓库", "状态", "说明"), 0) {
            override fun isCellEditable(row: Int, column: Int): Boolean = false
        }
        outcomes.forEach { outcome ->
            model.addRow(
                arrayOf<Any>(outcome.project.pathWithNamespace, outcome.status.label, outcome.message)
            )
        }
        val table = JBTable(model).apply {
            autoResizeMode = JTable.AUTO_RESIZE_LAST_COLUMN
            columnModel.getColumn(0).preferredWidth = JBUI.scale(360)
            columnModel.getColumn(1).preferredWidth = JBUI.scale(140)
        }

        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(12)
            add(JBLabel(summary), BorderLayout.NORTH)
            add(JBScrollPane(table), BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(820), JBUI.scale(420))
        }
    }

    override fun createLeftSideActions(): Array<Action> = arrayOf(
        object : AbstractAction("打开目标目录") {
            override fun actionPerformed(e: ActionEvent) = openTargetDir()
        }
    )

    private fun openTargetDir() {
        try {
            if (!targetRoot.exists()) {
                Messages.showWarningDialog("目标目录不存在：${targetRoot.path}", "GitLabPlus")
                return
            }
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(targetRoot)
            } else {
                throw IllegalStateException("当前系统不支持打开目录")
            }
        } catch (e: Exception) {
            Messages.showErrorDialog("无法打开目录：${e.message}", "GitLabPlus")
        }
    }
}
