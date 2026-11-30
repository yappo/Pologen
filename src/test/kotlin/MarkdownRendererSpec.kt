package jp.yappo.pologen

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import jp.yappo.pologen.infrastructure.markdown.MarkdownRenderer
import org.jsoup.Jsoup

class MarkdownRendererSpec : FunSpec({
    test("TOC uses rendered headings, ignores code fences, and makes duplicate ids unique") {
        val rendered = MarkdownRenderer().render(
            """
            ```text
            ## Not a heading
            ```
            ## Same *heading*
            ## Same *heading*
            ### 日本語
            """.trimIndent()
        )

        rendered.toc.map { it.text } shouldBe listOf("Same heading", "Same heading", "日本語")
        rendered.toc.map { it.id } shouldBe listOf(
            "same-heading",
            "same-heading-2",
            rendered.toc.last().id,
        )
        rendered.toc.last().id.startsWith("heading-") shouldBe true
        rendered.html shouldContain "id=\"same-heading-2\""
    }

    test("raw HTML remains available for trusted article content") {
        val rendered = MarkdownRenderer().render("<video src=\"demo.mp4\" controls></video>")

        rendered.html shouldContain "<video src=\"demo.mp4\" controls></video>"
    }

    test("div wrappers preserve their width and render Markdown images with and without captions") {
        val markdown = """
            導入
            <div style="max-width: 320px">
            ![](photo.png)
            </div>
            <div style="max-width: 200px">
              ![sas と写真](photo.png)
             </div>
            写真の続き

            ## 資料準備
        """.trimIndent()
        val body = Jsoup.parseBodyFragment(MarkdownRenderer().render(markdown).html).body()
        val (wide, narrow) = body.select("div")
        wide.attr("style") shouldBe "max-width: 320px"
        wide.select("img[src=photo.png]").single().attr("alt") shouldBe ""
        wide.select("figcaption").size shouldBe 0
        narrow.attr("style") shouldBe "max-width: 200px"
        narrow.select("figure img").single().attr("alt") shouldBe "sas と写真"
        narrow.select("figcaption").text() shouldBe "sas と写真"
        body.text() shouldContain "写真の続き"
        body.select("h2").text() shouldBe "資料準備"
    }

    test("image wrappers keep links, surrounding text, raw HTML and code examples intact") {
        val body = Jsoup.parseBodyFragment(MarkdownRenderer().render("""
            <div title="![属性](attr.png)">前![一枚目](one.png)・![二枚目](two.png)後</div>
            <div><div>[![リンク付き](photo.png)](/details)</div></div>
            <div>`![例](code.png)` <code>![例](raw.png)</code> \![例](escaped.png)</div>
            <pre><div>![例](literal.png)</div></pre>
        """.trimIndent()).html).body()
        body.select("img").eachAttr("src") shouldBe listOf("one.png", "two.png", "photo.png")
        body.selectFirst("div[title]")!!.attr("title") shouldBe "![属性](attr.png)"
        body.text() shouldContain "前"
        body.text() shouldContain "後"
        body.select("figure > a[href=/details] > img").size shouldBe 1
        body.select("figure > figcaption").text() shouldBe "リンク付き"
        body.select("code").text() shouldBe "![例](raw.png)"
    }

    test("a new line after an image starts the following text below it with or without a caption") {
        val body = Jsoup.parseBodyFragment(MarkdownRenderer().render("""
            ![発表中の写真](talk.png)
            発表の続き。

            ![](dinner.png)
            *懇親会*の様子。

            [![一枚目](one.png)](/details)
            ![二枚目](two.png)
            続き。

            文中の ![印](icon.png) は同じ行。
        """.trimIndent()).html).body()
        body.select("figure:has(img[src=talk.png]) + p").single().text() shouldBe "発表の続き。"
        body.select("p:has(img[src=dinner.png]) + p").single().select("em").text() shouldBe "懇親会"
        body.select("figure:has(a[href=/details]) + figure > figcaption").text() shouldBe "二枚目"
        body.select("figure:has(img[src=two.png]) + p").single().text() shouldBe "続き。"
        body.select("p:has(img[src=icon.png])").single().ownText() shouldBe "文中の は同じ行。"
    }

    test("only Markdown images with descriptions receive captions and image links remain clickable") {
        val rendered = MarkdownRenderer().render(
            """
            ![写真 & 説明](https://example.org/photo.png "題名")

            [![図解](plot.svg)](/details)

            前 ![アイコン](icon.png) 後

            ![](decorative.png)

            <img src="raw.png" alt="手書きのHTML">

            `![例](code.png)`
            """.trimIndent()
        )
        val body = Jsoup.parseBodyFragment(rendered.html).body()
        body.select("figure > figcaption").eachText() shouldBe listOf("写真 & 説明", "図解")
        body.select("figure img").first()!!.attr("alt") shouldBe "写真 & 説明"
        body.select("figure img").first()!!.attr("title") shouldBe "題名"
        body.select("figure > a[href=/details] > img[src=plot.svg]").size shouldBe 1
        body.select("p > span > .pologen-caption").text() shouldBe "アイコン"
        body.select(".pologen-caption").size shouldBe 3
        body.select("code").text() shouldBe "![例](code.png)"
    }
})
