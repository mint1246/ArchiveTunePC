/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.lyrics

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.DocumentType
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI
import kotlin.math.round

data class HtmlTextBlock(
    val index: Int,
    val text: String,
    val prevHeading: String,
    val tag: String,
    val lineCount: Int,
    val avgLineWidth: Double,
    val linkRatio: Double,
    val dupLineRatio: Double,
    val charCount: Int,
)

data class HtmlPageBlocks(
    val pageTitle: String,
    val urlHost: String,
    val blocks: List<HtmlTextBlock>,
)

data class HtmlPageLink(
    val text: String,
    val href: String,
)

/**
 * Deterministic HTML-to-Blocks cleaner matching our fine-tuned mmBERT block extractor's exact
 * training representation. Intentionally omits CSS class/id names from model inputs so the
 * classifier generalizes to unseen websites and layouts.
 */
object HtmlLyricsBlocks {
    private val STRIP_TAGS = setOf(
        "script", "style", "noscript", "svg", "iframe", "canvas", "template",
        "head", "form", "input", "button", "select", "option", "textarea",
        "nav", "footer", "aside", "menu", "dialog", "audio", "video", "picture", "source",
    )
    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val BLOCK_TAGS = setOf(
        "p", "div", "section", "article", "main", "blockquote", "pre",
        "td", "th", "li", "dd", "dt", "figcaption",
    )
    private val INLINE_TAGS = setOf(
        "span", "a", "em", "strong", "b", "i", "ruby", "rb", "rt", "small", "mark", "font",
    )
    private val WHITESPACE_RE = Regex("""[ \t\r\u000C\u000B]+""")
    private val MULTI_NL_RE = Regex("""\n{3,}""")
    private val NON_ALNUM_RE = Regex("""[\s\p{P}\p{S}_]+""")

    private data class RawItem(
        val parentIdentity: Int,
        val tag: String,
        val styleSig: String,
        val heading: String,
        val text: String,
        val linkChars: Int,
        val isBreak: Boolean,
    )

    private data class MergedItem(
        val tag: String,
        val styleSig: String,
        val heading: String,
        val text: String,
        val linkChars: Int,
    )

