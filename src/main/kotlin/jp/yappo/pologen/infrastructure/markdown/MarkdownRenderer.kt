package jp.yappo.pologen.infrastructure.markdown

import jp.yappo.pologen.domain.config.EntryImageMeta
import jp.yappo.pologen.domain.model.TocEntry
import jp.yappo.pologen.domain.support.sha256Hex
import org.apache.commons.text.StringEscapeUtils
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.commonmark.CommonMarkFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import java.net.URI

class MarkdownRenderer {
    private val flavour = CommonMarkFlavourDescriptor()

    private fun imageTags(markdown: String) =
        HtmlGenerator.DefaultTagRenderer({ node, tag, attributes ->
            if (tag == "img") {
                // The bundled Markdown library strips non-ASCII characters from its generated alt.
                val label = node.children.last().children.first {
                    it.type == MarkdownElementTypes.LINK_TEXT || it.type == MarkdownElementTypes.LINK_LABEL
                }
                val labelHtml = HtmlGenerator(markdown, label, flavour).generateHtml().removeSurrounding("[", "]")
                val alt = StringEscapeUtils.escapeHtml4(Jsoup.parseBodyFragment(labelHtml).text())
                attributes.filterNot { it?.startsWith("alt=") == true } + listOf("alt=\"$alt\"", "data-pologen-markdown-image")
            } else attributes
        }, false)

    fun render(markdown: String, resizeImage: (String) -> EntryImageMeta? = { null }): RenderedMarkdown {
        val parser = MarkdownParser(flavour, cancellationToken = CancellationToken.NonCancellable)
        val source: CharSequence = markdown
        val parsedTree = parser.buildMarkdownTreeFromString(source)
        val tags = imageTags(markdown)
        val html = parsedTree.children.joinToString(separator = "") {
            HtmlGenerator(markdown, it, flavour).generateHtml(tags)
        }
        val document = Jsoup.parseBodyFragment(html)
        document.outputSettings().prettyPrint(false)
        for (div in document.select("div")) {
            if (div.closest("pre, code, textarea, template, iframe, script, style") != null) continue
            for (text in div.textNodes()) expandWrappedImages(text, parser)
        }
        val usedSlugs = mutableMapOf<String, Int>()
        val toc = document.select("h2, h3").map { heading ->
            val text = heading.text().trim()
            val baseSlug = slugify(text)
            val occurrence = usedSlugs.getOrDefault(baseSlug, 0) + 1
            usedSlugs[baseSlug] = occurrence
            val id = if (occurrence == 1) baseSlug else "$baseSlug-$occurrence"
            heading.attr("id", id)
            TocEntry(heading.tagName().removePrefix("h").toInt(), text, id)
        }
        val images = document.select("img[data-pologen-markdown-image]").mapNotNull { image ->
            image.removeAttr("data-pologen-markdown-image")
            val resized = resizeImage(image.attr("src"))
            formatImage(image, resized)
            resized
        }
        return RenderedMarkdown(
            html = document.body().html(),
            toc = toc,
            images = images,
        )
    }

    // CommonMark leaves the contents of an HTML block literal. Expand image tokens in a
    // wrapper's text, preserving the surrounding HTML, code examples and other text.
    private fun expandWrappedImages(text: TextNode, parser: MarkdownParser) {
        val source = text.wholeText
        if ("![" !in source) return
        val inline = parser.parseInline(MarkdownElementTypes.PARAGRAPH, source, 0, source.length)
        val tags = imageTags(source)
        var cursor = 0
        for (node in inline.children) {
            if (node.type != MarkdownElementTypes.IMAGE && node.type != MarkdownElementTypes.INLINE_LINK) continue
            val html = HtmlGenerator(source, node, flavour).generateHtml(tags)
            val replacement = Jsoup.parseBodyFragment(html).body().children().singleOrNull() ?: continue
            val image = replacement.selectFirst("img[data-pologen-markdown-image]") ?: continue
            if (replacement !== image && !(replacement.normalName() == "a" && replacement.containsOnly(image))) continue
            if (cursor < node.startOffset) text.before(TextNode(source.substring(cursor, node.startOffset)))
            text.before(replacement)
            cursor = node.endOffset
        }
        if (cursor > 0) text.text(source.substring(cursor))
    }

    private fun formatImage(image: Element, resized: EntryImageMeta?) {
        val alt = image.attr("alt")
        val link = image.closest("a")
        var visual = image
        if (resized != null) {
            image.attr("src", imageUrl(resized.thumbPath)).attr("loading", "lazy")
                .addClass("max-w-full h-auto rounded-xl shadow-md my-4")
            if (link == null) {
                visual = Element("button").attr("type", "button").addClass("pologen-image-thumb block")
                    .attr("data-full-src", imageUrl(resized.fullPath)).attr("data-alt", alt)
                image.replaceWith(visual)
                visual.appendChild(image)
            }
        }
        if (link != null && link.containsOnly(image)) visual = link
        separateFollowingLine(visual)
        if (alt.isBlank()) return

        val parent = visual.parent() ?: return
        val standalone = parent.normalName() in setOf("p", "div") && parent.containsOnly(visual)
        val figure = if (standalone && parent.normalName() == "p") parent.tagName("figure") else {
            val wrapper = Element(if (standalone) "figure" else "span")
            visual.replaceWith(wrapper)
            wrapper.appendChild(visual)
        }
        figure.addClass("pologen-figure")
        figure.appendElement(if (standalone) "figcaption" else "span").addClass("pologen-caption").text(alt)
    }

    private fun separateFollowingLine(visual: Element) {
        val next = visual.nextSibling() as? TextNode ?: return
        val text = next.wholeText
        val newline = text.indexOf('\n')
        if (newline < 0 || text.take(newline).isNotBlank()) return
        if (text.isBlank() && next.nextSibling() == null) return

        next.text(text.substring(newline + 1))
        val parent = visual.parent() ?: return
        if (parent.normalName() == "p") {
            // A Markdown soft break would flow the next line alongside the image and caption.
            val following = Element("p")
            parent.after(following)
            following.appendChildren(parent.childNodes().drop(next.siblingIndex()))
        } else {
            visual.after(Element("br"))
        }
    }

    private fun Element.containsOnly(child: Element): Boolean =
        childNodes().all { it === child || it is TextNode && it.isBlank } && child.parent() === this

    private fun imageUrl(path: String): String = URI(null, null, "./$path", null).toASCIIString()

    private fun slugify(text: String): String {
        val normalized = text.lowercase().trim()
        val cleaned = normalized
            .replace(Regex("[^a-z0-9\\s-]"), " ")
            .trim()
            .replace(Regex("\\s+"), "-")
        if (cleaned.isNotBlank()) {
            return cleaned
        }
        return "heading-${sha256Hex(normalized).take(16)}"
    }
}

data class RenderedMarkdown(
    val html: String,
    val toc: List<TocEntry>,
    val images: List<EntryImageMeta>,
)
