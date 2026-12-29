package com.gitlabmr.config

import com.gitlabmr.notify.CommentNotifyCheckResult
import com.gitlabmr.notify.MrCommentNotifyService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.Configurable
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

/**
 * 设置子页:Settings → Other Settings → GitLabPlus → 评论提醒
 *
 * 形式与"定时提醒"一致:开关 (默认关闭) + 检查间隔 + 当前轮询的服务器,
 * 并提供"立即检查"手动跑一次;不同点是检查对象为"我提交的 MR",
 * 发现别人发表新评论时提醒。通知方式共用"定时提醒"页的勾选。
 * 所有操作即时生效 (改间隔会重新调度轮询)。
 */
class CommentNotifyConfigurable : Configurable {

    private val service get() = GitLabMrConfigService.getInstance()

    /** reset() 载入配置期间屏蔽控件事件,避免把"载入"当成"用户修改" */
    private var loading = false

    /** 控件监听器只挂一次 (见 [attachListeners]) */
    private var listenersAttached = false

    private val enableBox = JBCheckBox("启用评论提醒(定时查询\"我提交的 Merge Request\"有没有人评论)")

    private val intervalSpinner = JSpinner(
        SpinnerNumberModel(
            GitLabMrConfigService.DEFAULT_NOTIFY_INTERVAL_MINUTES,
            GitLabMrConfigService.MIN_NOTIFY_INTERVAL_MINUTES,
            GitLabMrConfigService.MAX_NOTIFY_INTERVAL_MINUTES,
            1,
        )
    )

    private val hostLabel = JBLabel()
    private val statusLabel = JBLabel(" ")
    private val checkButton = JButton("立即检查")

    override fun getDisplayName(): String = "评论提醒"

    override fun createComponent(): JComponent {
        attachListeners()

        val form = FormBuilder.createFormBuilder()
            .addComponent(
                JBLabel(
                    "<html>定时查询<b>我提交的 Merge Request</b>,有人发表新评论时弹通知 (点击通知可直接打开 MR)。<br>" +
                        "只统计别人发的评论,自己的评论与系统消息不算;只查状态为\"已打开\"的 MR。<br>" +
                        "查询的是 \"查看 MR\" 窗口上次使用的那台服务器。IDE 启动后不会立刻查询,首次检查在启动约 30 秒后。<br>" +
                        "通知方式沿用 \"定时提醒\" 页的勾选 (气泡 / 弹窗 / 系统通知)。</html>"
                )
            )
            .addSeparator()
            .addComponent(enableBox)
            .addLabeledComponent(JBLabel("检查间隔 (分钟):"), intervalSpinner)
            .addComponent(hostLabel)
            .addSeparator()
            .addComponent(checkButton)
            .addComponent(statusLabel)
            .panel

        loadFromConfig()
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(8)
            add(form, BorderLayout.NORTH)
        }
    }

    override fun isModified(): Boolean = false  // 即时生效,无待应用的修改
    override fun apply() {}
    override fun reset() = loadFromConfig()

    // ------------------------------------------------------------------ //
    //  内部
    // ------------------------------------------------------------------ //

    /**
     * 挂控件监听器 (只挂一次)
     *
     * 控件是 Configurable 的实例字段,而设置页每次打开都会调 createComponent()。
     * 直接在里面 addListener 的话,开关一次设置页就多叠一层:改一个勾选框会触发
     * N 次配置落盘,改一次检查间隔会 restart() N 次轮询(每次都把首检推迟 30 秒)。
     */
    private fun attachListeners() {
        if (listenersAttached) return
        listenersAttached = true

        enableBox.addActionListener {
            if (loading) return@addActionListener
            service.setCommentNotifyEnabled(enableBox.isSelected)
            intervalSpinner.isEnabled = enableBox.isSelected
            statusLabel.text = " "
        }
        intervalSpinner.addChangeListener {
            if (loading) return@addChangeListener
            service.setCommentNotifyIntervalMinutes(
                (intervalSpinner.value as? Int) ?: GitLabMrConfigService.DEFAULT_NOTIFY_INTERVAL_MINUTES
            )
            // 间隔在调度时就固定了,改完要按新间隔重新调度
            MrCommentNotifyService.getInstance().restart()
        }
        checkButton.addActionListener { checkNow() }
    }

    private fun loadFromConfig() {
        loading = true
        try {
            enableBox.isSelected = service.isCommentNotifyEnabled()
            intervalSpinner.value = service.commentNotifyIntervalMinutes()
            intervalSpinner.isEnabled = enableBox.isSelected
            val host = service.loadLastViewHost()
            hostLabel.text = if (host.isBlank()) {
                "轮询服务器:未选择 —— 请先在 GitLabPlus 工具窗口查询一次"
            } else {
                "轮询服务器:$host"
            }
            statusLabel.text = " "
        } finally {
            loading = false
        }
    }

    /**
     * 手动检查一次:结果写在状态标签上 (发现新评论的 MR 同样弹通知)
     *
     * 设置对话框是模态的:后台线程里的 invokeLater 默认取 NON_MODAL,会被推迟到
     * 对话框关闭之后才执行(表现:标签一直停在"正在检查...")。所以这里在 EDT
     * (按钮回调)上先取当前模态状态,回写界面时带上它。
     */
    private fun checkNow() {
        val modalityState = ModalityState.current()
        checkButton.isEnabled = false
        statusLabel.foreground = UIUtil.getLabelForeground()
        statusLabel.text = " 正在检查..."
        ApplicationManager.getApplication().executeOnPooledThread {
            // 兜底:后台线程里的任何异常都必须变成可见结果,否则界面会一直卡在"正在检查..."
            val result = try {
                MrCommentNotifyService.getInstance().checkOnce(notify = true)
            } catch (t: Throwable) {
                CommentNotifyCheckResult(null, 0, emptyList(), "检查失败:${t.javaClass.simpleName}: ${t.message}")
            }
            ApplicationManager.getApplication().invokeLater(
                {
                    checkButton.isEnabled = true
                    showResult(result)
                },
                modalityState,
            )
        }
    }

    private fun showResult(result: CommentNotifyCheckResult) {
        statusLabel.text = " " + when {
            result.error != null -> "检查失败:${result.error}"
            result.fresh.isEmpty() -> "检查完成:${result.host} 上你提交的已打开 MR 共 ${result.total} 个,没有新评论"
            else -> "检查完成:发现 ${result.fresh.size} 个有新评论的 MR (共 ${result.total} 个):" +
                result.fresh.take(3).joinToString(", ") { "!${it.mr.iid}" } +
                if (result.fresh.size > 3) " …" else ""
        }
        statusLabel.foreground = if (result.error != null) JBColor.RED else UIUtil.getLabelForeground()
    }
}
