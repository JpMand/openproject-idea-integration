package com.github.jpmand.openproject.idea.ui.list

import com.github.jpmand.openproject.idea.OpenProjectBundle
import com.github.jpmand.openproject.idea.api.FilterSpec
import com.github.jpmand.openproject.idea.api.Filters
import com.github.jpmand.openproject.idea.core.runCatchingUnlessCancelled
import com.github.jpmand.openproject.idea.ui.common.swatchListRenderer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FlowLayout
import javax.swing.JPanel

/** One entry of a quick filter dropdown; a null [filter] removes the filter ("Any"). [color]: e.g. a status color. */
data class QuickChoice(val title: String, val filter: FilterSpec?, val color: java.awt.Color? = null)

/** A dropdown above the table that sets one filter ([name]) to a single value, like the issue trackers' filter rows. */
data class QuickFilterDef(
    val name: String,
    val label: String,
    /** Choices offered before the server's values. The first one is shown when the filter is not set. */
    val specials: List<QuickChoice>,
    /** Resource type of the values (`Status`, `User`, ...), loaded from the server; null when only [specials] are offered. */
    val elementType: String?,
    /**
     * Whether a filter named [name] is shown by this dropdown. Two dropdowns can set the same filter (status category and
     * status); each one shows "Any" for the filters of the other.
     */
    val owns: (FilterSpec) -> Boolean = { true },
) {
    /** The choice matching [filters] (the filters named [name]), or null when they are something else (custom). */
    fun selected(filters: List<FilterSpec>): QuickChoice? = when {
        filters.isEmpty() -> specials.firstOrNull { it.filter == null }
        filters.size > 1 -> null
        else -> specials.firstOrNull { it.filter == filters[0] }
    }

    fun valueChoice(option: ValueOption) = QuickChoice(option.title, FilterSpec(name, "=", listOf(option.id)), option.color)

    companion object {
        private fun message(key: String) = OpenProjectBundle.message(key)

        val PROJECT = QuickFilterDef("project", message("quick.project"), listOf(QuickChoice(message("quick.project.all"), null)), "Project")
        val TYPE = QuickFilterDef("type", message("quick.type"), listOf(QuickChoice(message("quick.any"), null)), "Type")
        /** Status operators of the categories (OpenProject 18): every status is to do, in progress or closed. */
        val CATEGORY_OPERATORS = setOf("o", "to_do", "in_progress", "c")

        val CATEGORY = QuickFilterDef(
            "status", message("quick.category"),
            listOf(
                QuickChoice(message("quick.any"), null),
                QuickChoice(message("list.status.open"), Filters.openStatus()),
                QuickChoice(message("status.category.to_do"), FilterSpec("status", "to_do")),
                QuickChoice(message("status.category.in_progress"), FilterSpec("status", "in_progress")),
                QuickChoice(message("list.status.closed"), Filters.closedStatus()),
            ),
            null,
            owns = { it.operator in CATEGORY_OPERATORS },
        )

        /** The status dropdown next to [CATEGORY]: open and closed are categories there, so only single statuses are offered. */
        val STATUS_VALUES = QuickFilterDef(
            "status", message("quick.status"), listOf(QuickChoice(message("quick.any"), null)), "Status",
            owns = { it.operator !in CATEGORY_OPERATORS },
        )

        /** The status dropdown of servers without status categories (before OpenProject 18). */
        val STATUS = QuickFilterDef(
            "status", message("quick.status"),
            listOf(
                QuickChoice(message("list.status.open"), Filters.openStatus()),
                QuickChoice(message("list.status.closed"), Filters.closedStatus()),
                QuickChoice(message("list.status.all"), null),
            ),
            "Status",
        )
        val PRIORITY = QuickFilterDef("priority", message("quick.priority"), listOf(QuickChoice(message("quick.any"), null)), "Priority")
        val ASSIGNEE = QuickFilterDef(
            "assignee", message("quick.assignee"),
            listOf(
                QuickChoice(message("quick.anyone"), null),
                QuickChoice(message("filter.me"), FilterSpec("assignee", "=", listOf("me"))),
                QuickChoice(message("quick.unassigned"), FilterSpec("assignee", "!*")),
            ),
            "User",
        )

        /** In the order shown; [CATEGORY] is hidden and [STATUS] used instead where the server has no status categories. */
        val ALL = listOf(PROJECT, TYPE, CATEGORY, STATUS, PRIORITY, ASSIGNEE)

        /** Whether the server knows status categories: its status filter offers their operators. */
        fun hasStatusCategories(metadata: ListMetadata): Boolean =
            metadata.filter("status")?.operators?.keys?.containsAll(listOf("to_do", "in_progress")) == true
    }
}

