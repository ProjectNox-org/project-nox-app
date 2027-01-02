package eu.kanade.tachiyomi.extension.novel.runtime

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/**
 * Handle-based DOM store backed by Jsoup.
 *
 * Each parsed [Document] and every [Element] / [TextNode] selected from it
 * receives a stable integer handle.  The JavaScript cheerio module operates
 * exclusively on these handles, delegating all DOM traversal to the native
 * side where Jsoup preserves the full tree structure.
 *
 * Thread-safety: instances are **not** thread-safe.  Each [NovelJsRuntime]
 * owns its own store and all calls happen on the dedicated runtime thread.
 */
class NovelJsDomStore {

    private var nextHandle = 1
    private val nodes = LinkedHashMap<Int, Node>(256, 0.75f, true)
    private val nodeToHandle = java.util.IdentityHashMap<Node, Int>(256)

    /** Per-document handle bookkeeping, oldest parsed document first. */
    private val documents = LinkedHashMap<Document, DocumentHandles>()

    private class DocumentHandles(val rootHandle: Int) {
        val handles = LinkedHashSet<Int>()
    }

    // ------------------------------------------------------------------
    // Document lifecycle
    // ------------------------------------------------------------------

    /**
     * Parse [html] and return the handle of the full document root.
     *
     * Plugins (via cheerio) commonly read `<meta>` and embedded JSON state
     * from `<head>`. Returning `<body>` here hides those nodes and causes
     * silent data loss in parseNovel/chapters flows.
     */
    fun loadDocument(html: String): Int = loadDocument(html, xmlMode = false)

    fun loadDocument(html: String, xmlMode: Boolean): Int {
        val hasPrefix = html.startsWith(XML_MODE_PREFIX)
        val useXml = xmlMode || hasPrefix
        val cleanHtml = if (hasPrefix) html.removePrefix(XML_MODE_PREFIX) else html
        val doc: Document = if (useXml) {
            Jsoup.parse(cleanHtml, "", Parser.xmlParser())
        } else {
            Jsoup.parse(cleanHtml)
        }
        // Bound how many whole documents stay pinned in memory.
        while (documents.size >= MAX_DOCUMENTS) {
            val oldest = documents.keys.firstOrNull() ?: break
            releaseDocument(oldest)
        }
        return assignHandle(doc)
    }

    // ------------------------------------------------------------------
    // CSS selectors
    // ------------------------------------------------------------------

