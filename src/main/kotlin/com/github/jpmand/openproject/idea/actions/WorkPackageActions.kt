package com.github.jpmand.openproject.idea.actions

import com.github.jpmand.openproject.idea.OpenProjectBundle
import com.github.jpmand.openproject.idea.core.ActiveWorkPackageTracker
import com.github.jpmand.openproject.idea.core.OpenProjectProjectScope
import com.github.jpmand.openproject.idea.core.OpenProjectServers
import com.github.jpmand.openproject.idea.core.TimeEntries
import com.github.jpmand.openproject.idea.core.WorkPackageChange
import com.github.jpmand.openproject.idea.core.WorkPackageChangesListener
import com.github.jpmand.openproject.idea.core.connect
import com.github.jpmand.openproject.idea.core.describeError
import com.github.jpmand.openproject.idea.core.needsServerSettings
import com.github.jpmand.openproject.idea.ui.OpenProjectDataKeys
import com.github.jpmand.openproject.idea.ui.WorkPackageRef
import com.github.jpmand.openproject.idea.ui.toolwindow.OpenProjectToolWindowManager
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.ktor.http.ContentType
import java.awt.datatransfer.StringSelection
import java.nio.file.Files
import javax.swing.JComponent

internal fun notifyError(project: Project, message: String, cause: Throwable? = null) {
    val notification = NotificationGroupManager.getInstance().getNotificationGroup("com.github.jpmand.openproject.idea")
        .createNotification(message, NotificationType.ERROR)
    if (cause != null && needsServerSettings(cause)) {
        notification.addAction(NotificationAction.createSimpleExpiring(OpenProjectBundle.message("error.configure.server")) {
            OpenProjectServers.getInstance(project).openServerSettings()
        })
    }
    notification.notify(project)
}

/**
 * The work package in context: the one the component offers, or, in the context menu of an OpenProject tool window tab,
 * the work package of that tab (right-clicking a tab selects it).
 */
internal fun AnActionEvent.workPackageRef(): WorkPackageRef? {
    getData(OpenProjectDataKeys.WORK_PACKAGE)?.let { return it }
    if (place != ActionPlaces.TOOLWINDOW_POPUP) return null
    val toolWindow = getData(PlatformDataKeys.TOOL_WINDOW) ?: return null
    return project?.let { OpenProjectToolWindowManager.getInstance(it).selectedWorkPackageRef(toolWindow) }
}

internal fun notifyInfo(project: Project, message: String, vararg actions: AnAction) {
    val notification = NotificationGroupManager.getInstance().getNotificationGroup("com.github.jpmand.openproject.idea")
        .createNotification(message, NotificationType.INFORMATION)
    actions.forEach(notification::addAction)
    notification.notify(project)
}

/** "+" after the tool window tabs: a new work package list. */
class NewWorkPackageListAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        OpenProjectToolWindowManager.getInstance(project).newListTab(e.inputEvent?.component as? JComponent)
    }
}

/** Opens the tab of the active task's work package. */
class OpenActiveWorkPackageAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project?.let { ActiveWorkPackageTracker.getInstance(it).active.value } != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val active = ActiveWorkPackageTracker.getInstance(project).active.value ?: return
        OpenProjectToolWindowManager.getInstance(project).openWorkPackage(active.serverId, active.workPackageId)
    }
}

/** Logs time on the work package in context, or on the active task's work package. */
class LogTimeAction : DumbAwareAction(AllIcons.Vcs.History) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val ref = e.workPackageRef()
        e.presentation.isEnabled = when {
            project == null -> false
            ref != null -> TimeEntries.canLogTime(ref.workPackage)
            else -> ActiveWorkPackageTracker.getInstance(project).active.value != null
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val contextRef = e.workPackageRef()
        val active = ActiveWorkPackageTracker.getInstance(project).active.value
        val serverId = contextRef?.server?.id ?: active?.serverId ?: return
        val workPackageId = contextRef?.workPackage?.id ?: active?.workPackageId ?: return
        logTime(project, serverId, workPackageId)
    }

    companion object {
        /** Shows Log Time for a work package, loaded first: time tracking may have been switched off for it meanwhile. */
        fun logTime(project: Project, serverId: String, workPackageId: Long) {
            OpenProjectProjectScope.getInstance(project).cs.launch {
                try {
                    // The latest work package (time tracking may have been switched off); visible and cancellable when slow.
                    val (server, connection, workPackage) = withBackgroundProgress(project, OpenProjectBundle.message("log.time.loading")) {
                        val (server, connection) = connect(project, serverId)
                        Triple(server, connection, connection.api.workPackage(workPackageId))
                    }
                    withContext(Dispatchers.EDT) {
                        if (!TimeEntries.canLogTime(workPackage)) {
                            notifyError(project, OpenProjectBundle.message("time.tracking.unavailable", workPackage.presentableId))
                        } else if (LogTimeDialog(project, WorkPackageRef(server, workPackage), connection).showAndGet()) {
                            // The spent time changed: lists and pages showing the work package catch up.
                            WorkPackageChangesListener.publish(project, WorkPackageChange(server.id, workPackage.id))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.EDT) { notifyError(project, describeError(e), e) }
                }
            }
        }
    }
}

