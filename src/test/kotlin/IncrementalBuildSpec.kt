package jp.yappo.pologen

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import jp.yappo.pologen.domain.config.OgpConfig
import jp.yappo.pologen.infrastructure.markdown.MarkdownService
import jp.yappo.pologen.infrastructure.rendering.SiteRenderer
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.writeText

class IncrementalBuildSpec : FunSpec({
    test("second build reuses unchanged entry and configuration changes invalidate it") {
        val root = createTempDirectory("pologen-incremental-")
        val entryDir = root.resolve("post").also { it.createDirectories() }
        entryDir.resolve("index.md").writeText("title: Entry\n\nBody")
        val service = MarkdownService()
        val configuration = sampleConfiguration()

        val first = service.collectEntries(configuration, root, root).single()
        first.needsRender shouldBe true
        SiteRenderer().renderEntries(configuration, listOf(first))
        entryDir.resolve("index.html").exists() shouldBe true

        val second = service.collectEntries(configuration, root, root).single()
        second.needsRender shouldBe false

        val changedConfiguration = configuration.copy(
            site = configuration.site.copy(description = "Changed")
        )
        val third = service.collectEntries(changedConfiguration, root, root).single()
        third.needsRender shouldBe true
    }

    test("an RSS update leaves older HTML and metadata intact except where related posts change") {
        val root = createTempDirectory("pologen-rss-navigation-")
        val base = sampleConfiguration()
        val config = base.copy(tags = base.tags.copy(enabled = true))
        val renderer = SiteRenderer()
        fun writePost(path: String, title: String, tag: String) {
            root.resolve(path).createDirectories().resolve("index.md").writeText("title: $title\ntags: $tag\n\nBody")
        }
        fun generate(): List<String> {
            val entries = MarkdownService().collectEntries(config, root, root)
            renderer.renderEntries(config, entries)
            renderer.renderFeed(config, root.resolve("feed.xml"), entries)
            return entries.filter { it.needsRender }.map { it.title }
        }
        writePost("first", "First article", "music")
        generate()
        val html = root.resolve("first/index.html")
        val meta = root.resolve("first/meta.toml")
        val originalHtml = Files.readString(html)
        val originalMeta = Files.readString(meta)

        writePost("second", "New article", "books")
        generate() shouldBe listOf("New article")
        Files.readString(root.resolve("feed.xml")).contains("<title>New article</title>") shouldBe true
        Files.readString(html) shouldBe originalHtml
        Files.readString(meta) shouldBe originalMeta

        writePost("second", "Related article", "music")
        generate().toSet() shouldBe setOf("First article", "Related article")
        Files.readString(html).contains("Related article") shouldBe true
    }

    test("second build preserves article image and OGP artifacts") {
        val root = createTempDirectory("pologen-incremental-artifacts-")
        val entryDir = root.resolve("post").also { it.createDirectories() }
        entryDir.resolve("index.md").writeText("title: Entry\n\n![sample](sample.png)\n\nBody")
        val sourceImage = BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB).apply {
            val graphics = createGraphics()
            graphics.color = Color.ORANGE
            graphics.fillRect(0, 0, width, height)
            graphics.dispose()
        }
        ImageIO.write(sourceImage, "png", entryDir.resolve("sample.png").toFile())
        val service = MarkdownService()
        val renderer = SiteRenderer()
        val configuration = sampleConfiguration().copy(
            ogp = OgpConfig(enabled = true, width = 320, height = 168),
        )

        val first = service.collectEntries(configuration, root, root).single()
        first.needsRender shouldBe true
        renderer.renderEntries(configuration, listOf(first))

        val artifacts = listOf(
            entryDir.resolve("index.html"),
            entryDir.resolve("sample-full.png"),
            entryDir.resolve("sample-thumb.png"),
            entryDir.resolve("ogp.png"),
            entryDir.resolve("meta.toml"),
        )
        artifacts.all { it.exists() } shouldBe true
        val unchangedTime = FileTime.fromMillis(1_000_000)
        artifacts.forEach { Files.setLastModifiedTime(it, unchangedTime) }

        val second = service.collectEntries(configuration, root, root).single()
        second.needsRender shouldBe false
        renderer.renderEntries(configuration, listOf(second))

        artifacts.forEach { artifact ->
            Files.getLastModifiedTime(artifact) shouldBe unchangedTime
        }
    }
})