    fun select(handle: Int, selector: String): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        return el.select(selector).map { assignHandle(it) }.toIntArray()
    }

    // ------------------------------------------------------------------
    // Tree traversal
    // ------------------------------------------------------------------

    /** Returns parent handle or -1. */
    fun parent(handle: Int): Int {
        val node = nodes[handle] ?: return -1
        val p = node.parent() ?: return -1
        if (p is Document) return -1
        // The root handle points at <body>; its Jsoup parent is <html> which
        // should be invisible to plugins.  Return -1 when the parent's own
        // parent is the Document (i.e. parent is <html>).
        if (p.parentNode() is Document && (p as? Element)?.tagName()?.equals("html", ignoreCase = true) == true) return -1
        return assignHandle(p)
    }

    fun children(handle: Int, selector: String?): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        val kids = el.children()
        return if (selector.isNullOrBlank()) {
            kids.map { assignHandle(it) }.toIntArray()
        } else {
            kids.filter { it.`is`(selector) }.map { assignHandle(it) }.toIntArray()
        }
    }

    fun next(handle: Int, selector: String?): Int {
        val el = elementOrNull(handle) ?: return -1
        if (selector.isNullOrBlank()) {
            val n = el.nextElementSibling() ?: return -1
            return assignHandle(n)
        }
        var cur = el.nextElementSibling()
        while (cur != null) {
            if (cur.`is`(selector)) return assignHandle(cur)
            cur = cur.nextElementSibling()
        }
        return -1
    }

    fun nextAll(handle: Int, selector: String?): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        val result = mutableListOf<Int>()
        var cur = el.nextElementSibling()
        while (cur != null) {
            if (selector.isNullOrBlank() || cur.`is`(selector)) {
                result += assignHandle(cur)
            }
            cur = cur.nextElementSibling()
        }
        return result.toIntArray()
    }

    fun prev(handle: Int, selector: String?): Int {
        val el = elementOrNull(handle) ?: return -1
        if (selector.isNullOrBlank()) {
            val p = el.previousElementSibling() ?: return -1
            return assignHandle(p)
        }
        var cur = el.previousElementSibling()
        while (cur != null) {
            if (cur.`is`(selector)) return assignHandle(cur)
            cur = cur.previousElementSibling()
        }
        return -1
    }

    fun prevAll(handle: Int, selector: String?): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        val result = mutableListOf<Int>()
        var cur = el.previousElementSibling()
        while (cur != null) {
            if (selector.isNullOrBlank() || cur.`is`(selector)) {
                result += assignHandle(cur)
            }
            cur = cur.previousElementSibling()
        }
        return result.toIntArray()
    }

    fun siblings(handle: Int, selector: String?): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        val parent = el.parent() ?: return IntArray(0)
        return parent.children()
            .filter { it !== el && (selector.isNullOrBlank() || it.`is`(selector)) }
            .map { assignHandle(it) }
            .toIntArray()
    }

    fun closest(handle: Int, selector: String): Int {
        var cur: Element? = elementOrNull(handle) ?: return -1
        while (cur != null && cur !is Document) {
            if (cur.`is`(selector)) return assignHandle(cur)
            val p = cur.parent()
            cur = if (p is Element && p !is Document) p else null
        }
        return -1
    }

    /** Returns handles for all child nodes including [TextNode]s. */
    fun contents(handle: Int): IntArray {
        val el = elementOrNull(handle) ?: return IntArray(0)
        return el.childNodes().map { assignHandle(it) }.toIntArray()
    }

    // ------------------------------------------------------------------
    // Predicates
    // ------------------------------------------------------------------

    fun matches(handle: Int, selector: String): Boolean {
        val el = elementOrNull(handle) ?: return false
        return el.`is`(selector)
    }

    fun has(handle: Int, selector: String): Boolean {
        val el = elementOrNull(handle) ?: return false
        return el.select(selector).isNotEmpty()
    }

    fun not(handle: Int, selector: String): IntArray {
        // Operates on a single element; returns it if it does NOT match selector.
        val el = elementOrNull(handle) ?: return IntArray(0)
        return if (!el.`is`(selector)) intArrayOf(handle) else IntArray(0)
    }

    // ------------------------------------------------------------------
    // Content accessors
    // ------------------------------------------------------------------

    fun getHtml(handle: Int): String {
        val node = nodes[handle] ?: return ""
        return when (node) {
            is Element -> {
                val tagName = node.tagName().lowercase()
                if (tagName == "script" || tagName == "style") node.data() else node.html()
            }
            is TextNode -> node.wholeText
            else -> ""
        }
    }

    fun getOuterHtml(handle: Int): String {
        val node = nodes[handle] ?: return ""
        return when (node) {
            is Element -> node.outerHtml()
            is TextNode -> node.wholeText
            else -> ""
        }
    }

    fun getXml(handle: Int): String {
        val node = nodes[handle] ?: return ""
        return when (node) {
            is org.jsoup.nodes.Document -> {
                val original = node.outputSettings().clone()
                node.outputSettings()
                    .syntax(org.jsoup.nodes.Document.OutputSettings.Syntax.xml)
                    .escapeMode(org.jsoup.nodes.Entities.EscapeMode.xhtml)
                val result = node.html()
                node.outputSettings(original)
                result
            }
            is Element -> {
                val doc = node.ownerDocument()
                val original = doc?.outputSettings()?.clone()
                doc?.outputSettings()
                    ?.syntax(org.jsoup.nodes.Document.OutputSettings.Syntax.xml)
                    ?.escapeMode(org.jsoup.nodes.Entities.EscapeMode.xhtml)
                val result = node.outerHtml()
                if (doc != null && original != null) {
                    doc.outputSettings(original)
                }
                result
            }
            is TextNode -> node.wholeText
            else -> ""
        }
    }

    fun getText(handle: Int): String {
        val node = nodes[handle] ?: return ""
        return when (node) {
            is Element -> {
                val tagName = node.tagName().lowercase()
                // Cheerio parity: cheerio .text() concatenates raw text nodes without
                // inserting whitespace between elements. Jsoup Element.text() normalizes
                // and inserts spaces, which changes regex matches in plugins (e.g.
                // WTR-Lab chapter count parsing). Use wholeText() to match cheerio.
                if (tagName == "script" || tagName == "style") node.data() else node.wholeText()
            }
            is TextNode -> node.wholeText
            else -> ""
        }
    }

    fun getAttr(handle: Int, name: String): String? {
        val el = elementOrNull(handle) ?: return null
        if (!el.hasAttr(name)) return null
        return el.attr(name)
    }

    fun setAttr(handle: Int, name: String, value: String) {
        val el = elementOrNull(handle) ?: return
        el.attr(name, value)
    }

    fun removeAttr(handle: Int, name: String) {
        val el = elementOrNull(handle) ?: return
        el.removeAttr(name)
    }

    fun getAllAttrs(handle: Int): Map<String, String> {
        val el = elementOrNull(handle) ?: return emptyMap()
        return el.attributes().associate { it.key to it.value }
    }

    fun hasClass(handle: Int, className: String): Boolean {
        val el = elementOrNull(handle) ?: return false
        return el.hasClass(className)
    }

    fun getData(handle: Int, key: String): String? {
        return getAttr(handle, "data-$key")
    }

    fun getVal(handle: Int): String? {
        val el = elementOrNull(handle) ?: return null
        return el.`val`()
    }

    fun getTagName(handle: Int): String {
        val el = elementOrNull(handle) ?: return ""
        return el.tagName()
    }

    fun isTextNode(handle: Int): Boolean {
        return nodes[handle] is TextNode
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    fun replaceWith(handle: Int, newHtml: String) {
        val node = nodes[handle] ?: return
        if (newHtml.isEmpty()) {
            node.remove()
            return
        }
        if (!newHtml.contains('<') && !newHtml.contains('&')) {
            node.before(TextNode(newHtml))
            node.remove()
            return
        }
        val parsed = Jsoup.parseBodyFragment(newHtml).body().childNodes()
        if (parsed.isEmpty()) {
            node.remove()
        } else {
            val parent = node.parentNode() ?: return
            if (parent.childNodes().indexOf(node) < 0) return
            // Insert in forward order since node.before() places each node immediately before node.
            parsed.forEach { newNode ->
                node.before(newNode.clone())
            }
            node.remove()
        }
    }

    fun before(handle: Int, html: String) {
        val node = nodes[handle] ?: return
        if (html.isEmpty()) return
        if (!html.contains('<') && !html.contains('&')) {
            node.before(TextNode(html))
        } else {
            node.before(html)
        }
    }

    fun after(handle: Int, html: String) {
        val node = nodes[handle] ?: return
        if (html.isEmpty()) return
        if (!html.contains('<') && !html.contains('&')) {
            node.after(TextNode(html))
        } else {
            node.after(html)
        }
    }

    fun append(handle: Int, html: String) {
        val el = elementOrNull(handle) ?: return
        if (html.isEmpty()) return
        if (!html.contains('<') && !html.contains('&')) {
            el.appendChild(TextNode(html))
        } else {
            el.append(html)
        }
    }

    fun prepend(handle: Int, html: String) {
        val el = elementOrNull(handle) ?: return
        if (html.isEmpty()) return
        if (!html.contains('<') && !html.contains('&')) {
            el.prependChild(TextNode(html))
        } else {
            el.prepend(html)
        }
    }

    fun empty(handle: Int) {
        val el = elementOrNull(handle) ?: return
        el.empty()
    }

    fun remove(handle: Int) {
        val node = nodes[handle] ?: return
        node.remove()
    }

    fun addClass(handle: Int, className: String) {
        val el = elementOrNull(handle) ?: return
        el.addClass(className)
    }

    fun removeClass(handle: Int, className: String) {
        val el = elementOrNull(handle) ?: return
        el.removeClass(className)
    }

    // ------------------------------------------------------------------
    // Handle management
    // ------------------------------------------------------------------

    fun release(handle: Int) {
        val removed = nodes.remove(handle) ?: return
        nodeToHandle.remove(removed)
        documentHandlesFor(removed)?.handles?.remove(handle)
    }

    fun releaseAll() {
        nodes.clear()
        nodeToHandle.clear()
        documents.clear()
        nextHandle = 1
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun assignHandle(node: Node): Int {
        nodeToHandle[node]?.let { existing ->
            // Touch LinkedHashMap entry to maintain access-order LRU
            if (nodes[existing] === node) return existing
            nodeToHandle.remove(node)
        }
        val h = nextHandle++
        nodes[h] = node
        nodeToHandle[node] = h

        val doc = node.root() as? Document
        if (doc != null) {
            val state = documents.getOrPut(doc) { DocumentHandles(h) }
            state.handles.add(h)
            // Cap handles pinned by a single document: drop its oldest handles first,
            // but never the document root handle itself.
            while (state.handles.size > MAX_HANDLES_PER_DOCUMENT) {
                val oldest = state.handles.firstOrNull { it != state.rootHandle } ?: break
                state.handles.remove(oldest)
                nodes.remove(oldest)?.let { nodeToHandle.remove(it) }
            }
            // Cap the number of documents itself (each document pins its whole tree).
            while (documents.size > MAX_DOCUMENTS) {
                val oldestDoc = documents.keys.firstOrNull() ?: break
                releaseDocument(oldestDoc)
            }
        }

        evictIfNeeded()
        return h
    }

    private fun documentHandlesFor(node: Node): DocumentHandles? {
        val doc = node.root() as? Document ?: return null
        return documents[doc]
    }

    private fun releaseDocument(doc: Document) {
        val state = documents.remove(doc) ?: return
        state.handles.forEach { handle ->
            nodes.remove(handle)?.let { nodeToHandle.remove(it) }
        }
        state.handles.clear()
    }

    private fun elementOrNull(handle: Int): Element? {
        return nodes[handle] as? Element
    }

    private fun evictIfNeeded() {
        if (nodes.size <= MAX_HANDLES) return
        // Remove oldest entries (LRU order from LinkedHashMap access-order).
        val iterator = nodes.iterator()
        val toRemove = nodes.size - MAX_HANDLES
        var removed = 0
        while (iterator.hasNext() && removed < toRemove) {
            val entry = iterator.next()
            nodeToHandle.remove(entry.value)
            documentHandlesFor(entry.value)?.handles?.remove(entry.key)
            iterator.remove()
            removed++
        }
    }

    companion object {
        const val XML_MODE_PREFIX = "\u0000__NOX_XML__\u0000"
        private const val MAX_HANDLES = 50_000
        private const val MAX_HANDLES_PER_DOCUMENT = 5_000
        private const val MAX_DOCUMENTS = 4
    }
}
