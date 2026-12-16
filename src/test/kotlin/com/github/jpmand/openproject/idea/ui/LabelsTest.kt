package com.github.jpmand.openproject.idea.ui

import com.github.jpmand.openproject.idea.api.Fixtures
import com.github.jpmand.openproject.idea.api.OpenProjectApi
import com.github.jpmand.openproject.idea.api.WorkPackagePatch
import com.github.jpmand.openproject.idea.api.hal.HalLink
import com.github.jpmand.openproject.idea.api.model.WorkPackage
import com.github.jpmand.openproject.idea.ui.common.LabelBadges
import com.github.jpmand.openproject.idea.ui.detail.LabelChoice
import com.github.jpmand.openproject.idea.ui.detail.PropertyEditing
import com.github.jpmand.openproject.idea.ui.list.FilterMeta
import com.github.jpmand.openproject.idea.ui.list.ListMetadata
import com.github.jpmand.openproject.idea.ui.list.QuickFilterDef
import com.github.jpmand.openproject.idea.api.model.AttributeGroup
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LabelsTest {

    private fun withLabels(vararg names: String): WorkPackage {
        val json = Fixtures.json("work_package.json")
        val links = json["_links"] as JsonObject
        val labels = names.mapIndexed { index, name -> """{"href":"/api/v3/labels/${index + 1}","title":"$name"}""" }
        return OpenProjectApi.decodeWorkPackage(
            JsonObject(json + mapOf("_links" to JsonObject(links + mapOf("labels" to Json.parseToJsonElement("[${labels.joinToString(",")}]"))))),
        )
    }

    @Test
    fun `labels of a work package are read from its links`() {
        assertEquals(listOf("backend", "urgent"), LabelBadges.names(withLabels("backend", "urgent")))
        assertEquals(emptyList<String>(), LabelBadges.names(withLabels()))
    }

    @Test
    fun `badges that do not fit are summed up`() {
        val overflow = { hidden: Int -> 20 + hidden }
        // all fit: 30 + 4 + 30 + 4 + 30 = 98
        assertEquals(3, LabelBadges.fit(listOf(30, 30, 30), 98, 4, overflow))
        // two badges and "… (1)": 30 + 4 + 30 + 4 + 21 = 89
        assertEquals(2, LabelBadges.fit(listOf(30, 30, 30), 97, 4, overflow))
        assertEquals(1, LabelBadges.fit(listOf(30, 30, 30), 60, 4, overflow))
        assertEquals(0, LabelBadges.fit(listOf(30, 30, 30), 20, 4, overflow))
        assertEquals(0, LabelBadges.fit(emptyList(), 0, 4, overflow))
        assertEquals("… (2)", LabelBadges.overflowText(2))
    }

    @Test
    fun `enter adds an existing label or creates a new one`() {
        val labels = listOf(HalLink("/api/v3/labels/1", "Backend"), HalLink("/api/v3/labels/2", "Bug"))
        assertEquals(LabelChoice.Existing(labels[0]), LabelChoice.of(" backend ", labels, emptySet()))
        assertEquals(LabelChoice.New("Frontend"), LabelChoice.of("Frontend", labels, emptySet()))
        assertNull(LabelChoice.of("bug", labels, setOf("/api/v3/labels/2")))
        assertNull(LabelChoice.of("  ", labels, emptySet()))
        assertEquals(listOf(labels[1]), LabelChoice.matching("b", labels, setOf("/api/v3/labels/1")))
        assertEquals(labels, LabelChoice.matching("", labels, emptySet()))
    }

    @Test
    fun `labels are sent as links, new ones by name`() {
        val body = WorkPackagePatch(3).labels(listOf("/api/v3/labels/1"), listOf("New")).build()
        assertEquals(
            """{"lockVersion":3,"_links":{"labels":[{"href":"/api/v3/labels/1"},{"title":"New"}]}}""",
            body.toString(),
        )
        assertEquals("""{"_links":{"labels":[]}}""", WorkPackagePatch(null).labels(emptyList()).build().toString())
    }

    @Test
    fun `the labels dropdown is offered for the server's labels filter`() {
        fun metadata(vararg ids: String) = ListMetadata(emptyMap(), ids.map { FilterMeta(it, it, mapOf("=" to "[]Label")) })
        assertEquals("label", QuickFilterDef.labelsFilter(metadata("status", "label"))?.name)
        assertEquals("labels", QuickFilterDef.labelsFilter(metadata("labels"))?.name)
        assertNull(QuickFilterDef.labelsFilter(metadata("status")))
    }

    @Test
    fun `labels are not among the properties`() {
        val groups = PropertyEditing.groups(listOf(AttributeGroup("Details", listOf("priority", "labels"))), setOf("priority", "labels"))
        assertEquals(listOf("priority"), groups.single().attributes)
    }
}
