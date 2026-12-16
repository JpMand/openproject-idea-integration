package com.github.jpmand.openproject.idea.ui.detail

import com.github.jpmand.openproject.idea.OpenProjectBundle
import com.github.jpmand.openproject.idea.api.hal.HalLink
import com.github.jpmand.openproject.idea.ui.common.LabelBadges
import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.WrapLayout
import org.jetbrains.annotations.TestOnly
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/**
 * The labels of a work package (OpenProject 18) as badges that wrap onto more lines. Where the labels can be changed,
 * each badge has a remove button and "Add label" offers the existing labels or creates a new one.
 */
class LabelsRow(
    /** Opens the label chooser under the anchor. */
    private val onAdd: (anchor: JComponent) -> Unit,
    /** Removes a label of the work package. */
    private val onRemove: (HalLink) -> Unit,
) : JPanel(WrapLayout(FlowLayout.LEFT, 0, JBUI.scale(2))) {

    private val addLink = ActionLink(OpenProjectBundle.message("detail.labels.add")) { onAdd(it.source as JComponent) }.apply {
        icon = AllIcons.General.Add
    }

    init {
        isOpaque = false
        isVisible = false
    }

    /**
     * Shows [labels]; [editable]: they can be changed. Hidden when there is nothing to show or change, e.g. on servers
     * without labels.
     */
    fun show(labels: List<HalLink>, editable: Boolean) {
        removeAll()
        labels.forEach { label ->
            val name = label.title ?: return@forEach
            add(LabelBadges.badge(name).apply {
                if (editable) {
                    icon = AllIcons.Actions.Close
                    horizontalTextPosition = SwingConstants.LEFT
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = OpenProjectBundle.message("detail.labels.remove", name)
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(e: MouseEvent) {
                            if (SwingUtilities.isLeftMouseButton(e)) onRemove(label)
                        }
                    })
                }
            })
            add(javax.swing.Box.createHorizontalStrut(JBUI.scale(4)))
        }
        if (editable) add(addLink)
        isVisible = componentCount > 0
        revalidate()
        repaint()
    }

    @TestOnly
    internal fun labelTexts(): List<String> = components.filterIsInstance<JBLabel>().map { it.text }
}

/** What happens when the user confirms the label chooser. */
sealed interface LabelChoice {
    data class Existing(val label: HalLink) : LabelChoice
    data class New(val name: String) : LabelChoice

    companion object {
        /**
         * What Enter does with [text] typed: adds the label of that name, else (when not empty) creates it. [labels] are all
         * labels, also those the work package has; a name it already has gives null.
         */
        fun of(text: String, labels: List<HalLink>, assigned: Set<String>): LabelChoice? {
            val name = text.trim()
            if (name.isEmpty()) return null
            val existing = labels.firstOrNull { it.title.equals(name, ignoreCase = true) }
            return when {
                existing == null -> New(name)
                existing.href in assigned -> null
                else -> Existing(existing)
            }
        }

        /** The labels offered for [text]: those not [assigned] whose names contain it. */
        fun matching(text: String, labels: List<HalLink>, assigned: Set<String>): List<HalLink> =
            labels.filter { it.href !in assigned && it.title.orEmpty().contains(text.trim(), ignoreCase = true) }
    }
}

/**
 * A popup to add a label: a search field over the existing labels, Enter or a click adds one. A name that no label has
 * creates a new label; a hint below says so before.
 */
object LabelChooser {
    fun show(anchor: JComponent, labels: List<HalLink>, assigned: Set<String>, onChosen: (LabelChoice) -> Unit) {
        val field = SearchTextField(false).apply { textEditor.emptyText.text = OpenProjectBundle.message("detail.labels.search") }
        val model = DefaultListModel<HalLink>()
        val list = JBList(model).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            visibleRowCount = 8
            cellRenderer = com.intellij.ui.SimpleListCellRenderer.create("") { it.title.orEmpty() }
        }
        val hint = JBLabel().apply {
            foreground = UIUtil.getContextHelpForeground()
            border = JBUI.Borders.empty(4, 6)
        }
        lateinit var popup: JBPopup
        fun choose(choice: LabelChoice?) {
            if (choice == null) return
            popup.closeOk(null)
            onChosen(choice)
        }
        fun update() {
            val text = field.text
            model.clear()
            LabelChoice.matching(text, labels, assigned).forEach(model::addElement)
            hint.text = when (val choice = LabelChoice.of(text, labels, assigned)) {
                is LabelChoice.New -> OpenProjectBundle.message("detail.labels.create.hint", choice.name)
                is LabelChoice.Existing -> OpenProjectBundle.message("detail.labels.add.hint", choice.label.title.orEmpty())
                null -> if (text.isBlank()) OpenProjectBundle.message("detail.labels.empty.hint") else OpenProjectBundle.message("detail.labels.assigned.hint")
            }
        }
        field.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = update()
        })
        field.textEditor.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> {
                        e.consume()
                        choose(list.selectedValue?.let(LabelChoice::Existing) ?: LabelChoice.of(field.text, labels, assigned))
                    }
                    KeyEvent.VK_DOWN, KeyEvent.VK_UP -> if (model.size() > 0) {
                        e.consume()
                        val step = if (e.keyCode == KeyEvent.VK_DOWN) 1 else -1
                        list.selectedIndex = (list.selectedIndex + step).coerceIn(0, model.size() - 1)
                        list.ensureIndexIsVisible(list.selectedIndex)
                    }
                }
            }
        })
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e)) list.selectedValue?.let { choose(LabelChoice.Existing(it)) }
            }
        })
        update()
        val panel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4)
            add(field, BorderLayout.NORTH)
            add(JBScrollPane(list).apply { preferredSize = JBUI.size(260, 180) }, BorderLayout.CENTER)
            add(hint, BorderLayout.SOUTH)
        }
        popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, field.textEditor)
            .setRequestFocus(true)
            .setFocusable(true)
            .setCancelOnClickOutside(true)
            .setTitle(OpenProjectBundle.message("detail.labels.add"))
            .createPopup()
        popup.showUnderneathOf(anchor)
    }
}