    fun extract(
        html: String,
        url: String = "",
        maxBlocks: Int = 48,
        minChars: Int = 24,
    ): HtmlPageBlocks {
        val doc = Jsoup.parse(html, url)

        val titleParts = mutableListOf<String>()
        doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.takeIf(String::isNotEmpty)?.let(titleParts::add)
        doc.title().trim().takeIf { it.isNotEmpty() && it !in titleParts }?.let(titleParts::add)
        doc.selectFirst("h1")?.text()?.let { WHITESPACE_RE.replace(it, " ").trim() }
            ?.takeIf { it.isNotEmpty() && it !in titleParts }?.let(titleParts::add)
        val pageTitle = titleParts.take(2).joinToString(" | ").take(180)
        val urlHost = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
            .lowercase().removePrefix("www.")

        for (tag in STRIP_TAGS) {
            doc.select(tag).remove()
        }

        val root: Element = doc.body()
        val rawItems = mutableListOf<RawItem>()
        var currentHeading = ""

        fun visit(node: Element) {
            val name = node.normalName()
            if (name in STRIP_TAGS) return
            if (name in HEADING_TAGS) {
                val ht = WHITESPACE_RE.replace(node.text(), " ").trim()
                if (ht.isNotEmpty()) {
                    currentHeading = ht.take(100)
                    rawItems += RawItem(0, "__break__", "", currentHeading, "", 0, true)
                }
                return
            }
            if (name == "hr") {
                rawItems += RawItem(0, "__break__", "", currentHeading, "", 0, true)
                return
            }
            if (name in BLOCK_TAGS && (name == "pre" || !hasBlockChildren(node))) {
                val (text, linkChars) = extractInlineTextAndLinkChars(node)
                if (text.isNotEmpty()) {
                    val parent = node.parent() ?: root
                    val sig = "${styleSignature(parent)}>${styleSignature(node)}"
                    rawItems += RawItem(
                        parentIdentity = System.identityHashCode(parent),
                        tag = name,
                        styleSig = sig,
                        heading = currentHeading,
                        text = text,
                        linkChars = linkChars,
                        isBreak = false,
                    )
                }
                return
            }

            val looseParts = StringBuilder()
            var looseLinkChars = 0

            fun flushLoose() {
                if (looseParts.isNotEmpty()) {
                    val text = normalizeBlockText(looseParts.toString())
                    if (text.length >= 12) {
                        rawItems += RawItem(
                            parentIdentity = System.identityHashCode(node),
                            tag = name,
                            styleSig = styleSignature(node),
                            heading = currentHeading,
                            text = text,
                            linkChars = looseLinkChars,
                            isBreak = false,
                        )
                    }
                    looseParts.setLength(0)
                    looseLinkChars = 0
                }
            }

            for (child in node.childNodes()) {
                when (child) {
                    is Comment, is DocumentType -> continue
                    is TextNode -> {
                        val s = child.wholeText
                        if (s.isNotBlank()) looseParts.append(s)
                    }
                    is Element -> {
                        val cname = child.normalName()
                        if (cname in STRIP_TAGS) continue
                        if (cname == "br") {
                            looseParts.append('\n')
                        } else if (cname in INLINE_TAGS) {
                            if (hasBlockChildren(child)) {
                                flushLoose()
                                visit(child)
                            } else {
                                val (ct, cl) = extractInlineTextAndLinkChars(child)
                                if (ct.isNotEmpty()) {
                                    looseParts.append(ct).append(' ')
                                    looseLinkChars += cl
                                }
                            }
                        } else {
                            flushLoose()
                            visit(child)
                        }
                    }
                }
            }
            flushLoose()
        }

        visit(root)

        val merged = mutableListOf<MergedItem>()
        var prevKey: List<Any>? = null
        for (item in rawItems) {
            if (item.isBreak || item.text.isEmpty()) {
                prevKey = null
                continue
            }
            val key = if (item.tag == "p" || item.tag == "div") {
                listOf(item.parentIdentity, item.tag, item.heading, item.styleSig)
            } else {
                null
            }
            if (key != null && key == prevKey && merged.isNotEmpty() && merged.last().text.length + item.text.length < 6000) {
                val prev = merged.last()
                val sep = if (item.tag == "p") "\n\n" else "\n"
                merged[merged.lastIndex] = prev.copy(
                    text = prev.text + sep + item.text,
                    linkChars = prev.linkChars + item.linkChars,
                )
            } else {
                merged += MergedItem(item.tag, item.styleSig, item.heading, item.text, item.linkChars)
                prevKey = key
            }
        }

        val blocks = mutableListOf<HtmlTextBlock>()
        val seen = HashSet<String>()
        for (item in merged) {
            if (item.text.length < minChars) continue
            val dedupKey = item.text.take(300)
            if (!seen.add(dedupKey)) continue
            val stats = computeTextStats(item.text, item.linkChars)
            blocks += HtmlTextBlock(
                index = blocks.size,
                text = item.text,
                prevHeading = item.heading,
                tag = item.tag,
                lineCount = stats.lineCount,
                avgLineWidth = round(stats.avgLineWidth * 10.0) / 10.0,
                linkRatio = round(stats.linkRatio * 100.0) / 100.0,
                dupLineRatio = round(stats.dupLineRatio * 100.0) / 100.0,
                charCount = item.text.length,
            )
            if (blocks.size >= maxBlocks) break
        }
        return HtmlPageBlocks(pageTitle = pageTitle, urlHost = urlHost, blocks = blocks)
    }

    /** Formats a single candidate block identically to the mmBERT training format. */
    fun formatModelInput(
        artist: String,
        title: String,
        pageTitle: String,
        urlHost: String,
        block: HtmlTextBlock,
        headChars: Int = 700,
        tailChars: Int = 280,
    ): String {
        val text = if (block.text.length > headChars + tailChars + 20) {
            block.text.take(headChars).trimEnd() + "\n...\n" + block.text.takeLast(tailChars).trimStart()
        } else {
            block.text
        }
        val heading = block.prevHeading.trim().ifEmpty { "-" }
        return buildString {
            append("Song: ").append(artist.trim()).append(" - ").append(title.trim()).append('\n')
            append("Page: ").append(pageTitle.trim()).append(" | ").append(urlHost.trim()).append('\n')
            append("Heading: ").append(heading).append('\n')
            append("Stats: tag=").append(block.tag)
                .append(" lines=").append(block.lineCount)
                .append(" width=").append("%.1f".format(java.util.Locale.US, block.avgLineWidth))
                .append(" links=").append("%.2f".format(java.util.Locale.US, block.linkRatio))
                .append(" repeat=").append("%.2f".format(java.util.Locale.US, block.dupLineRatio))
                .append('\n')
            append("Block:\n").append(text)
        }
    }

