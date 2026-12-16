package com.github.jpmand.openproject.idea.ui.common

import com.intellij.ide.BrowserUtil
import com.intellij.ui.HyperlinkAdapter
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent

/**
 * Read-only view of server-rendered HTML (descriptions, comments, activity details). Links to work packages of
 * the same server are handed to [openWorkPackage], links to its attachments to [openAttachment]; everything else
 * opens in the browser.
 */
class HtmlView(
    private val baseUrl: () -> String?,
    private val openAttachment: ((Long) -> Unit)? = null,
    private val openWorkPackage: (Long) -> Unit,
) : JEditorPane() {

    init {
        editorKit = HTMLEditorKitBuilder().withWordWrapViewFactory().build()
        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        putClientProperty(HONOR_DISPLAY_PROPERTIES, true)
        font = UIUtil.getLabelFont()
        addHyperlinkListener(object : HyperlinkAdapter() {
            override fun hyperlinkActivated(e: HyperlinkEvent) {
                open(e.description ?: e.url?.toString() ?: return)
            }
        })
    }

    fun setHtml(html: String?) {
        text = "<html><head><style>$CSS</style></head><body>${workPackageMacrosAsLinks(html.orEmpty(), baseUrl())}</body></html>"
        caretPosition = 0
    }

    private fun open(href: String) {
        val base = baseUrl()
        val absolute = when {
            href.startsWith("/") && base != null -> base.substringBefore("://") + "://" + base.substringAfter("://").substringBefore('/') + href
            else -> href
        }
        workPackageId(absolute, base)?.let { return openWorkPackage(it) }
        openAttachment?.let { open -> attachmentId(absolute, base)?.let { return open(it) } }
        BrowserUtil.browse(absolute)
    }

    companion object {
        /** OpenProject's markup classes (op-uc-*) carry no styles here; keep lists and paragraphs readable. */
        private const val CSS = "ul { margin-left: 18px; list-style-type: disc; } ol { margin-left: 18px; } " +
            "p { margin-top: 2px; margin-bottom: 6px; } pre, code { font-family: monospace; }"

        private val workPackageLink = Regex("""/work_packages/(\d+)(?:[/?#].*)?$""")

        /** API (`/api/v3/attachments/12/content`) and web (`/attachments/12/notes.txt`) links of an attachment. */
        private val attachmentLink = Regex("""^(?:/api/v3)?/attachments/(\d+)(?:[/?#].*)?$""")

        /** `##12` and `###12` in the markup: an element the web client fills in, with nothing in it for other clients. */
        private val workPackageMacro = Regex(
            """<opce-macro-wp-quickinfo\b([^>]*?)/?>(?:\s*</opce-macro-wp-quickinfo>)?""",
            RegexOption.IGNORE_CASE,
        )
        private val dataAttribute = Regex("""\bdata-([a-z-]+)\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)

        /**
         * Replaces the work package macros (`##12`, `###12`) with links showing the work package id ("#12", or the
         * project-based id such as "PROJ-12" of OpenProject 18), which open the work package in a tab.
         */
        fun workPackageMacrosAsLinks(html: String, baseUrl: String?): String = workPackageMacro.replace(html) { match ->
            val data = dataAttribute.findAll(match.groupValues[1]).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
            val id = data["id"]?.toLongOrNull() ?: return@replace match.value
            val displayId = data["display-id"]?.takeIf { it.isNotBlank() } ?: id.toString()
            val label = if (displayId.all(Char::isDigit)) "#$displayId" else displayId
            """<a href="${baseUrl.orEmpty()}/work_packages/$id" class="issue work_package">$label</a>"""
        }

        fun attachmentId(url: String, baseUrl: String?): Long? {
            if (baseUrl == null || !url.startsWith(baseUrl)) return null
            return attachmentLink.find(url.removePrefix(baseUrl))?.groupValues?.get(1)?.toLongOrNull()
        }

        fun workPackageId(url: String, baseUrl: String?): Long? {
            if (baseUrl == null || !url.startsWith(baseUrl)) return null
            return workPackageLink.find(url.removePrefix(baseUrl))?.groupValues?.get(1)?.toLongOrNull()
        }
    }
}
