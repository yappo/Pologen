package jp.yappo.pologen.infrastructure.editor

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpHandler
import jp.yappo.pologen.domain.support.sha256Hex
import jp.yappo.pologen.infrastructure.util.isPrivateSiteComponent
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

internal class EditorServer(private val site: EditorWorkspace) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    // Embedded widgets need a real origin. Keep article scripts on a port that serves no editor APIs.
    private val content = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    // Both origins read the same workspace. Serialize previews with saves, builds and settings changes.
    private val requests = Executors.newSingleThreadExecutor()
    val port: Int get() = server.address.port

    fun start() {
        val routes = EditorRoutes(site, "http://127.0.0.1:$port", "http://127.0.0.1:${content.address.port}")
        server.createContext("/", routes)
        content.createContext("/", routes::handleContent)
        server.executor = requests
        content.executor = requests
        content.start()
        server.start()
    }

    override fun close() {
        server.stop(0)
        content.stop(0)
        requests.shutdownNow()
    }
}

internal class EditorRoutes(
    private val site: EditorWorkspace,
    private val editorOrigin: String,
    private val contentOrigin: String,
) : HttpHandler {
    // Existing pages can still reference the original site-root asset URLs.
    private val bundledAssets = setOf("/assets/pologen.css", "/assets/pologen.js")

    private val pushing = java.util.concurrent.atomic.AtomicBoolean()

    override fun handle(exchange: HttpExchange) {
        val git = BlogGitDiff(site.paths.configBaseDir, site.root)
        val serve = { handleRequest(exchange) { routeEditor(it, git) } }
        if (exchange.requestURI.path == "/api/git/push") {
            // A remote can take time to respond. Keep draft autosaves on the normal server thread.
            if (pushing.compareAndSet(false, true)) {
                Thread.startVirtualThread {
                    try { serve() } finally { pushing.set(false) }
                }
            } else handleRequest(exchange) { throw EditConflict("push を実行中です。完了してから更新してください。") }
        } else serve()
    }

    fun handleContent(exchange: HttpExchange) = handleRequest(exchange, ::routeContent)

    private fun handleRequest(exchange: HttpExchange, route: (HttpExchange) -> Unit) {
        exchange.use {
            try {
                require(exchange.requestHeaders.getFirst("Host") == "127.0.0.1:${exchange.localAddress.port}")
                exchange.responseHeaders.set("Cache-Control", "no-store")
                exchange.responseHeaders.set("X-Content-Type-Options", "nosniff")
                route(exchange)
            } catch (ex: Exception) {
                if (exchange.responseCode == -1) {
                    val code = when (ex) {
                        is NoSuchFileException -> 404
                        is EditConflict -> 409
                        else -> 400
                    }
                    exchange.text(ex.message ?: "リクエストに失敗しました", code = code)
                }
            }
        }
    }

    private fun routeEditor(http: HttpExchange, git: BlogGitDiff) {
        val path = http.requestURI.path
        if (path.startsWith("/api/")) {
            require(http.requestMethod == "POST" && http.requestHeaders.getFirst("X-Pologen-Editor") == "1")
            val origin = http.requestHeaders.getFirst("Origin")
            require(origin == null || origin == "http://127.0.0.1:${http.localAddress.port}")
            val result: Any = if (path == "/api/image") {
                mapOf("filename" to site.upload(http.query("id"), http.readLimited(40 * 1024 * 1024)))
            } else {
                val req = json.fromJson(String(http.readLimited(16 * 1024 * 1024), Charsets.UTF_8), JsonObject::class.java)
                when (path) {
                    "/api/git/changes" -> git.overview()
                    "/api/git/file" -> git.detail(req["stage"].asString, req["path"].asString)
                    "/api/git/stage" -> {
                        git.changeStage(req["stage"].asString, req["paths"].asJsonArray.map { it.asString }, req["revision"].asString)
                        emptyMap<String, String>()
                    }
                    "/api/git/commit" -> git.commit(req["revision"].asString, req["message"].asString)
                    "/api/git/push" -> mapOf("head" to git.push(req["head"].asString, req["targetId"].asString))
                    "/api/settings" -> site.settingsDocument()
                    "/api/settings/save" -> site.applySettings(req["revision"].asString, req["source"].asString)
                    "/api/rebuild" -> {
                        site.rebuild()
                        emptyMap<String, String>()
                    }
                    "/api/list" -> mapOf(
                        "title" to site.settings.site.title, "tagsEnabled" to site.settings.tags.enabled,
                        "articles" to site.articles(), "drafts" to site.drafts(), "contentOrigin" to contentOrigin,
                    )
                    "/api/open" -> site.open(req.get("article")?.asString)
                    "/api/draft" -> site.read(req["id"].asString)
                    "/api/save" -> site.save(req["id"].asString, req["revision"].asLong, req["source"].asString)
                    "/api/discard" -> {
                        site.discard(req["id"].asString, req["revision"].asLong)
                        emptyMap<String, String>()
                    }
                    "/api/suggest" -> mapOf("date" to LocalDate.now(ZoneId.of("Asia/Tokyo")).toString())
                    "/api/publish" -> mapOf("article" to site.publish(req["id"].asString, req["revision"].asLong, req["path"].asString))
                    else -> throw NoSuchFileException(path)
                }
            }
            http.text(json.toJson(result), "application/json")
            return
        }
        require(http.requestMethod == "GET")
        when {
            path == "/" -> {
                http.responseHeaders.set("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-src $contentOrigin; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")
                http.resource("editor/index.html", "text/html")
            }
            path in setOf("/editor.js", "/editor.css", "/diff.css") -> http.resource("editor$path", mime(path))
            else -> throw NoSuchFileException(path)
        }
    }

    private fun routeContent(http: HttpExchange) {
        require(http.requestMethod == "GET")
        val path = http.requestURI.path
        // The index can live beside the private draft store or the blog repository.
        if (path.split('/').any(::isPrivateSiteComponent)) throw NoSuchFileException(path)
        when {
            path in setOf("/editor.css", "/preview.js") -> http.resource("editor$path", mime(path))
            path == "/preview-shell" -> http.page("""
                <!doctype html><html lang="ja"><head><meta charset="UTF-8"><title>記事プレビュー</title>
                <style>
                html,body { margin:0; height:100%; overflow:hidden; }
                iframe { position:absolute; inset:0; width:100%; height:100%; border:0; background:white; }
                iframe[inert] { opacity:0; pointer-events:none; }
                </style></head><body><script src="/preview.js" data-editor-origin="$editorOrigin"></script></body></html>
            """.trimIndent())
            path == "/view" -> {
                val post = http.optionalQuery("article")
                if (post != null && site.articles().none { it.path == post }) throw NoSuchFileException(post)
                val page = if (post == null) site.paths.indexHtml else inside(site.root, Path.of(post).resolve("index.html").toString())
                val pageBase = if (post == null) site.settings.site.blogTopUrl else
                    site.settings.site.documentBaseUrl.trimEnd('/') + "/" + encodePath(post) + "/"
                val html = if (Files.isRegularFile(page)) Files.readString(page) else fallbackIndex()
                http.page(localPage(html, pageBase))
            }
            path.startsWith("/preview/") -> {
                val (id, rest) = path.removePrefix("/preview/").split('/', limit = 2).let { it.first() to it.getOrElse(1) { "" } }
                if (rest.isEmpty()) {
                    val preview = Jsoup.parse(site.preview(id))
                    preview.outputSettings().prettyPrint(false)
                    attachLocalFeed(preview, preview = true)
                    markPreviewScrollAnchors(preview)
                    http.page(preview.outerHtml(), nestedPreview = true)
                } else http.asset(site.previewAsset(id, rest) ?: throw NoSuchFileException(rest))
            }
            path in bundledAssets -> http.resource(path.drop(1), mime(path))
            path.startsWith(site.publicPrefix + "/") && path.removePrefix(site.publicPrefix) in bundledAssets ->
                http.resource(path.removePrefix(site.publicPrefix).drop(1), mime(path))
            else -> {
                val relative = path.trimStart('/')
                val asset = if (site.publicPrefix.isEmpty() || path.startsWith(site.publicPrefix + "/")) {
                    inside(site.root, path.removePrefix(site.publicPrefix).trimStart('/'))
                } else inside(site.paths.indexHtml.parent, relative)
                http.asset(asset)
            }
        }
    }

    private fun fallbackIndex(): String {
        val doc = Jsoup.parse("""
            <!doctype html><html lang="ja"><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <link rel="stylesheet" href="/editor.css"></head><body><main class="library-page">
            <header><h1></h1></header><h2>記事一覧</h2><ul></ul></main></body></html>
        """.trimIndent())
        doc.title(site.settings.site.title)
        doc.selectFirst("h1")!!.text(site.settings.site.title)
        if (site.settings.site.description.isNotBlank()) {
            doc.selectFirst("header")!!.appendElement("p").text(site.settings.site.description)
        }
        val list = doc.selectFirst("ul")!!
        val articles = site.articles()
        if (articles.isEmpty()) list.parent()!!.appendElement("p").text("まだ記事がありません。上の「新しい記事」から書きはじめられます。")
        articles.forEach { entry ->
            list.appendElement("li").appendElement("a")
                .attr("href", site.settings.site.documentBaseUrl.trimEnd('/') + "/" + encodePath(entry.path) + "/").text(entry.title)
        }
        return doc.outerHtml()
    }

    private fun localPage(html: String, base: String): String {
        val doc = Jsoup.parse(html, URI(site.settings.site.documentBaseUrl).resolve(base).toString())
        attachLocalFeed(doc, preview = false)
        val articleBase = URI(site.settings.site.documentBaseUrl)
        val articles = site.articles().mapTo(mutableSetOf()) { it.path }
        val origin = URI(site.settings.site.documentBaseUrl).resolve("/")
        for (link in doc.select("a[href]")) {
            if (link.attr("href").startsWith("#")) continue
            val uri = runCatching { URI(link.absUrl("href")) }.getOrNull() ?: continue
            val post = uri.path.orEmpty().removePrefix(site.publicPrefix + "/").trim('/')
            if (uri.authority == origin.authority && uri.path.orEmpty().startsWith(site.publicPrefix + "/") && post in articles) {
                link.attr("href", "$editorOrigin/?article=" + URLEncoder.encode(post, Charsets.UTF_8)).attr("target", "_top")
            } else if (uri == articleBase.resolve(site.settings.site.blogTopUrl)) {
                link.attr("href", "$editorOrigin/").attr("target", "_top")
            } else {
                link.attr("href", uri.toString()).attr("target", "_blank").attr("rel", "noopener")
            }
        }
        doc.select("[src],link[href],[data-full-src]").forEach { element ->
            for (key in listOf("src", "href", "data-full-src")) {
                if (!element.hasAttr(key) || element.attr(key).isEmpty()) continue
                val uri = runCatching { URI(element.absUrl(key)) }.getOrNull() ?: continue
                if (uri.authority == origin.authority) element.attr(key, uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: ""))
            }
        }
        return doc.outerHtml()
    }

    private fun markPreviewScrollAnchors(doc: Document) {
        // Identify unchanged blocks before images and third-party widgets modify the rendered DOM.
        val occurrences = mutableMapOf<String, Int>()
        for (block in doc.select("h1,h2,h3,h4,h5,h6,p,li,pre,blockquote,figure,img,iframe,tr,footer")) {
            val fingerprint = sha256Hex(block.outerHtml()).take(24)
            val occurrence = occurrences.merge(fingerprint, 1, Int::plus)
            val key = "$fingerprint-$occurrence"
            block.attr("data-pologen-scroll-anchor", key)
            if (block.hasClass("twitter-tweet") && block.tagName() == "blockquote") {
                // The widget replaces its source element. Comments preserve its bounds without affecting layout.
                block.before(Comment("pologen-widget-start:$key"))
                block.after(Comment("pologen-widget-end:$key"))
            }
        }
    }

    private fun attachLocalFeed(doc: Document, preview: Boolean) {
        val list = doc.selectFirst("[data-recent-posts]") ?: return
        // Sandboxed editor frames cannot fetch the feed from the published origin.
        val feed = site.paths.feedXml
        list.attr("data-local-feed", if (Files.isRegularFile(feed)) Files.readString(feed) else "")
        if (preview) {
            doc.selectFirst("article h1")?.let { list.attr("data-draft-title", it.text()) }
        } else {
            list.attr("data-editor-base", site.settings.site.documentBaseUrl.trimEnd('/') + "/")
            list.attr("data-editor-origin", editorOrigin)
        }
    }

    private fun encodePath(path: String) = URI(null, null, "/$path", null).rawPath.removePrefix("/")

    private fun HttpExchange.optionalQuery(name: String): String? =
        requestURI.rawQuery?.split('&')?.firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=')?.let { URLDecoder.decode(it, Charsets.UTF_8) }

    private fun HttpExchange.query(name: String) = requireNotNull(optionalQuery(name))
    private fun HttpExchange.readLimited(limit: Int): ByteArray = requestBody.readNBytes(limit + 1).also {
        require(it.size <= limit) { "ファイルが大きすぎます" }
    }

    private fun HttpExchange.page(html: String, nestedPreview: Boolean = false) {
        val ancestors = if (nestedPreview) "$editorOrigin 'self'" else editorOrigin
        responseHeaders.set("Content-Security-Policy", "sandbox allow-scripts allow-same-origin allow-popups allow-top-navigation-by-user-activation; frame-ancestors $ancestors; form-action 'none'")
        text(html, "text/html")
    }

    private fun HttpExchange.asset(path: Path) {
        val type = mime(path.toString())
        require(type != "application/octet-stream" && Files.isRegularFile(path))
        responseHeaders.set("Cross-Origin-Resource-Policy", "same-origin")
        responseHeaders.set("Content-Security-Policy", "sandbox")
        responseHeaders.set("Content-Type", type)
        sendResponseHeaders(200, Files.size(path))
        Files.newInputStream(path).use { it.copyTo(responseBody) }
    }

    private fun HttpExchange.resource(name: String, type: String) {
        val data = EditorServer::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes() }
            ?: throw NoSuchFileException(name)
        responseHeaders.set("Content-Type", type)
        sendResponseHeaders(200, data.size.toLong())
        responseBody.write(data)
    }

    private fun HttpExchange.text(value: String, type: String = "text/plain", code: Int = 200) {
        val bytes = value.toByteArray()
        responseHeaders.set("Content-Type", "$type; charset=utf-8")
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun mime(path: String) = when (path.substringAfterLast('.').lowercase()) {
        "js" -> "application/javascript"
        "css" -> "text/css"
        "jpg", "jpeg" -> "image/jpeg"
        "png", "gif", "webp", "avif", "svg", "ico" -> if (path.endsWith(".svg")) "image/svg+xml" else "image/" + path.substringAfterLast('.')
        "woff", "woff2" -> "font/" + path.substringAfterLast('.')
        else -> "application/octet-stream"
    }
}
