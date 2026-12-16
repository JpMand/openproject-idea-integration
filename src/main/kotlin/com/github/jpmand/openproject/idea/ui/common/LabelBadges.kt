package com.github.jpmand.openproject.idea.ui.common

import com.github.jpmand.openproject.idea.api.model.WorkPackage
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints

/**
 * Work package labels (OpenProject 18) as rounded badges. Labels have no color of their own, so all badges share a
 * neutral one. In a table cell they are drawn side by side as far as the column allows, the rest hidden, truncated with
 * a suffix "… (3)" indicanting total number of labels; in the work package page each label is a [StatusBadge] of
 * [BACKGROUND] and they wrap onto more lines.
 */
object LabelBadges {
    val BACKGROUND: Color = JBColor(Color(0xE3E6EB), Color(0x45494F))

    /** Space between two badges, and between a badge's edge and its text (unscaled). */
    private const val GAP = 4
    private const val PADDING = 6

    /** The names of the labels of [workPackage], hidden values left out. */
    fun names(workPackage: WorkPackage): List<String> = workPackage.links.visible("labels").mapNotNull { it.title?.takeIf(String::isNotBlank) }

    /** The text after the badges that do not fit: "… (3)". */
    fun overflowText(labelCount: Int): String = "… ($labelCount)"

    /**
     * How many of the badges, [widths] wide, fit into [available] pixels with [gap] between them: all of them, or as
     * many as leave room for the [overflow] text of the hidden ones. At least the overflow text is shown (0 badges).
     */
    fun fit(widths: List<Int>, available: Int, gap: Int, overflow: (hidden: Int) -> Int): Int {
        fun widthOf(count: Int) = widths.take(count).sum() + gap * (count - 1).coerceAtLeast(0)
        if (widthOf(widths.size) <= available) return widths.size
        for (count in widths.size - 1 downTo 1) {
            if (widthOf(count) + gap + overflow(widths.size - count) <= available) return count
        }
        return 0
    }

    /**
     * Paints [names] as badges from [x] in a cell [height] pixels high, at most [available] pixels wide, the hidden ones
     * as "… (n)" in [overflowColor].
     */
    fun paint(g: Graphics, names: List<String>, x: Int, height: Int, available: Int, metrics: FontMetrics, overflowColor: Color) {
        if (names.isEmpty()) return
        val padding = JBUI.scale(PADDING)
        val gap = JBUI.scale(GAP)
        val widths = names.map { metrics.stringWidth(it) + 2 * padding }
        val shown = fit(widths, available, gap) { metrics.stringWidth(overflowText(it)) }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            UIUtil.applyRenderingHints(g2)
            g2.font = metrics.font
            val y = JBUI.scale(1)
            val baseline = (height - metrics.height) / 2 + metrics.ascent
            val arc = JBUI.scale(10)
            var left = x
            for (index in 0 until shown) {
                g2.color = BACKGROUND
                g2.fillRoundRect(left, y, widths[index], height - 2 * y, arc, arc)
                g2.color = StatusColors.textOn(BACKGROUND)
                g2.drawString(names[index], left + padding, baseline)
                left += widths[index] + gap
            }
            if (shown < names.size) {
                g2.color = overflowColor
                g2.drawString(overflowText(names.size), left, baseline)
            }
        } finally {
            g2.dispose()
        }
    }

    /** A badge of one label in the work package page. */
    fun badge(name: String): StatusBadge = StatusBadge(name, BACKGROUND)
}
