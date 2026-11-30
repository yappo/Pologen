package jp.yappo.pologen

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import jp.yappo.pologen.application.SiteBuildPaths
import jp.yappo.pologen.domain.config.TagsConfig
import jp.yappo.pologen.infrastructure.image.checkImageDimensions
import jp.yappo.pologen.infrastructure.markdown.MarkdownService
import jp.yappo.pologen.infrastructure.rendering.SiteRenderer
import jp.yappo.pologen.infrastructure.util.articleImagePath
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory

class FileBoundarySpec : FunSpec({
    test("article discovery and image processing stay within the public tree") {
        val base = createTempDirectory("pologen-site")
        val root = Files.createDirectory(base.resolve("public"))
        val article = Files.createDirectory(root.resolve("article"))
        val shared = Files.createDirectory(root.resolve("shared"))
        val other = Files.createDirectory(base.resolve("other"))
        Files.writeString(other.resolve("index.md"), "Other")
        ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", shared.resolve("public.png").toFile())
        Files.createSymbolicLink(root.resolve("linked"), other)
        Files.createSymbolicLink(root.resolve("index.md"), other.resolve("index.md"))

        Files.writeString(article.resolve("index.md"), "Article\n\n![Shared](../shared/public.png)")
        val entry = MarkdownService().collectEntries(sampleConfiguration(), root, base).single()
        entry.title shouldBe "Article"
        Files.isRegularFile(article.resolve("public-thumb.png")) shouldBe true
        articleImagePath(root, article, "../../other/image.png") shouldBe null
        articleImagePath(root, article, "../linked/image.png") shouldBe null
        articleImagePath(root, article, other.toString()) shouldBe null
        Files.exists(other.resolve("meta.toml")) shouldBe false
    }

    test("publishing a generated file preserves the target of an existing link") {
        val dir = createTempDirectory("pologen-output")
        val target = Files.writeString(dir.resolve("original"), "original")
        val index = Files.createSymbolicLink(dir.resolve("index.html"), target)
        SiteRenderer().renderIndex(sampleConfiguration(), index, emptyList())
        Files.readString(target) shouldBe "original"
        Files.isSymbolicLink(index) shouldBe false
        Files.readString(index).contains("Example Site") shouldBe true
    }

    test("tag and asset directories cannot redirect output through a link") {
        val root = createTempDirectory("pologen-output-root")
        val other = createTempDirectory("pologen-other")
        Files.createSymbolicLink(root.resolve("assets"), other)
        Files.createSymbolicLink(root.resolve("tags"), other)
        shouldThrow<IllegalArgumentException> { SiteRenderer().copyAssets(root) }
        shouldThrow<IllegalArgumentException> {
            SiteBuildPaths.resolve(root.resolve("config.toml"), sampleConfiguration().copy(tags = TagsConfig(enabled = true)))
        }
        Files.list(other).use { it.count() } shouldBe 0
    }

    test("image dimensions are checked without allocating a raster") {
        checkImageDimensions(1920, 1080)
        shouldThrow<IllegalArgumentException> { checkImageDimensions(Int.MAX_VALUE, Int.MAX_VALUE) }
    }
})