/** "Type: Bug ▾": shows the current value of a quick filter and lets the user pick another one. */
class QuickFilterLink(
    initialDef: QuickFilterDef,
    private val cs: CoroutineScope,
    private val loadOptions: suspend (elementType: String) -> List<ValueOption>,
    private val onChange: (FilterSpec?) -> Unit,
) : JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)) {

    /** What the dropdown offers; can change with the server (see [QuickFilterDef.STATUS_VALUES]). */
    var def: QuickFilterDef = initialDef
        set(value) {
            if (field == value) return
            field = value
            label.text = value.label
            current = all.filter { it.name == value.name && value.owns(it) }
            render()
        }

    private val label = JBLabel(initialDef.label)
    private val link = ActionLink("") { choose() }.apply { setDropDownLinkIcon() }
    private var all: List<FilterSpec> = emptyList()
    private var current: List<FilterSpec> = emptyList()
    private var options: List<ValueOption>? = null

    /** Loading the values to choose from; further clicks wait for it (a slow server must not stack popups). */
    private var choosing: Job? = null
    private var loadingTitles: Job? = null

    init {
        isOpaque = false
        add(label.apply {
            foreground = UIUtil.getContextHelpForeground()
            border = JBUI.Borders.emptyRight(4)
        })
        add(link)
        render()
    }

    /** Shows the filters named after this quick filter. */
    fun show(filters: List<FilterSpec>) {
        all = filters
        val own = filters.filter { it.name == def.name && def.owns(it) }
        if (own == current && link.text.isNotEmpty()) return
        current = own
        render()
        loadTitles()
    }

    /**
     * Value ids ("12") are shown with their titles once known. The list calls this again after each load, so the titles
     * come once the server answers when it could not be asked before (unreachable, no API token yet).
     */
    fun loadTitles() {
        val elementType = def.elementType ?: return
        if (options != null || loadingTitles?.isActive == true || current.none { filter -> filter.values.any { it != "me" } }) return
        loadingTitles = cs.launch {
            val loaded = runCatchingUnlessCancelled { loadOptions(elementType) }.getOrNull() ?: return@launch
            withContext(Dispatchers.EDT) {
                options = loaded
                render()
            }
        }
    }

    fun text(): String = link.text

    private fun render() {
        link.text = def.selected(current)?.title ?: describe(current)
        link.toolTipText = "${def.label} ${link.text}"
    }

    private fun describe(filters: List<FilterSpec>): String = filters.joinToString("; ") { filter ->
        val values = filter.values.joinToString(", ") { value ->
            options?.firstOrNull { it.id == value }?.title ?: if (value == "me") OpenProjectBundle.message("filter.me") else "#$value"
        }
        val text = if (filter.operator == "=") values else "${Labels.operator(filter.operator)} $values".trim()
        text.ifEmpty { Labels.operator(filter.operator) }
    }.let { if (it.length > 40) it.take(37) + "…" else it }

    private fun choose() {
        if (choosing?.isActive == true) return
        val def = def
        choosing = cs.launch {
            val loaded = if (def.elementType == null) emptyList() else try {
                loadOptions(def.elementType)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            withContext(Dispatchers.EDT) {
                options = loaded
                val specialIds = def.specials.flatMap { it.filter?.values.orEmpty() }.toSet()
                val choices = def.specials + loaded.filter { it.id !in specialIds }.map(def::valueChoice)
                val selected = def.selected(current) ?: choices.firstOrNull { current.singleOrNull() == it.filter }
                JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
                    .setRenderer(swatchListRenderer<QuickChoice>({ it.title }, { it.color }))
                    .setNamerForFiltering { it.title }
                    .also { builder -> selected?.let { builder.setSelectedValue(it, true) } }
                    .setItemChosenCallback { choice ->
                        // "Any" while the other dropdown of the same filter sets it: nothing to change.
                        if (choice == selected && choice.filter == null) return@setItemChosenCallback
                        current = listOfNotNull(choice.filter)
                        render()
                        onChange(choice.filter)
                    }
                    .createPopup()
                    .showUnderneathOf(link)
            }
        }
    }
}
