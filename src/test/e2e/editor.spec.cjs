const { test, expect } = require("@playwright/test")
const { spawn } = require("node:child_process")
const fs = require("node:fs")
const os = require("node:os")
const path = require("node:path")
const readline = require("node:readline")

async function startEditor(directory) {
    const jar = path.resolve("build/libs/Pologen-1.0-SNAPSHOT-all.jar")
    const proc = spawn("java", ["-Djava.awt.headless=true", "-jar", jar, "edit", "config.toml"], {
        cwd: directory, stdio: ["ignore", "pipe", "inherit"],
    })
    const exited = new Promise(resolve => proc.once("exit", resolve))
    const url = await new Promise((resolve, reject) => {
        proc.once("error", reject)
        proc.once("exit", code => reject(new Error("Editor exited with " + code)))
        readline.createInterface({ input: proc.stdout }).on("line", line => {
            if (line.startsWith("Pologen: ")) resolve(line.slice("Pologen: ".length))
        })
    })
    return {url, stop: async () => { proc.kill(); await exited }}
}

async function clickAndWaitForRender(page, buttonName, pathPrefix) {
    // A fresh editor JVM compiles the Kotlin templates on its first render.
    // Wait for that HTTP operation before checking what Chromium displays.
    const [response] = await Promise.all([
        page.waitForResponse(response => new URL(response.url()).pathname.startsWith(pathPrefix), {timeout: 30_000}),
        page.getByRole("button", {name: buttonName, exact: true}).click(),
    ])
    if (!response.ok()) throw new Error(`Rendering ${response.url()} returned ${response.status()}: ${await response.text()}`)
}

function articlePreview(page) {
    return page.frameLocator("#proof").frameLocator("iframe[data-displayed]")
}

async function expectArticlePalette(frame) {
    await expect(frame.locator("body")).toHaveCSS("background-color", "rgb(2, 6, 23)")
    await expect(frame.locator(".prose p").first()).toHaveCSS("color", "rgb(209, 213, 219)")
    await expect(frame.locator(".prose h2").first()).toHaveCSS("color", "rgb(255, 255, 255)")
}

