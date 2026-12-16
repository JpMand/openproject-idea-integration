package com.github.jpmand.openproject.idea.ui

import com.github.jpmand.openproject.idea.api.Fixtures
import com.github.jpmand.openproject.idea.api.OpenProjectApi
import com.github.jpmand.openproject.idea.api.model.Priority
import com.github.jpmand.openproject.idea.api.model.Status
import com.github.jpmand.openproject.idea.api.model.WorkPackageType
import com.github.jpmand.openproject.idea.api.hal.HalJson
import com.github.jpmand.openproject.idea.ui.common.StatusColors
import com.github.jpmand.openproject.idea.ui.common.swatchListRenderer
import com.intellij.ui.components.JBList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.awt.Color
import javax.swing.JComponent

class StatusColorsTest {

    @Test
    fun `colors are parsed from the api`() {
        assertEquals(Color(0xC3FAE8), StatusColors.parse("#C3FAE8"))
        assertEquals(Color(0xAABBCC), StatusColors.parse("#abc"))
        assertNull(StatusColors.parse(null))
        assertNull(StatusColors.parse(""))
        assertNull(StatusColors.parse("#12345"))
        assertNull(StatusColors.parse("#GGGGGG"))
    }

    @Test
    fun `text stays readable on the status color`() {
        val dark = Color(0x1E1F22)
        // the text color with the higher contrast ratio wins
        assertEquals(Color.WHITE, StatusColors.textOn(Color(0x1A67A3)))
        assertEquals(Color.WHITE, StatusColors.textOn(Color(0x845EF7)))
        assertEquals(dark, StatusColors.textOn(Color(0xC3FAE8)))
        assertEquals(dark, StatusColors.textOn(Color(0xFFEC99)))
        // mid-tones such as OpenProject's "Normal" priority and teal/purple statuses read better with dark text
        assertEquals(dark, StatusColors.textOn(Color(0x74C0FC)))
        assertEquals(dark, StatusColors.textOn(Color(0x1098AD)))
        assertEquals(dark, StatusColors.textOn(Color(0xCC5DE8)))
        assertEquals(21.0, StatusColors.contrast(Color.BLACK, Color.WHITE), 0.01)
        assertEquals(1.0, StatusColors.contrast(Color(0x74C0FC), Color(0x74C0FC)), 0.001)
    }

    @Test
    fun `work packages are matched to their status color`() {
        val workPackage = OpenProjectApi.decodeWorkPackage(Fixtures.json("work_package.json"))
        val statusId = workPackage.links["status"]!!.id!!.toLong()
        val colors = StatusColors.of(listOf(Status(statusId, "In progress", color = "#FFEC99"), Status(statusId + 1, "Done")))
        assertEquals(mapOf(statusId to Color(0xFFEC99)), colors)
        assertEquals(Color(0xFFEC99), StatusColors.of(workPackage, colors))
        assertNull(StatusColors.of(workPackage, emptyMap()))
    }

    @Test
    fun `types and priorities are matched to their colors`() {
        val workPackage = OpenProjectApi.decodeWorkPackage(Fixtures.json("work_package.json"))
        val typeId = workPackage.links["type"]!!.id!!.toLong()
        val priorityId = workPackage.links["priority"]!!.id!!.toLong()
        val types = StatusColors.ofTypes(listOf(WorkPackageType(typeId, "Task", color = "#1A67A3"), WorkPackageType(typeId + 1, "Bug")))
        val priorities = StatusColors.ofPriorities(listOf(Priority(priorityId, "High", color = "#F59F00")))
        assertEquals(Color(0x1A67A3), StatusColors.of(workPackage, "type", types))
        assertEquals(Color(0xF59F00), StatusColors.of(workPackage, "priority", priorities))
        assertNull(StatusColors.of(workPackage, "priority", types))
    }

    @Test
    fun `type descriptions are read and shown as tooltips`() {
        val type = HalJson.read.decodeFromString<WorkPackageType>(
            """{"_type":"Type","id":1,"name":"Bug","description":"Something that does not work","_links":{}}""",
        )
        assertEquals("Something that does not work", type.description)
        assertNull(HalJson.read.decodeFromString<WorkPackageType>("""{"_type":"Type","id":2,"name":"Task","_links":{}}""").description)

        val renderer = swatchListRenderer<WorkPackageType>({ it.name }, { null }, tooltip = { it.description })
        val component = renderer.getListCellRendererComponent(JBList<WorkPackageType>(), type, 0, false, false) as JComponent
        assertEquals("Something that does not work", component.toolTipText)
        val plain = renderer.getListCellRendererComponent(JBList<WorkPackageType>(), type.copy(description = " "), 0, false, false) as JComponent
        assertNull(plain.toolTipText)
    }
}