    /**
     * Splits a block into line-level windows bounded by both [maxLinesPerWindow] and
     * [maxCharsPerWindow] so `mmbert-lyrics-line-v4` stays inside its high-recall operating
     * window on long songs (even without `[Verse]`/`[Chorus]` headers) without dropping lines.
     */
    fun formatLineWindows(
        artist: String,
        title: String,
        pageTitle: String,
        urlHost: String,
        block: HtmlTextBlock,
        maxLinesPerWindow: Int = 8,
        maxCharsPerWindow: Int = 360,
    ): List<String> {
        val nonEmptyLines = block.text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (nonEmptyLines.isEmpty()) return emptyList()
        val heading = block.prevHeading.trim().ifEmpty { "-" }
        val header = buildString {
            append("Song: ").append(artist.trim()).append(" - ").append(title.trim()).append('\n')
            append("Page: ").append(pageTitle.trim()).append(" | ").append(urlHost.trim()).append('\n')
            append("Heading: ").append(heading).append('\n')
            append("Stats: tag=").append(block.tag)
                .append(" lines=").append(block.lineCount)
                .append(" width=").append("%.1f".format(java.util.Locale.US, block.avgLineWidth))
                .append(" links=").append("%.2f".format(java.util.Locale.US, block.linkRatio))
                .append(" repeat=").append("%.2f".format(java.util.Locale.US, block.dupLineRatio))
                .append('\n')
            append("Block:\n")
        }
        val lineCap = maxLinesPerWindow.coerceAtLeast(1)
        val charCap = maxCharsPerWindow.coerceAtLeast(80)
        val windows = mutableListOf<String>()
        val cur = mutableListOf<String>()
        var curChars = 0
        for (line in nonEmptyLines) {
            val add = line.length + if (cur.isNotEmpty()) 1 else 0
            if (cur.isNotEmpty() && (cur.size >= lineCap || curChars + add > charCap)) {
                windows += header + cur.joinToString("\n")
                cur.clear()
                curChars = 0
            }
            cur += line
            curChars += if (cur.size > 1) line.length + 1 else line.length
        }
        if (cur.isNotEmpty()) {
            windows += header + cur.joinToString("\n")
        }
        return windows
    }

    private fun hasBlockChildren(element: Element): Boolean {
        for (child in element.children()) {
            val n = child.normalName()
            if (n in BLOCK_TAGS || n in HEADING_TAGS || n == "table" || n == "ul" || n == "ol" || n == "hr") {
                return true
            }
        }
        return false
    }

    private fun styleSignature(element: Element): String {
        val id = element.id()
        val classes = element.classNames().take(3)
        return buildString {
            if (id.isNotEmpty()) append('#').append(id)
            if (classes.isNotEmpty()) append('.').append(classes.joinToString("."))
        }.take(80)
    }

    private fun extractInlineTextAndLinkChars(node: Element): Pair<String, Int> {
        val sb = StringBuilder()
        var linkChars = 0

        fun walk(n: Node, inLink: Boolean) {
            when (n) {
                is Comment, is DocumentType -> return
                is TextNode -> {
                    val s = n.wholeText
                    sb.append(s)
                    if (inLink) linkChars += s.trim().length
                }
                is Element -> {
                    val name = n.normalName()
                    if (name in STRIP_TAGS) return
                    if (name == "br") {
                        sb.append('\n')
                        return
                    }
                    if (name == "p" || name == "div" || name == "li" || name == "tr") {
                        if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        val childInLink = inLink || name == "a"
                        for (c in n.childNodes()) walk(c, childInLink)
                        if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        return
                    }
                    val childInLink = inLink || name == "a"
                    for (c in n.childNodes()) walk(c, childInLink)
                }
            }
        }

        val rootInLink = node.normalName() == "a"
        for (c in node.childNodes()) walk(c, rootInLink)
        return normalizeBlockText(sb.toString()) to linkChars
    }

    private fun normalizeBlockText(raw: String): String {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val joined = normalized.lineSequence()
            .map { WHITESPACE_RE.replace(it, " ").trim() }
            .joinToString("\n")
            .trim()
        return MULTI_NL_RE.replace(joined, "\n\n")
    }

    private data class TextStats(
        val lineCount: Int,
        val avgLineWidth: Double,
        val linkRatio: Double,
        val dupLineRatio: Double,
    )