test("write, resume, preview and apply an article from the local blog", async ({ page }) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-editor-browser-"))
    const documentRoot = path.join(directory, "htdocs/entry")
    const oldPost = path.join(documentRoot, "older")
    fs.mkdirSync(oldPost, { recursive: true })
    const config = fs.readFileSync("build/e2e-site/config.toml", "utf8")
        .replace('documentRoot = "htdocs"', 'documentRoot = "htdocs/entry"')
        .replace('documentBaseUrl = "http://127.0.0.1:4174"', 'documentBaseUrl = "http://127.0.0.1:4174/entry/"')
    fs.writeFileSync(path.join(directory, "config.toml"), config + '\n[assets]\nstylesheets = ["/daisy.css"]\n')
    fs.copyFileSync(require.resolve("daisyui/daisyui.css"), path.join(directory, "htdocs/daisy.css"))
    fs.writeFileSync(path.join(oldPost, "index.md"), "title: 既存の記事\n\n## 見出し\n\n本文")
    // Previously generated articles have neither a theme attribute nor a prefixed asset URL.
    fs.writeFileSync(path.join(oldPost, "index.html"), `<!doctype html>
        <link rel="stylesheet" href="/assets/pologen.css"><link rel="stylesheet" href="/daisy.css">
        <body class="bg-slate-950 text-slate-100"><article class="prose prose-invert">
        <h2>見出し</h2><p>本文</p></article></body>`)
    const server = await startEditor(directory)
    try {
        const url = server.url
        const additionalCss = page.waitForResponse(response => new URL(response.url()).pathname === "/daisy.css" && response.ok())
        await page.goto(url + "?article=older")
        await additionalCss
        await expectArticlePalette(page.frameLocator("#site"))
        await clickAndWaitForRender(page, "新しい記事", "/preview/")
        const proof = articlePreview(page)
        await expect(proof.locator("article h1")).toHaveText("無題")
        const body = page.getByRole("textbox", { name: "記事本文" })
        const title = page.getByRole("textbox", { name: "記事タイトル" })
        const longTitle = "左右に並べても最後まで読める長い日本語の記事タイトル"
        await body.fill("## 見出し\n\n**本文**")
        await title.fill(longTitle)
        await expect(page.getByRole("status")).toHaveText("保存済み")
        await page.reload()
        await expect(body).toContainText("本文")
        await expect(page.getByRole("button", {name:"プレビュー"})).toHaveAttribute("aria-pressed", "true")
        await page.locator("#outline summary").click()
        await page.getByRole("button", { name: "見出し", exact: true }).click()
        await expect(body).toBeFocused()
        await expect(proof.getByRole("heading", { name: longTitle })).toBeVisible()
        expect(await title.evaluate(el =>
            el.clientHeight > parseFloat(getComputedStyle(el).lineHeight) * 1.5 &&
            el.scrollWidth <= el.clientWidth + 1 && el.scrollHeight <= el.clientHeight + 1
        )).toBe(true)
        await expect(proof.locator("strong")).toHaveText("本文")
        await expectArticlePalette(proof)
        await test.step("drag the divider across either pane and retain the split when reopened", async () => {
            const divider = page.getByRole("separator", {name:"編集エリアの幅"})
            const paper = page.locator("#paper")
            const pane = page.locator("#proofPane")
            const previewToggle = page.getByRole("button", {name:"プレビュー", exact:true})
            const percent = async () => {
                const left = await paper.boundingBox(), right = await pane.boundingBox()
                return Math.round(100 * left.width / (left.width + right.width))
            }
            async function dragTo(fraction) {
                const handle = await divider.boundingBox(), area = await page.locator("#workspace").boundingBox()
                const y = handle.y + handle.height / 2
                await page.mouse.move(handle.x + handle.width / 2, y)
                await page.mouse.down()
                await page.mouse.move(area.x + (area.width - handle.width) * fraction + handle.width / 2, y, {steps:6})
                await page.mouse.up()
            }
            expect(await percent()).toBe(50)
            const article = await proof.locator("article").elementHandle()
            await dragTo(.66)
            expect(await percent()).toBe(66)
            await dragTo(.12)
            expect(await percent()).toBe(25)
            expect(await article.evaluate(el => el.isConnected)).toBe(true)
            await divider.focus()
            await page.keyboard.press("ArrowRight")
            expect(await percent()).toBe(26)
            await previewToggle.click()
            await expect(divider).toBeHidden()
            await expect(pane).toBeHidden()
            await previewToggle.click()
            expect(await percent()).toBe(26)
        })
        await page.setViewportSize({ width: 375, height: 812 })
        await expect(body).toBeHidden()
        await expect(page.locator("#previewDivider")).toBeHidden()
        await page.getByRole("button", { name: "編集に戻る" }).click()
        await expect(body).toBeVisible()
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(375)
        await title.fill("")
        await page.getByRole("button", { name: "プレビュー" }).click()
        await page.getByRole("button", { name: "記事生成", exact: true }).click()
        await expect(title).toBeFocused()
        await expect(page.getByRole("alert")).toHaveText("タイトルを入力してください")
        await title.fill("テスト\n記事")
        await expect(title).toHaveValue("テスト記事")
        const generate = page.getByRole("button", {name:"記事生成", exact:true})
        const confirmation = page.getByRole("dialog", {name:"この記事を生成しますか？"})
        const cancel = confirmation.getByRole("button", {name:"キャンセル"})
        let publishRequests = 0
        page.on("request", req => {
            if (req.method() === "POST" && new URL(req.url()).pathname === "/api/publish") publishRequests++
        })
        await generate.click()
        await expect(confirmation).toHaveAccessibleDescription(/テスト記事/)
        const urlDate = page.getByLabel("URL の日付")
        const slug = page.getByLabel("URL に使う記事名")
        await expect(urlDate).toHaveValue(/^\d{4}-\d{2}-\d{2}$/)
        await expect(slug).toBeEmpty()
        await page.getByRole("button", { name: "生成する" }).click()
        await expect(slug).toBeFocused()
        await urlDate.fill("2026-07-24")
        await slug.fill("yappod-rfc10080-support")
        const postPath = "2026/07/24/yappod-rfc10080-support"
        await expect(page.locator("#publishPath")).toHaveText("/" + postPath)
        await cancel.click()
        await expect(generate).toBeFocused()
        expect(publishRequests).toBe(0)
        expect(fs.existsSync(path.join(documentRoot, postPath))).toBe(false)
        await generate.click()
        await expect(confirmation).toContainText("/" + postPath)
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        await expect(page.frameLocator("#site").getByRole("heading", { name: "テスト記事" })).toBeVisible()
        await expectArticlePalette(page.frameLocator("#site"))
        const recent = page.frameLocator("#site").locator("[data-recent-posts]")
        await expect(recent.getByRole("link")).toHaveCount(2)
        await expect(recent.getByRole("link", {name:"テスト記事"})).toHaveAttribute("aria-current", "page")
        await expect(recent.getByRole("link", {name:"既存の記事"})).toHaveAttribute("href", url + "?article=older")
        const published = path.join(documentRoot, postPath, "index.md")
        const publishedHtml = fs.readFileSync(path.join(documentRoot, postPath, "index.html"), "utf8")
        expect(publishedHtml).toContain('href="/entry/assets/pologen.css"')
        expect(fs.existsSync(path.join(documentRoot, "assets/pologen.css"))).toBe(true)
        expect(fs.readFileSync(published, "utf8")).toContain("**本文**")
        await page.getByRole("button", { name: "この記事を編集" }).click()
        await page.getByRole("button", { name: "編集に戻る" }).click()
        await title.fill("修正版")
        const previousSource = fs.readFileSync(published, "utf8")
        const feedPath = path.join(directory, "htdocs/feed.xml")
        const previousFeed = fs.readFileSync(feedPath, "utf8")
        await generate.click()
        await expect(confirmation).toHaveAccessibleDescription(/修正版/)
        await expect(confirmation).toContainText("/" + postPath)
        await expect(urlDate).toBeHidden()
        await expect(slug).toBeHidden()
        await expect(cancel).toBeFocused()
        await page.keyboard.press("Escape")
        await expect(generate).toBeFocused()
        await expect(title).toHaveValue("修正版")
        expect(publishRequests).toBe(1)
        expect(fs.readFileSync(published, "utf8")).toBe(previousSource)
        expect(fs.readFileSync(path.join(documentRoot, postPath, "index.html"), "utf8")).toBe(publishedHtml)
        expect(fs.readFileSync(feedPath, "utf8")).toBe(previousFeed)
        await generate.click()
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        await expect(page.frameLocator("#site").getByRole("heading", { name: "修正版" })).toBeVisible()
        expect(publishRequests).toBe(2)
        expect(fs.readFileSync(feedPath, "utf8")).toContain("修正版")
        await page.getByRole("button", { name: "この記事を編集" }).click()
        await page.getByRole("button", { name: "編集に戻る" }).click()
        await title.fill("破棄する編集")
        await clickAndWaitForRender(page, "プレビュー", "/preview/")
        await expect(articlePreview(page).locator("[data-recent-posts] [aria-current=page]")).toHaveText("破棄する編集")
        await page.getByRole("link", { name: "ブログに戻る" }).click()
        await page.getByRole("button", { name: "下書き", exact: true }).click()
        const drawer = page.getByRole("dialog", { name: "下書き", exact: true })
        const discard = drawer.getByRole("button", { name: "「破棄する編集」の下書きを削除" })
        page.once("dialog", dialog => dialog.dismiss())
        await discard.click()
        await expect(drawer.getByRole("link", { name: /破棄する編集/ })).toBeVisible()
        page.once("dialog", dialog => dialog.accept())
        await discard.click()
        await expect(drawer).toContainText("下書きはありません")
        expect(fs.readFileSync(published, "utf8")).toContain("修正版")
        expect(fs.readFileSync(published, "utf8")).not.toContain("破棄する編集")
    } finally {
        await server.stop()
        fs.rmSync(directory, { recursive: true, force: true })
    }
})

