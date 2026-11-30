package jp.yappo.pologen

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import jp.yappo.pologen.application.BuildSiteUseCase
import jp.yappo.pologen.domain.config.PathsConfig
import jp.yappo.pologen.infrastructure.editor.EditConflict
import jp.yappo.pologen.infrastructure.editor.EditorWorkspace
import jp.yappo.pologen.infrastructure.config.ConfigurationLoader
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import javax.imageio.ImageIO

class EditorWorkspaceSpec : FunSpec({
    val settings = sampleConfiguration().copy(paths = PathsConfig("www/entry", "www/index.html", "www/feed.xml"))

    test("settings reload paths without rebinding an existing draft to another article") {
        val base = Files.createTempDirectory("pologen-settings")
        val config = base.resolve("config.toml")
        val original = """
            [paths]
            documentRoot = "first"
            indexHtml = "index.html"
            feedXml = "feed.xml"
            [site]
            blogTopUrl = "/"
            documentBaseUrl = "https://example.org/first"
            feedXmlUrl = "/feed.xml"
            title = "Blog"
            description = ""
            [author]
            name = "Author"
            url = "/"
            iconUrl = "/avatar.png"
        """.trimIndent()
        Files.writeString(config, original)
        for (dir in listOf("first", "second")) {
            Files.writeString(Files.createDirectories(base.resolve(dir).resolve("post")).resolve("index.md"), "Title\nBody")
        }
        var success = false
        val home = Files.createTempDirectory("pologen-settings-home")
        val workspace = EditorWorkspace(config, ConfigurationLoader().load(config), home) { success }
        val draft = workspace.open("post")
        val saved = workspace.save(draft.id, draft.revision, "Title\nNew body")
        val revision = workspace.settingsDocument().revision
        shouldThrow<IllegalArgumentException> { workspace.applySettings(revision, original.replace("title = \"Blog\"", "title = \"\"")) }
        Files.readString(config) shouldBe original
        val next = original.replace("first", "second")
        val applied = workspace.applySettings(revision, next)
        (applied.buildError != null) shouldBe true
        Files.readString(config) shouldBe next
        success = true
        workspace.applySettings(applied.revision, next).buildError shouldBe null
        workspace.publicPrefix shouldBe "/second"
        workspace.read(saved.id).source shouldBe saved.source
        shouldThrow<EditConflict> { workspace.publish(saved.id, saved.revision, "post") }
        Files.readString(base.resolve("second/post/index.md")) shouldBe "Title\nBody"
        (workspace.open("post").id != saved.id) shouldBe true
        workspace.applySettings(applied.revision, original)
        workspace.open("post").id shouldBe saved.id
        workspace.publish(saved.id, saved.revision, "post")
        Files.readString(base.resolve("first/post/index.md")) shouldBe saved.source
        val pending = workspace.open(null)
        val localStorage = workspace.storage
        val widerRoot = original.replace("documentRoot = \"first\"", "documentRoot = \".\"")
        val widened = workspace.applySettings(revision, widerRoot)
        Files.exists(localStorage) shouldBe false
        workspace.storage.startsWith(home.toRealPath()) shouldBe true
        workspace.read(pending.id) shouldBe pending
        workspace.applySettings(widened.revision, original)
        val restarted = EditorWorkspace(config, ConfigurationLoader().load(config), home) { true }
        restarted.read(pending.id) shouldBe pending
    }

    test("draft, image and themed preview stay private until apply builds the site") {
        val base = Files.createTempDirectory("pologen-editor")
        val root = Files.createDirectories(base.resolve("www/entry"))
        val config = base.resolve("config.toml")
        Files.writeString(config, """
            [paths]
            documentRoot = "www/entry"
            indexHtml = "www/index.html"
            feedXml = "www/feed.xml"
            [site]
            blogTopUrl = "/"
            documentBaseUrl = "https://example.org/entry"
            feedXmlUrl = "/feed.xml"
            title = "Example"
            description = "Example"
            [author]
            name = "Editor"
            url = "/"
            iconUrl = "/icon.png"
        """.trimIndent())
        val workspace = EditorWorkspace(config, settings) { BuildSiteUseCase().execute(config) }
        val draft = workspace.open(null)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val image = workspace.upload(draft.id, bytes)
        val source = "title: 記事\r\ntags: Kotlin\r\n\r\n## 見出し\r\n\r\n![写真]($image)\r\n"
        val saved = workspace.save(draft.id, 0, source)
        val resumed = EditorWorkspace(config, settings) { true }
        resumed.read(draft.id).source shouldBe source
        workspace.preview(draft.id).contains("pologen-image-thumb") shouldBe true
        Files.list(root).use { it.count() } shouldBe 0
        workspace.publish(draft.id, saved.revision, "/2026/07/24/yappod-rfc10080-support") shouldBe "2026/07/24/yappod-rfc10080-support"
        val article = root.resolve("2026/07/24/yappod-rfc10080-support")
        Files.readString(article.resolve("index.md")) shouldBe source
        Files.readAllBytes(article.resolve(image)).contentEquals(bytes) shouldBe true
        Files.readString(article.resolve("index.html")).contains("見出し") shouldBe true
        Files.readString(base.resolve("www/feed.xml")).contains("記事") shouldBe true
        workspace.drafts().isEmpty() shouldBe true
    }

    test("existing posts retain their directory and refuse stale tab or external edits") {
        val base = Files.createTempDirectory("pologen-edit-existing")
        val post = Files.createDirectories(base.resolve("www/entry/古い記事")).resolve("index.md")
        val source = "古い記事\r\n\r\n本文\r\n"
        Files.writeString(post, source)
        val ws = EditorWorkspace(base.resolve("config.toml"), settings) { true }
        val draft = ws.open("古い記事")
        ws.open("古い記事").id shouldBe draft.id
        val saved = ws.save(draft.id, 0, source.replace("本文", "修正"))
        shouldThrow<EditConflict> { ws.save(draft.id, 0, "stale") }
        Files.writeString(post, "外部で更新")
        shouldThrow<EditConflict> { ws.publish(draft.id, saved.revision, "別の URL") }
        Files.readString(post) shouldBe "外部で更新"
        Files.writeString(post, source)
        ws.publish(draft.id, saved.revision, "別の URL") shouldBe "古い記事"
        Files.readString(post) shouldBe saved.source
    }

    test("new article refuses collisions and escaped paths and can retry a failed build") {
        val base = Files.createTempDirectory("pologen-edit-retry")
        val root = Files.createDirectories(base.resolve("www/entry"))
        Files.createDirectories(root.resolve("2026/07/24/taken"))
        var succeeds = false
        val ws = EditorWorkspace(base.resolve("config.toml"), settings) { succeeds }
        val draft = ws.open(null)
        shouldThrow<IllegalArgumentException> { ws.publish(draft.id, 0, "post") }
        val saved = ws.save(draft.id, 0, "Title\nBody")
        shouldThrow<EditConflict> { ws.publish(draft.id, saved.revision, "2026/07/24/taken") }
        for (invalid in listOf("../escape", "2026/07/24/", "2026/02/30/post", "2026/07/24/two/parts", "post")) {
            shouldThrow<IllegalArgumentException> { ws.publish(draft.id, saved.revision, invalid) }
        }
        val post = "2026/07/24/gpt-5.4"
        shouldThrow<IllegalStateException> { ws.publish(draft.id, saved.revision, post) }
        ws.drafts().single().id shouldBe draft.id
        succeeds = true
        ws.publish(draft.id, saved.revision, post) shouldBe post
        Files.readString(root.resolve(post).resolve("index.md")) shouldBe saved.source
    }

    test("discard removes only the selected private draft and refuses a stale revision") {
        val base = Files.createTempDirectory("pologen-discard")
        val post = Files.createDirectories(base.resolve("www/entry/existing"))
        Files.writeString(post.resolve("index.md"), "Original")
        Files.writeString(post.resolve("index.html"), "<p>Original</p>")
        Files.writeString(post.resolve("original.png"), "published image")
        val ws = EditorWorkspace(base.resolve("config.toml"), settings) { error("discard must not build") }
        val other = ws.open(null)
        val draft = ws.open("existing")
        val saved = ws.save(draft.id, draft.revision, "Changed\n\nBody")
        val bytes = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val image = ws.upload(draft.id, bytes)
        val withImage = ws.save(draft.id, saved.revision, "Changed\n\n![]($image)")
        ws.preview(draft.id)
        val dir = ws.storage.resolve(draft.id)
        Files.isRegularFile(dir.resolve("preview").resolve(image.removeSuffix(".png") + "-thumb.png")) shouldBe true
        shouldThrow<EditConflict> { ws.discard(draft.id, draft.revision) }
        ws.read(draft.id) shouldBe withImage
        ws.discard(draft.id, withImage.revision)
        Files.exists(dir) shouldBe false
        shouldThrow<NoSuchFileException> { ws.save(draft.id, withImage.revision, "Stale tab") }
        ws.drafts().single().id shouldBe other.id
        ws.discard(other.id, other.revision)
        ws.drafts().isEmpty() shouldBe true
        Files.readString(post.resolve("index.md")) shouldBe "Original"
        Files.readString(post.resolve("index.html")) shouldBe "<p>Original</p>"
        Files.readString(post.resolve("original.png")) shouldBe "published image"
    }
})