    private fun computeTextStats(text: String, linkChars: Int): TextStats {
        val nonEmpty = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (nonEmpty.isEmpty()) return TextStats(0, 0.0, 0.0, 0.0)
        val totalWidth = nonEmpty.sumOf(::visualWidth)
        val totalChars = nonEmpty.sumOf(String::length).coerceAtLeast(1)
        val linkRatio = (linkChars.toDouble() / totalChars.toDouble()).coerceIn(0.0, 1.0)

        val normLines = nonEmpty
            .map { NON_ALNUM_RE.replace(it.lowercase(), "") }
            .filter { it.length >= 4 }
        val dupRatio = if (normLines.size >= 4) {
            val freq = HashMap<String, Int>()
            for (ln in normLines) freq[ln] = (freq[ln] ?: 0) + 1
            val repeated = freq.values.filter { it >= 2 }.sum()
            repeated.toDouble() / normLines.size.toDouble()
        } else {
            0.0
        }
        return TextStats(
            lineCount = nonEmpty.size,
            avgLineWidth = totalWidth.toDouble() / nonEmpty.size.toDouble(),
            linkRatio = linkRatio,
            dupLineRatio = dupRatio,
        )
    }

    private fun visualWidth(line: String): Int {
        var w = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            w += if (isWideEastAsian(cp)) 2 else 1
            i += Character.charCount(cp)
        }
        return w
    }

    private fun isWideEastAsian(cp: Int): Boolean =
        cp in 0x1100..0x115F ||
            cp in 0x2E80..0x303E ||
            cp in 0x3041..0x33FF ||
            cp in 0x3400..0x4DBF ||
            cp in 0x4E00..0x9FFF ||
            cp in 0xAC00..0xD7AF ||
            cp in 0xF900..0xFAFF ||
            cp in 0xFF01..0xFF60

    private val SKIP_EXTS = setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico", ".mp3", ".wav", ".pdf", ".css", ".js")

    /**
     * Extracts clean, deduplicated `<a href>` candidates from an HTML document for Mini-Jev link
     * scoring. Resolves relative links against [baseUrl] and strips fragment/script/media links.
     */
    fun extractLinks(
        html: String,
        baseUrl: String,
        maxLinks: Int = 224,
    ): List<HtmlPageLink> {
        val doc = Jsoup.parse(html, baseUrl)
        val baseHost = runCatching { URI(baseUrl).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
        val normalizedBase = baseUrl.substringBefore('#').trimEnd('/')
        val byUrl = LinkedHashMap<String, String>()
        for (anchor in doc.select("a[href]")) {
            val rawHref = anchor.attr("href").trim()
            if (rawHref.isEmpty() ||
                rawHref.startsWith("#") ||
                rawHref.startsWith("javascript:", ignoreCase = true) ||
                rawHref.startsWith("mailto:", ignoreCase = true) ||
                rawHref.startsWith("tel:", ignoreCase = true)
            ) {
                continue
            }
            val resolved = anchor.absUrl("href").trim().substringBefore('#')
            if (!resolved.startsWith("http://") && !resolved.startsWith("https://")) continue
            val canonicalUrl = resolved.trimEnd('/')
            if (canonicalUrl == normalizedBase) continue
            val lowerPath = resolved.substringBefore('?').lowercase()
            if (SKIP_EXTS.any { lowerPath.endsWith(it) }) continue

            val text = WHITESPACE_RE.replace(anchor.text(), " ").trim().take(140)
            if (text.isEmpty()) {
                // Skip empty-text avatar/icon links unless same-host container/track link
                val linkHost = runCatching { URI(resolved).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
                val isSameHostMusicPath = linkHost == baseHost &&
                    (lowerPath.contains("/album/") || lowerPath.contains("/track/") || lowerPath.contains("/lyrics"))
                if (!isSameHostMusicPath) continue
            }

            val clippedUrl = resolved.take(260)
            val prev = byUrl[clippedUrl]
            if (prev == null || (text.isNotEmpty() && text.length > prev.length)) {
                byUrl[clippedUrl] = text
            }
        }
        // Prioritize links with descriptive anchor text first, then any same-host image-only album/track links
        val out = ArrayList<HtmlPageLink>(maxLinks.coerceAtMost(byUrl.size))
        for ((href, text) in byUrl) {
            if (text.isNotEmpty()) {
                out += HtmlPageLink(text = text, href = href)
                if (out.size >= maxLinks) return out
            }
        }
        for ((href, text) in byUrl) {
            if (text.isEmpty()) {
                out += HtmlPageLink(text = text, href = href)
                if (out.size >= maxLinks) return out
            }
        }
        return out
    }
}
