package com.github.jpmand.openproject.idea.ui

import com.github.jpmand.openproject.idea.actions.CopyWorkPackageMarkdownAction
import com.github.jpmand.openproject.idea.actions.ExportWorkPackagePdfAction
import com.github.jpmand.openproject.idea.actions.WorkPackageTabActionGroup
import com.github.jpmand.openproject.idea.api.MockOpenProject
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.hal
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.notFound
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.workPackage
import com.github.jpmand.openproject.idea.api.OpenProjectHttpClient.API_KEY_HEADER
import com.github.jpmand.openproject.idea.tasks.OpenProjectRepository
import com.github.jpmand.openproject.idea.tasks.OpenProjectRepositoryType
import com.github.jpmand.openproject.idea.ui.toolwindow.OpenProjectToolWindowFactory
import com.github.jpmand.openproject.idea.ui.toolwindow.OpenProjectToolWindowManager
import com.github.jpmand.openproject.idea.ui.toolwindow.OpenProjectToolWindowManager.Companion.TOOL_WINDOW_ID
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.tasks.TaskManager
import com.intellij.tasks.TaskRepositoryType
import com.intellij.tasks.impl.TaskManagerImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import java.awt.datatransfer.DataFlavor
import java.util.concurrent.CopyOnWriteArrayList

/** The context menu of a work package tab (right-click on the tab) acts on the tab's work package. */
class WorkPackageTabActionsTest : BasePlatformTestCase() {

    /** The paths requested with the API key header. */
    private val keyed = CopyOnWriteArrayList<String>()

    override fun setUp() {
        super.setUp()
        val server = MockOpenProject(testRootDisposable)
        server.handler = { request ->
            if (request.headers[API_KEY_HEADER] == "token") keyed += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/v3/work_packages/42" -> hal(workPackage(42, "Fix the login", editable = false).replace(
                    "\"_links\":{",
                    """"_links":{"exportPdf":{"href":"/api/v3/work_packages/42/pdf"},"markdown":{"href":"/work_packages/42.md"},""",
                ))
                "/api/v3/work_packages/7" -> hal(workPackage(7, "Write the docs", editable = false))
                "/work_packages/42.md" -> respond("# Fix the login", headers = headersOf(HttpHeaders.ContentType, "text/markdown"))
                else -> notFound()
            }
        }
        val type = TaskRepositoryType.getRepositoryTypes().filterIsInstance<OpenProjectRepositoryType>().single()
        val repository = (type.createRepository() as OpenProjectRepository).apply {
            url = SERVER
            password = "token"
        }
        (TaskManager.getManager(project) as TaskManagerImpl).setRepositories(listOf(repository))
    }

    override fun tearDown() {
        try {
            ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.contentManager?.removeAllContents(true)
            (TaskManager.getManager(project) as TaskManagerImpl).setRepositories(emptyList<OpenProjectRepository>())
        } finally {
            super.tearDown()
        }
    }

    private fun toolWindow(): ToolWindow {
        val manager = ToolWindowManager.getInstance(project)
        val toolWindow = manager.getToolWindow(TOOL_WINDOW_ID) ?: manager.registerToolWindow(TOOL_WINDOW_ID) {
            anchor = ToolWindowAnchor.BOTTOM
            canCloseContent = true
        }
        if (toolWindow.contentManager.contentCount == 0) OpenProjectToolWindowFactory().createToolWindowContent(project, toolWindow)
        return toolWindow
    }

    private fun openTab(id: Long): ToolWindow {
        val toolWindow = toolWindow()
        val manager = OpenProjectToolWindowManager.getInstance(project)
        manager.openWorkPackage(SERVER, id)
        PlatformTestUtil.waitWithEventsDispatching("loaded", { manager.selectedWorkPackageRef()?.workPackage?.id == id }, 10)
        return toolWindow
    }

    private fun tabMenuEvent(toolWindow: ToolWindow): AnActionEvent {
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(PlatformDataKeys.TOOL_WINDOW, toolWindow)
            .build()
        return AnActionEvent.createEvent(context, Presentation(), ActionPlaces.TOOLWINDOW_POPUP, ActionUiKind.POPUP, null)
    }

    private fun visible(action: AnAction, event: AnActionEvent): Boolean {
        action.update(event)
        return event.presentation.isVisible
    }

    fun `test the menu offers the actions the work package of the tab allows`() {
        val toolWindow = openTab(42)
        assertTrue(visible(WorkPackageTabActionGroup(), tabMenuEvent(toolWindow)))
        assertTrue(visible(ExportWorkPackagePdfAction(), tabMenuEvent(toolWindow)))
        assertTrue(visible(CopyWorkPackageMarkdownAction(), tabMenuEvent(toolWindow)))
    }

    fun `test exports missing on older servers are hidden`() {
        val toolWindow = openTab(7)
        assertTrue(visible(WorkPackageTabActionGroup(), tabMenuEvent(toolWindow)))
        assertFalse(visible(ExportWorkPackagePdfAction(), tabMenuEvent(toolWindow)))
        assertFalse(visible(CopyWorkPackageMarkdownAction(), tabMenuEvent(toolWindow)))
    }

    fun `test the group is hidden for list tabs`() {
        val toolWindow = toolWindow()
        OpenProjectToolWindowManager.getInstance(project).showList()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertFalse(visible(WorkPackageTabActionGroup(), tabMenuEvent(toolWindow)))
    }

    fun `test copy markdown fetches the export with the API key header`() {
        val toolWindow = openTab(42)
        CopyWorkPackageMarkdownAction().actionPerformed(tabMenuEvent(toolWindow))
        PlatformTestUtil.waitWithEventsDispatching("copied", {
            CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor) == "# Fix the login"
        }, 10)
        assertEquals(listOf("/work_packages/42.md"), keyed.toList())
    }

    fun `test pdf file names come from the work package id`() {
        assertEquals("PROJ-12", ExportWorkPackagePdfAction.fileName("PROJ-12"))
        assertEquals("12", ExportWorkPackagePdfAction.fileName("#12"))
    }

    private companion object {
        const val SERVER = "https://openproject.example.com"
    }
}
