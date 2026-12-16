package com.github.jpmand.openproject.idea.ui

import com.github.jpmand.openproject.idea.api.MockOpenProject
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.hal
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.notFound
import com.github.jpmand.openproject.idea.api.MockOpenProject.Companion.workPackage
import com.github.jpmand.openproject.idea.tasks.OpenProjectRepository
import com.github.jpmand.openproject.idea.tasks.OpenProjectRepositoryType
import com.github.jpmand.openproject.idea.ui.detail.WorkPackageDetailPanel
import com.intellij.openapi.util.Disposer
import com.intellij.tasks.TaskManager
import com.intellij.tasks.TaskRepositoryType
import com.intellij.tasks.impl.TaskManagerImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** The labels of a work package (OpenProject 18) are shown as badges on its page. */
class DetailLabelsTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val server = MockOpenProject(testRootDisposable)
        server.handler = { request ->
            when (request.url.encodedPath) {
                "/api/v3/work_packages/42" -> hal(workPackage(42, "Fix the login", editable = false).replace(
                    "\"_links\":{",
                    """"_links":{"labels":[{"href":"/api/v3/labels/1","title":"backend"},{"href":"/api/v3/labels/2","title":"urgent"}],""",
                ))
                "/api/v3/work_packages/7" -> hal(workPackage(7, "Write the docs", editable = false))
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
            (TaskManager.getManager(project) as TaskManagerImpl).setRepositories(emptyList<OpenProjectRepository>())
        } finally {
            super.tearDown()
        }
    }

    private fun open(id: Long): WorkPackageDetailPanel {
        val page = WorkPackageDetailPanel(project, SERVER, id, WorkPackageDetailPanel.Layout.TAB)
        PlatformTestUtil.waitWithEventsDispatching("loaded", { page.details() != null }, 10)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        return page
    }

    fun `test labels are shown as badges`() {
        val page = open(42)
        try {
            assertEquals(listOf("backend", "urgent"), page.labelTexts())
        } finally {
            Disposer.dispose(page)
        }
    }

    fun `test work packages without labels show none`() {
        val page = open(7)
        try {
            assertEquals(emptyList<String>(), page.labelTexts())
        } finally {
            Disposer.dispose(page)
        }
    }

    private companion object {
        const val SERVER = "https://openproject.example.com"
    }
}
