package com.github.jpmand.openproject.idea.ui

import com.github.jpmand.openproject.idea.api.Fixtures
import com.github.jpmand.openproject.idea.api.OpenProjectApi
import com.github.jpmand.openproject.idea.ui.common.HtmlView
import com.github.jpmand.openproject.idea.ui.list.WorkPackageCells
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class WorkPackageCellsTest {
    private val workPackage = OpenProjectApi.decodeWorkPackage(Fixtures.json("work_package.json"))

    @Test
    fun `plain and linked attributes are displayed`() {
        assertEquals("AGILE-1", WorkPackageCells.text(workPackage, "id"))
        assertEquals(workPackage.subject, WorkPackageCells.text(workPackage, "subject"))
        assertEquals(workPackage.statusTitle, WorkPackageCells.text(workPackage, "status"))
        assertEquals(workPackage.links.title("project"), WorkPackageCells.text(workPackage, "project"))
        assertEquals("", WorkPackageCells.text(workPackage, "assignee"))
        assertEquals("", WorkPackageCells.text(workPackage, "noSuchColumn"))
    }

    @Test
    fun `custom field values no longer available are hidden`() {
        val json = Fixtures.json("work_package.json")
        val links = json["_links"] as JsonObject
        val withValues = OpenProjectApi.decodeWorkPackage(JsonObject(json + mapOf("_links" to JsonObject(links + mapOf(
            "customField3" to Json.parseToJsonElement(
                """[{"href":"/api/v3/custom_options/1","title":"Red"},{"href":"urn:openproject-org:api:v3:undisclosed","title":"Value no longer available"}]""",
            ),
            "customField4" to Json.parseToJsonElement("""{"href":"urn:openproject-org:api:v3:undisclosed","title":"Value no longer available"}"""),
        )))))
        assertEquals("Red", WorkPackageCells.text(withValues, "customField3"))
        assertEquals("", WorkPackageCells.text(withValues, "customField4"))
        assertEquals(2, withValues.links.list("customField3").size)
        assertNull(withValues.links["customField4"]?.id)
    }

    @Test
    fun `dates durations and booleans are formatted`() {
        assertTrue(WorkPackageCells.text(workPackage, "createdAt", ZoneOffset.UTC).contains("2017"))
        assertEquals("1h 30m", WorkPackageCells.format(JsonPrimitive("PT1H30M")))
        assertEquals("✓", WorkPackageCells.format(JsonPrimitive(true)))
        assertEquals("", WorkPackageCells.format(JsonPrimitive(false)))
        assertEquals("42", WorkPackageCells.format(JsonPrimitive(42)))
    }

    @Test
    fun `milestones show their date as start and finish date`() {
        val milestone = OpenProjectApi.decodeWorkPackage(
            JsonObject(Fixtures.json("work_package.json") - setOf("startDate", "dueDate") + mapOf("date" to JsonPrimitive("2026-12-01"), "startDate" to JsonNull)),
        )
        val date = WorkPackageCells.text(milestone, "date")
        assertTrue(date, date.contains("2026"))
        assertEquals(date, WorkPackageCells.text(milestone, "startDate"))
        assertEquals(date, WorkPackageCells.text(milestone, "dueDate"))
        // Other work packages keep their own (or no) dates.
        val task = OpenProjectApi.decodeWorkPackage(JsonObject(Fixtures.json("work_package.json") + mapOf("startDate" to JsonPrimitive("2026-11-20"), "dueDate" to JsonNull)))
        assertEquals("", WorkPackageCells.text(task, "dueDate"))
        assertFalse(WorkPackageCells.text(task, "startDate").contains("2026-12"))
    }

    private fun withProgress(done: JsonPrimitive?, derived: JsonPrimitive? = null) = OpenProjectApi.decodeWorkPackage(
        JsonObject(Fixtures.json("work_package.json") + listOfNotNull(done?.let { "percentageDone" to it }, derived?.let { "derivedPercentageDone" to it })),
    )

    @Test
    fun `percentages show 0 percent in the table when unset`() {
        assertEquals("0%", WorkPackageCells.tableText(workPackage, "percentageDone"))
        assertEquals("0%", WorkPackageCells.tableText(workPackage, "derivedPercentageDone"))
        assertNull(WorkPackageCells.percentage(workPackage, "percentageDone"))
        // the work package page still leaves an unset value out
        assertEquals("", WorkPackageCells.text(workPackage, "percentageDone"))

        val halfDone = withProgress(JsonPrimitive(50), JsonPrimitive(33.4))
        assertEquals(50, WorkPackageCells.percentage(halfDone, "percentageDone"))
        assertEquals("50%", WorkPackageCells.tableText(halfDone, "percentageDone"))
        assertEquals("33%", WorkPackageCells.tableText(halfDone, "derivedPercentageDone"))
        assertEquals(100, WorkPackageCells.percentage(withProgress(JsonPrimitive(130)), "percentageDone"))
        assertEquals("AGILE-1", WorkPackageCells.tableText(halfDone, "id"))
        assertTrue(WorkPackageCells.isPercentage("derivedPercentageDone"))
        assertFalse(WorkPackageCells.isPercentage("storyPoints"))
    }

    private fun withTimes(spent: String?, work: String?) = OpenProjectApi.decodeWorkPackage(
        JsonObject(Fixtures.json("work_package.json") + listOfNotNull(spent?.let { "spentTime" to JsonPrimitive(it) }, work?.let { "estimatedTime" to JsonPrimitive(it) })),
    )

    @Test
    fun `spent time over the work is possible overtime`() {
        assertTrue(WorkPackageCells.isOvertime(withTimes("PT2H30M", "PT2H")))
        assertTrue(WorkPackageCells.isOvertime(withTimes("P1DT1H", "PT8H")))
        assertFalse(WorkPackageCells.isOvertime(withTimes("PT2H", "PT2H")))
        assertFalse(WorkPackageCells.isOvertime(withTimes("PT1H", "PT2H")))
        // without planned work (or without time spent) there is nothing to compare
        assertFalse(WorkPackageCells.isOvertime(withTimes("PT5H", null)))
        assertFalse(WorkPackageCells.isOvertime(withTimes(null, "PT2H")))
        assertFalse(WorkPackageCells.isOvertime(workPackage))
    }

    @Test
    fun `links to work packages of the same server are recognized`() {
        assertEquals(12L, HtmlView.workPackageId("https://op.example.com/work_packages/12/activity", "https://op.example.com"))
        assertEquals(12L, HtmlView.workPackageId("https://example.com/op/work_packages/12", "https://example.com/op"))
        assertNull(HtmlView.workPackageId("https://other.example.com/work_packages/12", "https://op.example.com"))
        assertNull(HtmlView.workPackageId("https://op.example.com/projects/demo", "https://op.example.com"))
    }

    @Test
    fun `work package macros become links showing the id`() {
        val base = "https://example.com/op"
        // ##12 and ###42 as OpenProject renders them for the web client
        val html = """<p>See <opce-macro-wp-quickinfo data-id="12" data-display-id="12" data-detailed="false"></opce-macro-wp-quickinfo> and """ +
            """<opce-macro-wp-quickinfo data-id="42" data-display-id="PROJ-7" data-detailed="true"></opce-macro-wp-quickinfo>.</p>"""
        assertEquals(
            """<p>See <a href="https://example.com/op/work_packages/12" class="issue work_package">#12</a> and """ +
                """<a href="https://example.com/op/work_packages/42" class="issue work_package">PROJ-7</a>.</p>""",
            HtmlView.workPackageMacrosAsLinks(html, base),
        )
        // older servers only send the id
        assertEquals(
            """<a href="https://example.com/op/work_packages/5" class="issue work_package">#5</a>""",
            HtmlView.workPackageMacrosAsLinks("""<opce-macro-wp-quickinfo data-id="5"/>""", base),
        )
        assertEquals(12L, HtmlView.workPackageId("https://example.com/op/work_packages/12", base))
        assertEquals("<p>plain</p>", HtmlView.workPackageMacrosAsLinks("<p>plain</p>", base))
    }

    @Test
    fun `links to attachments of the same server are recognized`() {
        // activity: "File notes.txt added as attachment"
        assertEquals(6L, HtmlView.attachmentId("http://localhost:8080/api/v3/attachments/6/content", "http://localhost:8080"))
        assertEquals(6L, HtmlView.attachmentId("https://example.com/op/attachments/6/notes.txt", "https://example.com/op"))
        assertNull(HtmlView.attachmentId("https://other.example.com/api/v3/attachments/6/content", "https://op.example.com"))
        assertNull(HtmlView.attachmentId("https://op.example.com/work_packages/6", "https://op.example.com"))
        assertNull(HtmlView.workPackageId("https://op.example.com/api/v3/attachments/6/content", "https://op.example.com"))
    }
}
