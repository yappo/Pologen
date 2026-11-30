const { expect, test } = require("@playwright/test")

const articleUrl = "http://127.0.0.1:4174/post/"

test("mobile layout uses the viewport without horizontal overflow", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(articleUrl)

    await expect(page.locator('meta[name="viewport"]')).toHaveAttribute(
        "content",
        "width=device-width,initial-scale=1",
    )
    await expect(page.getByTestId("entry-layout")).toHaveCSS("flex-direction", "column")
    const dimensions = await page.evaluate(() => ({
        clientWidth: document.documentElement.clientWidth,
        scrollWidth: document.documentElement.scrollWidth,
    }))
    expect(dimensions.scrollWidth).toBe(dimensions.clientWidth)
})

test("desktop table of contents is the last sidebar card and stays visible while scrolling", async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 })
    await page.goto(articleUrl)

    const toc = page.getByTestId("toc-card")
    await expect(page.locator("aside > :last-child")).toHaveAttribute("data-testid", "toc-card")
    await expect(page.locator("[data-recent-posts] time").first()).toBeAttached()
    await expect(toc).toHaveCSS("position", "sticky")
    await toc.evaluate(card => window.scrollBy(0, card.getBoundingClientRect().top + 100))
    await expect.poll(async () => Math.round((await toc.boundingBox()).y)).toBe(16)
})

test("article and index sidebars read every RSS item and keep the index link if loading fails", async ({ page }) => {
    for (const url of [articleUrl, new URL("/", articleUrl).href]) {
        await page.goto(url)
        const posts = page.locator("[data-recent-posts]")
        await expect(posts.getByRole("link")).toHaveCount(12)
        await expect(posts.getByRole("link").first()).toHaveText("Responsive article")
        await expect(posts.getByRole("link").last()).toHaveText("Earlier article 1")
        await expect(posts.locator("time").first()).toContainText("JST")
        await expect(posts.locator('[aria-current="page"]')).toHaveCount(url === articleUrl ? 1 : 0)
    }
    await page.route("**/feed.xml", route => route.fulfill({status: 404, body: ""}))
    const failedFeed = page.waitForResponse(response => response.url().endsWith("/feed.xml"))
    await page.goto(articleUrl)
    await failedFeed
    await expect(page.locator("[data-recent-posts]").getByRole("link", {name:"記事一覧へ"})).toHaveAttribute("href", "/")
})