test("returning, applying settings and publishing save images pasted during editing", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-paste-"))
    const post = path.join(directory, "htdocs/post")
    fs.mkdirSync(post, {recursive: true})
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    fs.writeFileSync(path.join(post, "index.md"), "title: 写真\n\n本文")
    const server = await startEditor(directory)

    async function pastePendingImage() {
        let capture
        const pending = new Promise(resolve => { capture = resolve })
        await page.route("**/api/image?*", capture, {times: 1})
        await page.getByRole("textbox", {name: "記事本文"}).evaluate(async body => {
            const canvas = document.createElement("canvas")
            canvas.width = canvas.height = 2
            const png = await new Promise(resolve => canvas.toBlob(resolve, "image/png"))
            const clipboardData = new DataTransfer()
            clipboardData.items.add(new File([png], "paste.png", {type: "image/png"}))
            body.dispatchEvent(new ClipboardEvent("paste", {clipboardData, bubbles: true, cancelable: true}))
        })
        return pending
    }

    try {
        await page.goto(server.url + "?article=post")
        await clickAndWaitForRender(page, "この記事を編集", "/preview/")
        const draftUrl = page.url()
        const first = await pastePendingImage()
        await page.getByRole("link", {name: "ブログに戻る"}).click()
        expect(page.url()).toBe(draftUrl)
        await first.continue()
        await expect(page.getByRole("button", {name: "新しい記事"})).toBeVisible()
        await page.goto(draftUrl)
        const images = articlePreview(page).locator("article .prose img")
        await expect(images).toHaveCount(1)

        const second = await pastePendingImage()
        await page.getByRole("button", {name: "ブログ設定"}).click()
        const settings = page.getByRole("dialog", {name: "ブログ設定"})
        await settings.locator('[name="site.title"]').fill("写真ブログ")
        await settings.getByRole("button", {name: "保存して反映"}).click()
        await expect(page.locator("#siteName")).toHaveText("写真ブログ", {timeout: 30_000})
        await expect(settings).toBeVisible()
        await second.continue()
        await expect(settings).toBeHidden()
        await expect(images).toHaveCount(2)

        const third = await pastePendingImage()
        await page.getByRole("button", {name: "記事生成", exact: true}).click()
        await page.getByRole("button", {name: "生成する", exact: true}).click()
        await expect(page.locator("#publishForm")).toHaveJSProperty("inert", true)
        await expect(page.locator("#workspace")).toHaveJSProperty("inert", false)
        let lockedAtSave
        await page.route("**/api/save", async route => {
            lockedAtSave = await page.locator("#workspace").evaluate(el => el.inert)
            await route.continue()
        }, {times: 1})
        await third.continue()
        await expect(page.frameLocator("#site").locator("article .prose img")).toHaveCount(3, {timeout: 30_000})
        expect(lockedAtSave).toBe(true)
        const names = fs.readFileSync(path.join(post, "index.md"), "utf8").match(/photo-[\da-f-]+\.png/g)
        expect(new Set(names).size).toBe(3)
        for (const name of names) expect(fs.existsSync(path.join(post, name))).toBe(true)
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive: true, force: true})
    }
})