/** Base for actions on the work package in context. */
abstract class WorkPackageAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null && e.workPackageRef() != null
    }

    final override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val ref = e.workPackageRef() ?: return
        perform(project, ref, e)
    }

    abstract fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent)
}

/** Opens the work package in a tool window tab of its own. */
class OpenInNewTabAction : WorkPackageAction() {
    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) =
        OpenProjectToolWindowManager.getInstance(project).openWorkPackage(ref.server.id, ref.workPackage.id)
}

/** Shows the selected work package next to the list. */
class OpenOnTheRightAction : WorkPackageAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        if (e.getData(OpenProjectDataKeys.LIST_PANEL) == null) e.presentation.isEnabledAndVisible = false
    }

    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) {
        e.getData(OpenProjectDataKeys.LIST_PANEL)?.showPreview(ref.workPackage.id)
    }
}

class OpenWorkPackageInBrowserAction : WorkPackageAction() {
    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) = BrowserUtil.browse(ref.webUrl)
}

class CopyWorkPackageLinkAction : WorkPackageAction() {
    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) =
        CopyPasteManager.getInstance().setContents(StringSelection(ref.webUrl))
}

/** Makes the work package the active task (Tools | Tasks & Contexts). */
class StartWorkingAction : WorkPackageAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        val project = e.project ?: return
        val ref = e.workPackageRef() ?: return
        e.presentation.isEnabled = !ActiveWorkPackageTracker.getInstance(project).isActive(ref.server.id, ref.workPackage.id)
    }

    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) {
        ActiveWorkPackageTracker.getInstance(project).activate(ref.server, ref.workPackage)
        e.getData(OpenProjectDataKeys.REFRESHER)?.run()
    }
}

/** Saves the work package as PDF, as OpenProject (18+) exports it. */
class ExportWorkPackagePdfAction : WorkPackageAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        if (e.workPackageRef()?.workPackage?.links?.has(EXPORT_PDF) != true) e.presentation.isEnabledAndVisible = false
    }

    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) {
        val href = ref.workPackage.links.href(EXPORT_PDF) ?: return
        val descriptor = FileSaverDescriptor(OpenProjectBundle.message("export.pdf.title"), "", "pdf")
        val target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(fileName(ref.workPackage.presentableId) + ".pdf")?.file?.toPath() ?: return
        OpenProjectProjectScope.getInstance(project).cs.launch {
            try {
                withBackgroundProgress(project, OpenProjectBundle.message("export.pdf.progress", ref.workPackage.presentableId)) {
                    val (_, connection) = connect(project, ref.server.id)
                    withContext(Dispatchers.IO) {
                        try {
                            Files.newOutputStream(target).use { connection.api.download(href, it) }
                        } catch (failed: Throwable) {
                            Files.deleteIfExists(target)
                            throw failed
                        }
                    }
                }
                withContext(Dispatchers.EDT) {
                    notifyInfo(project, OpenProjectBundle.message("export.pdf.done", target.fileName.toString()),
                        NotificationAction.createSimpleExpiring(OpenProjectBundle.message("export.pdf.open")) {
                            BrowserUtil.browse(target.toFile())
                        })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.EDT) { notifyError(project, describeError(e), e) }
            }
        }
    }

    companion object {
        private const val EXPORT_PDF = "exportPdf"

        /** A file name from the work package id ("PROJ-12" or "#12"). */
        internal fun fileName(presentableId: String): String =
            presentableId.replace(Regex("""[^\p{L}\p{N}._-]+"""), "").ifEmpty { "work-package" }
    }
}

/** Copies the work package as Markdown, as OpenProject (18+) renders it. */
class CopyWorkPackageMarkdownAction : WorkPackageAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        if (e.workPackageRef()?.workPackage?.links?.has(MARKDOWN) != true) e.presentation.isEnabledAndVisible = false
    }

    override fun perform(project: Project, ref: WorkPackageRef, e: AnActionEvent) {
        val href = ref.workPackage.links.href(MARKDOWN) ?: return
        OpenProjectProjectScope.getInstance(project).cs.launch {
            try {
                val markdown = withBackgroundProgress(project, OpenProjectBundle.message("copy.markdown.progress", ref.workPackage.presentableId)) {
                    val (_, connection) = connect(project, ref.server.id)
                    connection.api.text(href, MARKDOWN_TYPE)
                }
                withContext(Dispatchers.EDT) {
                    CopyPasteManager.getInstance().setContents(StringSelection(markdown))
                    notifyInfo(project, OpenProjectBundle.message("copy.markdown.done", ref.workPackage.presentableId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.EDT) { notifyError(project, describeError(e), e) }
            }
        }
    }

    private companion object {
        const val MARKDOWN = "markdown"
        val MARKDOWN_TYPE = ContentType("text", "markdown")
    }
}

/** The work package actions of an OpenProject tool window tab's context menu: shown for work package tabs only. */
class WorkPackageTabActionGroup : DefaultActionGroup() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isVisible = e.workPackageRef() != null
    }
}

/** Reloads the editor in context. */
class RefreshAction : DumbAwareAction(AllIcons.Actions.Refresh) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.getData(OpenProjectDataKeys.REFRESHER) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(OpenProjectDataKeys.REFRESHER)?.run()
    }
}