test("edit Markdown tags separately from the body and publish the tag links", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-article-tags-"))
    const post = path.join(directory, "htdocs/talk")
    fs.mkdirSync(post, {recursive:true})
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    fs.appendFileSync(path.join(directory, "config.toml"), "\n[tags]\nenabled = true\n")
    const originalHeader = "tags: Perl,  Static Site, Perl  "
    const originalBody = "\r\n発表の記録\r\n\r\ntags: 本文中の例\r\n"
    const file = path.join(post, "index.md")
    fs.writeFileSync(file, "発表\r\n" + originalHeader + "\r\n" + originalBody)
    const server = await startEditor(directory)
    try {
        await page.goto(server.url + "?article=talk")
        await clickAndWaitForRender(page, "この記事を編集", "/preview/")
        const tags = page.getByRole("textbox", {name:"タグ", exact:true})
        const body = page.getByRole("textbox", {name:"記事本文"})
        const title = page.getByRole("textbox", {name:"記事タイトル"})
        const preview = articlePreview(page)
        const tagLinks = frame => frame.locator("article a").filter({hasText:/^#/})
        await expect(tags).toHaveValue("Perl, Static Site")
        await expect(body).not.toContainText("Static Site")
        await expect(body).toContainText("tags: 本文中の例")
        await expect(tagLinks(preview)).toHaveText(["#Perl", "#Static Site"])
        await title.fill("発表記録")
        await expect(page.getByRole("status")).toHaveText("保存済み")
        const readDraft = async () => {
            const id = new URL(page.url()).searchParams.get("draft")
            const response = await page.request.post(server.url + "api/draft", {
                headers: {"X-Pologen-Editor":"1", Origin:new URL(server.url).origin}, data:{id},
            })
            expect(response.ok()).toBe(true)
            return (await response.json()).source
        }
        expect(await readDraft()).toBe("発表記録\r\n" + originalHeader + "\r\n" + originalBody)
        await tags.fill("")
        await expect(tagLinks(preview)).toHaveCount(0)
        expect(await readDraft()).toBe("発表記録\r\n" + originalBody)
        await page.reload()
        await expect(tags).toHaveValue("")
        await tags.fill("Perl, 日本語, Perl")
        await expect(tagLinks(preview)).toHaveText(["#Perl", "#日本語"])
        await page.reload()
        await expect(tags).toHaveValue("Perl, 日本語")
        await page.getByRole("button", {name:"記事生成", exact:true}).click()
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        await expect(tagLinks(page.frameLocator("#site"))).toHaveText(["#Perl", "#日本語"])
        expect(fs.readFileSync(file, "utf8")).toBe("発表記録\r\ntags: Perl, 日本語\r\n" + originalBody)
        expect(fs.readFileSync(path.join(directory, "htdocs/tags/Perl/index.html"), "utf8")).toContain("発表記録")
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("Markdown image captions sit below the image in the preview and generated article", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-captions-"))
    const post = path.join(directory, "htdocs/photo")
    fs.mkdirSync(post, {recursive:true})
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    const png = await page.evaluate(() => {
        const canvas = document.createElement("canvas")
        canvas.width = 480
        canvas.height = 180
        canvas.getContext("2d").fillRect(0, 0, canvas.width, canvas.height)
        return canvas.toDataURL().split(",")[1]
    })
    const photo = Buffer.from(png, "base64")
    fs.writeFileSync(path.join(post, "sample.png"), photo)
    const caption = "実機の起動画面。電源を入れてから最初のプロンプトが表示されたところ。"
    const remote = "https://images.example.test/screen.png"
    await page.route(remote, route => route.fulfill({contentType:"image/png", body:photo}))
    fs.writeFileSync(path.join(post, "index.md"), [
        "title: 写真付きの記事", "本文",
        `![${caption}](sample.png)\n発表中の写真に続く本文。`,
        "![](sample.png)\n懇親会の写真に続く本文。",
        `![外部の写真](${remote})`,
        '本文の続き\n<div style="max-width: 320px">\n![](sample.png)\n</div>',
        '<div style="max-width: 200px">\n![sas](sample.png)\n </div>\n写真の続き',
    ].join("\n\n"))
    const server = await startEditor(directory)
    try {
        await page.goto(server.url + "?article=photo")
        await clickAndWaitForRender(page, "この記事を編集", "/preview/")
        const preview = articlePreview(page)
        async function expectCaptions(frame) {
            const captions = frame.locator(".prose figcaption")
            await expect(captions).toHaveText([caption, "外部の写真", "sas"])
            for (const text of ["発表中の写真に続く本文。", "懇親会の写真に続く本文。"]) {
                const prose = frame.locator(".prose").getByText(text, {exact:true})
                await expect(prose).toBeVisible()
                const above = prose.locator("xpath=preceding-sibling::*[1]")
                const image = above.locator("img")
                await image.scrollIntoViewIfNeeded()
                await expect.poll(() => image.evaluate(el => el.naturalWidth)).toBe(480)
                const bottom = await above.boundingBox()
                expect((await prose.boundingBox()).y).toBeGreaterThanOrEqual(bottom.y + bottom.height - 0.5)
            }
            for (const [width, alt] of [[320, ""], [200, "sas"]]) {
                const wrapper = frame.locator(`.prose div[style="max-width: ${width}px"]`)
                const image = wrapper.locator("button.pologen-image-thumb img")
                await expect(image).toHaveAttribute("alt", alt)
                await image.scrollIntoViewIfNeeded()
                await expect.poll(() => image.evaluate(el => el.naturalWidth)).toBe(480)
                const expectedWidth = await wrapper.evaluate(el => el.clientWidth)
                expect(Math.round((await image.boundingBox()).width)).toBe(expectedWidth)
                expect(expectedWidth).toBeLessThanOrEqual(width)
                await expect(wrapper).not.toContainText("](sample.png)")
            }
            await expect(frame.getByRole("img", {name:"外部の写真"})).toHaveAttribute("src", remote)
            return captions.first().evaluate(el => {
                const image = el.parentElement.querySelector("img").getBoundingClientRect()
                const box = el.getBoundingClientRect(), style = getComputedStyle(el)
                return {
                    belowImage: box.top >= image.bottom && box.top - image.bottom <= 12,
                    visibleRule: parseFloat(style.borderInlineStartWidth) > 0,
                    smallerType: parseFloat(style.fontSize) < parseFloat(getComputedStyle(el.closest(".prose")).fontSize),
                    wraps: box.height > parseFloat(style.lineHeight) * 1.5,
                    fits: box.right <= innerWidth && el.scrollWidth <= el.clientWidth,
                }
            })
        }
        const appearance = {belowImage:true, visibleRule:true, smallerType:true, fits:true}
        expect(await expectCaptions(preview)).toMatchObject(appearance)
        await page.setViewportSize({width:375, height:800})
        expect(await expectCaptions(preview)).toMatchObject({...appearance, wraps:true})
        await page.getByRole("button", {name:"記事生成", exact:true}).click()
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        const published = page.frameLocator("#site")
        expect(await expectCaptions(published)).toMatchObject({...appearance, wraps:true})
        await published.getByRole("button", {name:caption}).click()
        const fullImage = published.locator("#pologen-image-overlay-img")
        await expect(fullImage).toHaveAttribute("src", "/photo/sample-full.png")
        await expect(published.locator("#pologen-image-overlay")).toBeVisible()
        await expect.poll(() => fullImage.evaluate(img => img.naturalWidth)).toBe(480)
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("editing Markdown keeps both panes at their own scroll position", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-preview-scroll-"))
    const post = path.join(directory, "htdocs/long")
    fs.mkdirSync(post, {recursive:true})
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    const paragraphs = Array.from({length:160}, (_, i) => "原稿の段落 " + i)
    paragraphs.splice(38, 0, '<iframe title="本文中の埋め込み" style="height:180px"></iframe>')
    const image = '<img src="/preview-gate.svg" alt="" width="20" height="20" style="position:fixed;bottom:0">'
    fs.writeFileSync(path.join(post, "index.md"), ["title: 長い記事", ...paragraphs, '<div id="embed">' + image + '</div>'].join("\n\n"))
    fs.writeFileSync(path.join(directory, "htdocs/preview-gate.svg"), '<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"/>')
    const server = await startEditor(directory)
    try {
        await page.goto(server.url + "?article=long")
        await clickAndWaitForRender(page, "この記事を編集", "/preview/")
        const preview = articlePreview(page)
        await expect(preview.getByText("原稿の段落 159", {exact:true})).toBeAttached()
        const paper = page.locator("#paper")
        await paper.evaluate(el => el.scrollTop = 950)
        await page.getByText("原稿の段落 16", {exact:true}).and(page.locator(".cm-line")).click()
        await page.keyboard.press("End")
        await expect(page.getByRole("textbox", {name:"記事本文"})).toBeFocused()
        const editorY = await paper.evaluate(el => el.scrollTop)
        expect(editorY).toBeGreaterThan(0)
        for (const [marker, previewY] of [["追記A", 2200], ["追記B", 3500], ["追記C", 0]]) {
            await preview.locator("body").evaluate((_, y) => window.scrollTo(0, y), previewY)
            await page.keyboard.insertText(marker)
            await expect(preview.locator("article p").filter({hasText:marker})).toBeAttached()
            await expect(page.getByRole("textbox", {name:"記事本文"})).toBeFocused()
            expect(await paper.evaluate(el => el.scrollTop)).toBe(editorY)
            await expect.poll(() => preview.locator("body").evaluate(() => window.scrollY)).toBe(previewY)
        }

        // A media embed can leave the document too short to restore the old position at first.
        const embed = preview.locator("#embed")
        const expand = el => { el.style.height = "2400px" }
        await embed.evaluate(expand)
        const nearBottom = await embed.evaluate(() => {
            window.scrollTo(0, document.scrollingElement.scrollHeight - innerHeight - 100)
            return window.scrollY
        })
        await page.keyboard.insertText("追記D")
        await expect(preview.locator("article p").filter({hasText:"追記D"})).toBeAttached()
        expect(await embed.evaluate(() => document.scrollingElement.scrollHeight - innerHeight)).toBeLessThan(nearBottom)
        await embed.evaluate(expand)
        await expect.poll(() => embed.evaluate(() => window.scrollY)).toBe(nearBottom)

        // After every save the embedded card above the reader starts small and then expands.
        // The same paragraph should stay in view both before and after the card is ready.
        const card = preview.getByTitle("本文中の埋め込み")
        const expandCard = () => card.evaluate(el => { el.style.height = "700px" })
        const paragraph = preview.getByText("原稿の段落 80", {exact:true})
        const paragraphTop = () => paragraph.evaluate(el => Math.round(el.getBoundingClientRect().top))
        await expandCard()
        await paragraph.evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - 120))
        const readingPosition = await paragraphTop()
        for (const marker of ["追記E", "追記F", "追記G"]) {
            await page.keyboard.insertText(marker)
            await expect(preview.locator("article p").filter({hasText:marker})).toBeAttached()
            await expect.poll(paragraphTop).toBe(readingPosition)
            await expandCard()
            await expect.poll(paragraphTop).toBe(readingPosition)
            expect(await paper.evaluate(el => el.scrollTop)).toBe(editorY)
        }

        // Hold a visible image in the next revision. Observe the geometry at the instant of
        // promotion, including a manual scroll and a second edit while the first is pending.
        const shell = page.frameLocator("#proof")
        const pending = shell.frameLocator("iframe[inert]")
        const nextParagraph = "原稿の段落 96"
        await shell.locator("body").evaluate((body, text) => {
            window.promotions = []
            new MutationObserver(() => {
                const doc = body.querySelector("iframe[data-displayed]").contentDocument
                const paragraph = [...doc.querySelectorAll("p")].find(p => p.textContent === text)
                window.promotions.push(Math.round(paragraph.getBoundingClientRect().top))
            }).observe(body, {subtree:true, attributes:true, attributeFilter:["data-displayed"]})
        }, nextParagraph)
        let release
        const gate = new Promise(resolve => { release = resolve })
        await page.route("**/preview-gate.svg", async route => { await gate; await route.continue() })
        try {
            await page.keyboard.insertText("更新待ち")
            await expect(pending.locator("article p").filter({hasText:"更新待ち"})).toBeAttached()
            await expect(shell.locator("iframe[inert]")).toHaveCSS("opacity", "0")
            await expect(shell.locator("iframe[data-displayed]")).toHaveCSS("opacity", "1")
            await expect(preview.locator("article p").filter({hasText:"更新待ち"})).toHaveCount(0)
            expect(await paragraphTop()).toBe(readingPosition)
            await preview.getByText(nextParagraph, {exact:true}).evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - 130))
            await page.keyboard.insertText("最新版")
            await expect(pending.locator("article p").filter({hasText:"更新待ち最新版"})).toBeAttached()
            expect(await shell.locator("body").evaluate(() => window.promotions)).toEqual([])
        } finally {
            release()
        }
        await expect(preview.locator("article p").filter({hasText:"更新待ち最新版"})).toBeAttached()
        expect(await shell.locator("body").evaluate(() => window.promotions)).toEqual([130])
        await expect(shell.locator("iframe")).toHaveCount(1)
        await expect(page.getByRole("textbox", {name:"記事本文"})).toBeFocused()
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("a draft reopened after a failed build confirms its reserved path before retrying", async ({ page }) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-publish-retry-"))
    const brokenPost = path.join(directory, "htdocs/broken/index.md")
    fs.mkdirSync(path.dirname(brokenPost), {recursive:true})
    fs.writeFileSync(brokenPost, "title:\n")
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    const server = await startEditor(directory)
    try {
        await page.goto(server.url)
        await page.getByRole("button", {name:"新しい記事"}).click()
        const title = page.getByRole("textbox", {name:"記事タイトル"})
        await title.fill("再試行する記事")
        const generate = page.getByRole("button", {name:"記事生成", exact:true})
        const confirmation = page.getByRole("dialog", {name:"この記事を生成しますか？"})
        await generate.click()
        await confirmation.getByLabel("URL の日付").fill("2026-07-24")
        await confirmation.getByLabel("URL に使う記事名").fill("retry")
        await confirmation.getByRole("button", {name:"生成する"}).click()
        await expect(confirmation.getByRole("alert")).toContainText("broken/index.md", {timeout:30_000})
        await expect(confirmation.getByLabel("URL に使う記事名")).toBeHidden()
        await confirmation.getByRole("button", {name:"キャンセル"}).click()
        await page.reload()
        fs.writeFileSync(brokenPost, "title: 修正済み\n\n本文")
        await title.fill("再試行後のタイトル")
        await generate.click()
        await expect(confirmation).toHaveAccessibleDescription(/再試行後のタイトル/)
        await expect(confirmation).toContainText("/2026/07/24/retry")
        await expect(confirmation.getByLabel("URL の日付")).toBeHidden()
        const article = path.join(directory, "htdocs/2026/07/24/retry/index.md")
        await page.keyboard.press("Escape")
        await expect(generate).toBeFocused()
        expect(fs.readFileSync(article, "utf8")).toContain("再試行する記事")
        await generate.click()
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        await expect(page.frameLocator("#site").getByRole("heading", {name:"再試行後のタイトル"})).toBeVisible()
        expect(fs.readFileSync(article, "utf8")).toContain("再試行後のタイトル")
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("all blog settings apply to the current draft, other tabs and generated files", async ({ page, context }) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-settings-"))
    const configPath = path.join(directory, "config.toml")
    const config = fs.readFileSync("build/e2e-site/config.toml", "utf8") +
        '\n# Keep this note\n[links]\n"Old link" = "https://example.com"\n'
    fs.writeFileSync(configPath, config)
    fs.mkdirSync(path.join(directory, "htdocs"))
    const publicDir = path.join(directory, "public")
    const posts = path.join(publicDir, "entries")
    fs.mkdirSync(path.join(posts, "example"), { recursive: true })
    fs.writeFileSync(path.join(posts, "example/index.md"), "title: 保存済みの記事\ntags: 近況\n\n本文")
    fs.writeFileSync(path.join(publicDir, "extra.css"), ".prose { outline: 1px solid green }")
    fs.writeFileSync(path.join(publicDir, "extra.js"), "")
    fs.cpSync("src/main/resources/templates", path.join(directory, "theme"), { recursive: true })
    const server = await startEditor(directory)
    try {
        const library = await context.newPage()
        await library.goto(server.url)
        await page.goto(server.url)
        await page.getByRole("button", { name: "新しい記事" }).click()
        const title = page.getByRole("textbox", { name: "記事タイトル" })
        await title.fill("書きかけの原稿")
        const body = page.getByRole("textbox", { name: "記事本文" })
        await body.fill("書きかけの本文")
        const tags = page.getByRole("textbox", { name: "タグ", exact:true })
        await expect(tags).toBeHidden()
        const draftUrl = page.url()
        const preview = articlePreview(page)
        await expect(preview.locator("article h1")).toHaveText("書きかけの原稿", {timeout:30_000})
        await page.getByRole("button", { name: "ブログ設定" }).click()
        const dialog = page.getByRole("dialog", { name: "ブログ設定" })
        const sections = dialog.getByRole("navigation", { name: "設定項目" })
        const open = name => sections.getByRole("button", { name, exact: true }).click()
        const field = name => dialog.locator('[name="' + name + '"]')
        // Exercise every setting, including tables absent from the input file.
        const groups = [
            ["ブログ", { "site.title": "変更後のブログ", "site.description": "新しい説明", "site.language": "ja",
                "site.blogTopUrl": "/", "site.documentBaseUrl": "https://example.com/entries",
                "site.feedXmlUrl": "/rss.xml", "site.faviconUrl": "/icon.png" }],
            ["著者", { "author.name": "編集中の著者", "author.url": "/author", "author.iconUrl": "/author.png" }],
            ["記事の画像", { "images.thumbWidth": "256", "images.fullMaxWidth": "900", "images.jpegQuality": "0.75", "images.scaleMethod": "balanced" }],
            ["シェア画像", { "ogp.enabled": true, "ogp.width": "400", "ogp.height": "200", "ogp.backgroundColor": "#101112",
                "ogp.titleColor": "#eeeeee", "ogp.bodyColor": "#dddddd", "ogp.accentColor": "#ff7700",
                "ogp.fontPath": "", "ogp.authorIconPath": "" }],
            ["サイドバー", { "sidebar.recentEntryCount": "2" }],
            ["アーカイブ", { "archive.enabled": true, "archive.output": "all/index.html", "archive.url": "/all/" }],
            ["タグ", { "tags.enabled": true, "tags.output": "topics", "tags.url": "/topics/", "tags.relatedEntryCount": "1" }],
            ["CSS・JavaScript", { "assets.stylesheets": "/extra.css", "assets.scripts": "/extra.js" }],
            ["テンプレート", { "templates.directory": "theme" }],
            ["ファイルの場所", { "paths.documentRoot": "public/entries", "paths.indexHtml": "public/index.html", "paths.feedXml": "public/rss.xml" }],
        ]
        for (const [name, entries] of groups) {
            await open(name)
            for (const [key, value] of Object.entries(entries)) {
                if (typeof value === "boolean") await field(key).setChecked(value)
                else if (key === "images.scaleMethod") await field(key).selectOption(value)
                else await field(key).fill(value)
            }
        }
        await open("リンク")
        await dialog.getByRole("button", { name: "削除" }).click()
        await dialog.getByRole("button", { name: "リンクを追加" }).click()
        await dialog.getByLabel("リンクの表示名").fill("連絡先")
        await dialog.getByLabel("リンクの URL").fill("https://example.com/contact")
        await dialog.getByRole("button", { name: "保存して反映" }).click()
        await expect(dialog).toBeHidden({timeout: 30_000})
        await expect(page).toHaveURL(draftUrl)
        await expect(title).toHaveValue("書きかけの原稿")
        await expect(body).toContainText("書きかけの本文")
        await expect(preview.locator("header")).toContainText("変更後のブログ")
        await expect(preview.locator("article")).toContainText("編集中の著者")
        await tags.fill("近況")
        await expect(preview.getByRole("link", {name:"#近況"})).toBeVisible()
        await expect(preview.getByRole("link", {name: "連絡先"})).toHaveAttribute("href", "https://example.com/contact")
        await expect(preview.locator('link[rel=stylesheet]').first()).toHaveAttribute("href", "/entries/assets/pologen.css")
        await expect(preview.locator(".prose")).toHaveCSS("outline-style", "solid")
        await expect(library).toHaveTitle("変更後のブログ · Pologen")
        await expect(library.frameLocator("#site").locator("header")).toContainText("変更後のブログ")
        await expect(library.frameLocator("#site").getByRole("link", {name: "保存済みの記事"}).first()).toBeVisible()
        const source = fs.readFileSync(configPath, "utf8")
        expect(source).toContain("# Keep this note")
        expect(source).not.toContain("Old link")
        expect(source).not.toContain(directory)
        for (const name of ["entries/example/ogp.png", "entries/all/index.html", "entries/topics/index.html", "rss.xml"])
            expect(fs.existsSync(path.join(publicDir, name))).toBe(true)
        expect(fs.readFileSync(path.join(publicDir, "rss.xml"), "utf8")).not.toContain("書きかけの原稿")
        await page.setViewportSize({ width: 320, height: 680 })
        await page.getByRole("button", { name: "ブログ設定" }).click()
        await dialog.getByLabel("設定項目を選択").selectOption("templates")
        await expect(field("templates.directory")).toHaveValue("theme")
        await dialog.getByLabel("設定項目を選択").selectOption("site")
        await field("site.title").fill("競合する変更")
        fs.appendFileSync(configPath, "# 外部の変更\n")
        await dialog.getByRole("button", { name: "保存して反映" }).click()
        await expect(dialog.getByRole("alert")).toContainText("設定ファイルが更新")
        expect(fs.readFileSync(configPath,"utf8")).not.toContain("競合する変更")
        await dialog.getByRole("button", {name:"閉じる"}).click()
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320)
    } finally {
        await server.stop()
        fs.rmSync(directory, { recursive: true, force: true })
    }
})

test("reviews the blog's staged and unstaged changes without leaving the draft", async ({ page }) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-git-review-"))
    const git = (...args) => require("node:child_process").execFileSync("git", ["-C", directory,
        "-c", "user.name=Test", "-c", "user.email=test@example.invalid", "-c", "core.hooksPath=/dev/null",
        "-c", "commit.gpgsign=false", ...args])
    fs.mkdirSync(path.join(directory, "htdocs"))
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    const article = path.join(directory, "readme.md")
    fs.writeFileSync(article, "ブログの原文\n")
    const server = await startEditor(directory)
    try {
        await page.goto(server.url)
        await clickAndWaitForRender(page, "新しい記事", "/preview/")
        const title = page.getByRole("textbox", {name:"記事タイトル"})
        await title.fill("執筆中の原稿")
        const url = page.url()
        await page.getByRole("button", {name:"ブログの差分"}).click()
        const dialog = page.getByRole("dialog", {name:"ブログの差分"})
        await expect(dialog).toContainText("Git リポジトリが見つかりません")
        git("init", "-q"); git("add", "."); git("commit", "-qm", "initial")
        expect(git("ls-files", ".pologen").toString()).toBe("")
        const reload = dialog.getByRole("button", {name:"更新", exact:true})
        await reload.click()
        await expect(dialog).toContainText("未コミットの変更はありません")
        fs.writeFileSync(article, "ブログの原稿を保存\n")
        git("add", "readme.md")
        fs.writeFileSync(article, "ブログの原稿を推敲\n")
        fs.writeFileSync(path.join(directory, "htdocs/index.html"), "<h1>生成した記事</h1>\n")
        const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=", "base64")
        fs.writeFileSync(path.join(directory, "添付.png"), png)
        await reload.click()
        const detail = dialog.getByRole("region", {name:"ファイルの差分"})
        await expect(detail.locator(".remove")).toContainText("ブログの原稿を保存")
        await expect(detail.locator(".add")).toContainText("ブログの原稿を推敲")
        await expect(detail.locator(".add mark")).toHaveText("推敲")
        await dialog.getByRole("button", {name:/ステージ済み/}).click()
        await expect(detail.locator(".remove")).toContainText("ブログの原文")
        await expect(detail.locator(".add")).toContainText("ブログの原稿を保存")
        await page.setViewportSize({width:320, height:680})
        await dialog.getByRole("button", {name:/未ステージ/}).click()
        const picker = dialog.getByLabel("変更ファイルを選択")
        await picker.selectOption("htdocs/index.html")
        await expect(detail.locator(".add")).toContainText("<h1>生成した記事</h1>")
        await expect(detail.getByRole("heading", {name:"生成した記事"})).toHaveCount(0)
        await picker.selectOption("添付.png")
        await expect(detail.getByRole("img", {name:"変更後"})).toBeVisible()
        expect(await detail.locator("img").evaluate(image => image.complete && image.naturalWidth)).toBe(1)
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320)
        await dialog.getByRole("button", {name:"閉じる"}).click()
        await page.getByRole("button", {name:"編集に戻る"}).click()
        await expect(title).toHaveValue("執筆中の原稿")
        await expect(page).toHaveURL(url)
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("commits the reviewed files and retries a rejected push from the diff dialog", async ({ page }) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-push-"))
    const blog = path.join(directory, "blog"), remote = path.join(directory, "remote.git")
    fs.mkdirSync(blog)
    fs.mkdirSync(path.join(blog, "htdocs"))
    fs.copyFileSync("build/e2e-site/config.toml", path.join(blog, "config.toml"))
    fs.writeFileSync(path.join(blog, ".gitignore"), "/.pologen/\n")
    const git = (cwd, ...args) => require("node:child_process").execFileSync("git", ["-C", cwd, ...args], {encoding:"utf8"}).trim()
    git(directory, "init", "--bare", "-q", remote)
    git(blog, "init", "-q", "-b", "main")
    for (const [key, value] of Object.entries({"user.name":"Editor", "user.email":"editor@example.invalid",
        "commit.gpgsign":"false", "core.hooksPath":"/dev/null"})) git(blog, "config", key, value)
    git(blog, "add", ".")
    git(blog, "commit", "-qm", "initial")
    git(blog, "remote", "add", "origin", remote)
    git(blog, "push", "-qu", "origin", "main")
    const initial = git(remote, "rev-parse", "main")
    const server = await startEditor(blog)
    try {
        fs.writeFileSync(path.join(blog, "article.md"), "送信する本文\n")
        fs.writeFileSync(path.join(blog, "later.md"), "手元に残す原稿\n")
        await page.goto(server.url)
        await page.getByRole("button", {name:"ブログの差分"}).click()
        const dialog = page.getByRole("dialog", {name:"ブログの差分"})
        const file = dialog.getByRole("region", {name:"ファイルの差分"})
        await expect(file.getByRole("heading")).toHaveText("article.md")
        await dialog.getByRole("button", {name:"すべてステージ", exact:true}).click()
        await expect(dialog.getByRole("button", {name:"ステージ済み　2", exact:true})).toHaveAttribute("aria-pressed", "true")
        await dialog.getByRole("button", {name:/later\.md/}).click()
        await dialog.getByRole("button", {name:"ステージから外す", exact:true}).click()
        const message = dialog.getByRole("textbox", {name:"コミットメッセージ"})
        const submit = dialog.getByRole("button", {name:"コミットして push", exact:true})
        await expect(dialog).toContainText("main → origin/main")
        await expect(submit).toBeDisabled()
        await message.fill("ブログ記事を追加")
        fs.writeFileSync(path.join(blog, "article.md"), "次の編集\n")
        // Move the local receiving repository offline without changing the reviewed destination.
        fs.renameSync(remote, remote + ".offline")
        // Keep the post-push refresh in flight while the dialog is closed and reopened.
        let captureRefresh
        const pendingRefresh = new Promise(resolve => { captureRefresh = resolve })
        await page.route("**/api/git/changes", captureRefresh, {times: 1})
        await submit.click()
        await expect(dialog.getByRole("status")).toContainText("手元にコミット済み")
        const first = git(blog, "rev-parse", "HEAD")
        expect(git(blog, "show", "HEAD:article.md")).toBe("送信する本文")
        expect(git(blog, "diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD")).toBe("article.md")
        fs.renameSync(remote + ".offline", remote)
        expect(git(remote, "rev-parse", "main")).toBe(initial)
        const refresh = await pendingRefresh
        await dialog.getByRole("button", {name:"閉じる"}).click()
        await page.getByRole("button", {name:"ブログの差分"}).click()
        await refresh.continue()
        await expect(dialog.locator("#diffPushHead")).toContainText(first.slice(0, 8) + "　ブログ記事を追加")
        await dialog.getByRole("button", {name:"既存のコミットを push"}).click()
        await expect(dialog.getByRole("status")).toContainText("origin/main に push しました")
        expect(git(remote, "rev-parse", "main")).toBe(first)
        await expect(dialog.getByRole("button", {name:"既存のコミットを push"})).toBeHidden()
        await dialog.getByRole("button", {name:/article\.md/}).click()
        await dialog.getByRole("button", {name:"このファイルをステージ", exact:true}).click()
        await message.fill("本文を更新")
        await submit.click()
        await expect(dialog.getByRole("status")).toContainText("origin/main に push しました")
        expect(git(remote, "show", "main:article.md")).toBe("次の編集")
        expect(git(remote, "rev-list", "--count", "main")).toBe("3")
        expect(git(blog, "status", "--porcelain")).toBe("?? later.md")
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("rebuilds from the blog toolbar and shows the generated pages and Git changes", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-rebuild-"))
    const output = path.join(directory, "htdocs")
    const post = path.join(output, "post")
    fs.mkdirSync(post, {recursive:true})
    const config = path.join(directory, "config.toml")
    fs.copyFileSync("build/e2e-site/config.toml", config)
    fs.writeFileSync(path.join(output, "index.html"), "<h1>再生成前</h1>")
    fs.writeFileSync(path.join(post, "index.md"), "title:\n")
    fs.writeFileSync(path.join(directory, ".gitignore"), "/.pologen/\n")
    require("node:child_process").execFileSync("git", ["-C", directory, "init", "-q"])
    const server = await startEditor(directory)
    try {
        await page.goto(server.url)
        await expect(page.frameLocator("#site").getByRole("heading", {name:"再生成前"})).toBeVisible()
        await page.getByRole("button", {name:"新しい記事"}).click()
        await page.getByRole("textbox", {name:"記事タイトル"}).fill("編集中の下書き")
        await page.getByRole("link", {name:"ブログに戻る"}).click()

        const rebuild = page.getByRole("button", {name:"ブログを再生成", exact:true})
        const confirmation = page.getByRole("dialog", {name:"ブログを再生成しますか？"})
        let rebuildRequests = 0
        page.on("request", req => {
            if (req.method() === "POST" && new URL(req.url()).pathname === "/api/rebuild") rebuildRequests++
        })
        const previousIndex = fs.readFileSync(path.join(output, "index.html"), "utf8")
        await rebuild.click()
        await expect(confirmation).toHaveAccessibleDescription(/Responsive fixture.*手元のページと RSS/)
        const cancel = confirmation.getByRole("button", {name:"キャンセル"})
        await expect(cancel).toBeFocused()
        await cancel.click()
        await expect(rebuild).toBeFocused()
        await rebuild.click()
        await page.keyboard.press("Escape")
        await expect(confirmation).toBeHidden()
        expect(rebuildRequests).toBe(0)
        expect(fs.readFileSync(path.join(output, "index.html"), "utf8")).toBe(previousIndex)
        expect(fs.existsSync(path.join(output, "feed.xml"))).toBe(false)

        await rebuild.click()
        await confirmation.getByRole("button", {name:"再生成する"}).click()
        await expect(page.getByRole("alert")).toContainText("ブログを再生成できませんでした")
        expect(rebuildRequests).toBe(1)
        await expect(rebuild).toBeEnabled()
        fs.writeFileSync(path.join(post, "index.md"), "title: 再生成した記事\n\n本文")
        const settings = fs.readFileSync(config, "utf8").replace('title = "Responsive fixture"', 'title = "手元のブログ"')
        fs.writeFileSync(config, settings)
        const modified = fs.statSync(config).mtimeMs
        await rebuild.click()
        await clickAndWaitForRender(page, "再生成する", "/api/rebuild")
        expect(rebuildRequests).toBe(2)
        await expect(page.getByRole("status")).toHaveText("ブログを再生成しました。")
        await expect(page).toHaveTitle("手元のブログ · Pologen")
        await expect(page.frameLocator("#site").getByRole("link", {name:"再生成した記事"}).first()).toBeVisible()
        const feed = fs.readFileSync(path.join(output, "feed.xml"), "utf8")
        expect(feed).toContain("再生成した記事")
        expect(feed).not.toContain("編集中の下書き")
        expect(fs.readFileSync(config, "utf8")).toBe(settings)
        expect(fs.statSync(config).mtimeMs).toBe(modified)

        await page.goto(server.url + "?article=post")
        for (const width of [320, 521, 701, 820, 901, 1280]) {
            await page.setViewportSize({width, height:800})
            await expect(rebuild).toBeInViewport()
            expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
        }
        await page.getByRole("button", {name:"ブログの差分"}).click()
        const dialog = page.getByRole("dialog", {name:"ブログの差分"})
        await dialog.getByText(/^生成ファイル（/).click()
        await dialog.getByRole("button", {name:/feed\.xml/}).click()
        await expect(dialog.getByRole("region", {name:"ファイルの差分"})).toContainText("再生成した記事")
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})

test("embedded posts render on a separate content origin in the draft and the blog view", async ({page}) => {
    test.setTimeout(90_000)
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "pologen-embed-"))
    fs.mkdirSync(path.join(directory, "htdocs"))
    fs.copyFileSync("build/e2e-site/config.toml", path.join(directory, "config.toml"))
    const server = await startEditor(directory)
    try {
        // Exercise the widget/frame handshake with a deterministic response from the provider.
        let announceWidget = true
        await page.route("https://platform.x.com/widgets.js", route => route.fulfill({
            contentType: "application/javascript",
            body: `const quote = document.querySelector("blockquote.twitter-tweet");
                const frame = document.createElement("iframe");
                frame.title = "X Post";
                frame.hidden = true;
                frame.src = "https://platform.twitter.com/embed/Tweet.html?parent=" + encodeURIComponent(location.origin);
                window.addEventListener("message", event => {
                    if (event.source === frame.contentWindow && event.origin === "https://platform.twitter.com" && event.data === "ready") {
                        frame.hidden = false;
                        quote.hidden = true;
                    }
                });
                quote.after(frame);`,
        }))
        await page.route("https://platform.twitter.com/embed/Tweet.html?*", route => route.fulfill({
            contentType: "text/html",
            body: '<p>Widget ready</p>' + (announceWidget
                ? '<script>parent.postMessage("ready", new URLSearchParams(location.search).get("parent"))</script>' : ''),
        }))
        await page.goto(server.url)
        await page.getByRole("button", {name:"新しい記事"}).click()
        await page.getByRole("textbox", {name:"記事タイトル"}).fill("埋め込みの確認")
        await page.getByRole("textbox", {name:"記事本文"}).fill(
            '<blockquote class="twitter-tweet"><p>投稿本文</p><a href="https://x.com/Yappo/status/2028992900303077546">日付</a></blockquote>\n' +
            '<script async src="https://platform.x.com/widgets.js" charset="utf-8"></script>')
        const preview = articlePreview(page)
        await expect(preview.frameLocator('iframe[title="X Post"]').getByText("Widget ready")).toBeVisible({timeout:30_000})
        // A widget can finish loading its HTML before it has drawn the post.
        announceWidget = false
        await page.getByRole("textbox", {name:"記事タイトル"}).fill("埋め込みを編集中")
        const pending = page.frameLocator("#proof").frameLocator("iframe[inert]")
        const widgetBody = pending.frameLocator('iframe[title="X Post"]').locator("body")
        await expect(widgetBody).toHaveText("Widget ready")
        await pending.locator("body").evaluate(() => new Promise(resolve =>
            requestAnimationFrame(() => requestAnimationFrame(resolve))))
        await expect(preview.locator("h1")).toHaveText("埋め込みの確認")
        await expect(preview.frameLocator('iframe[title="X Post"]').getByText("Widget ready")).toBeVisible()
        await widgetBody.evaluate(() => parent.postMessage("ready", new URLSearchParams(location.search).get("parent")))
        await expect(preview.locator("h1")).toHaveText("埋め込みを編集中")
        await expect(preview.frameLocator('iframe[title="X Post"]').getByText("Widget ready")).toBeVisible()
        announceWidget = true
        const origin = await preview.locator("body").evaluate(() => self.origin)
        expect(origin).toBe(new URL(await page.locator("#proof").getAttribute("src")).origin)
        expect(origin).not.toBe(new URL(server.url).origin)
        const listOnContentPort = await page.request.post(origin + "/api/list", {
            headers: {"X-Pologen-Editor":"1"}, data: {},
        })
        expect(listOnContentPort.ok()).toBe(false)
        expect((await page.request.get(server.url + "view")).status()).toBe(404)

        await page.getByRole("button", {name:"記事生成", exact:true}).click()
        await page.getByLabel("URL に使う記事名").fill("embedded-post")
        await clickAndWaitForRender(page, "生成する", "/api/publish")
        const site = page.frameLocator("#site")
        await expect(site.frameLocator('iframe[title="X Post"]').getByText("Widget ready")).toBeVisible()
        expect(await site.locator("body").evaluate(() => self.origin)).toBe(origin)
        await site.getByRole("link", {name:"Responsive fixture"}).click()
        await expect(page).toHaveURL(server.url)
    } finally {
        await server.stop()
        fs.rmSync(directory, {recursive:true, force:true})
    }
})
