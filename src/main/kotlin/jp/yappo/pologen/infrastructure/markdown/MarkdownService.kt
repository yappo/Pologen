package jp.yappo.pologen.infrastructure.markdown

import jp.yappo.pologen.application.port.EntrySource
import jp.yappo.pologen.domain.config.Configuration
import jp.yappo.pologen.domain.config.EntryImageMeta
import jp.yappo.pologen.domain.config.EntryMeta
import jp.yappo.pologen.domain.config.SidebarConfig
import jp.yappo.pologen.domain.model.Entry
import jp.yappo.pologen.domain.model.TaggedArticle
import jp.yappo.pologen.domain.model.relatedArticles
import jp.yappo.pologen.domain.support.convertToRssDateTimeFormat
import jp.yappo.pologen.domain.support.currentDateTimeInJST
import jp.yappo.pologen.domain.support.resolveDocumentUrl
import jp.yappo.pologen.domain.support.sha256Hex
import jp.yappo.pologen.domain.support.stripHtml
import jp.yappo.pologen.domain.support.truncateSummary
import jp.yappo.pologen.infrastructure.util.articleImagePath
import jp.yappo.pologen.infrastructure.util.isPrivateSiteComponent
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.ZoneId
import java.util.Comparator
import kotlin.io.path.isRegularFile

class MarkdownService(
    private val imageProcessor: MarkdownImageProcessor = MarkdownImageProcessor(),
    private val metaStore: EntryMetaStore = EntryMetaStore(),
    private val ogpImageService: OgpImageService = OgpImageService(),
) : EntrySource {
    override fun collectEntries(configuration: Configuration, documentRoot: Path, configBaseDir: Path): List<Entry> {
        return collectEntries(configuration, documentRoot, documentRoot, configBaseDir)
    }

    fun collectEntries(conf: Configuration, rootDirPath: Path, dirPath: Path, configBaseDir: Path): List<Entry> {
        val newEntryPublishDate = currentDateTimeInJST()
        val drafts = discoverMarkdownFiles(dirPath).map { filePath ->
            createDraft(rootDirPath, filePath, newEntryPublishDate)
        }
        val customTemplate = conf.templates.directory != null
        val renderConfiguration = conf.copy(assets = conf.pageAssets, sidebar = if (customTemplate) conf.sidebar else SidebarConfig())
        val renderConfigSha256 = sha256Hex(
            "$ENTRY_CACHE_VERSION|${templateFingerprint(conf, configBaseDir)}|${configBaseDir.toAbsolutePath().normalize()}|$renderConfiguration"
        )
        // Only articles containing Markdown images need new HTML for captions.
        val imageRenderConfigSha256 = sha256Hex("$renderConfigSha256|image-captions-v2")
        // Custom templates can still embed model.recentEntries in their HTML.
        val recentDigest = if (customTemplate) {
            sha256Hex(drafts.take(conf.sidebar.recentEntryCount).joinToString("\u0000") { it.navigationData() })
        } else ""
        return drafts.map { draft ->
            val related = if (conf.tags.enabled) relatedArticles(drafts, draft, conf.tags.relatedEntryCount) else emptyList()
            val navigationSha256 = sha256Hex(buildString {
                append(draft.urlPath).append('\u0000').append(draft.publishDate).append('\u0000').append(recentDigest)
                for (entry in related) {
                    append('\u0000').append(entry.navigationData())
                    if (customTemplate) append('\u0000').append(entry.sourceSha256) // Custom templates also receive the summary.
                }
            })
            val fingerprint = if (draft.markdown.contains("![")) imageRenderConfigSha256 else renderConfigSha256
            if (canReuse(draft, rootDirPath, conf, fingerprint, navigationSha256)) {
                reuseEntry(draft, conf)
            } else {
                loadMarkdown(conf, draft, rootDirPath, configBaseDir, fingerprint, navigationSha256)
            }
        }
    }

    private fun discoverMarkdownFiles(dirPath: Path): List<Path> = buildList {
        val indexMdFile = dirPath.resolve("index.md")
        if (indexMdFile.isRegularFile(NOFOLLOW_LINKS)) {
            add(indexMdFile)
        }
        Files.list(dirPath).use { children ->
            children
                .sorted(Comparator.reverseOrder())
                .filter { Files.isDirectory(it, NOFOLLOW_LINKS) && !isPrivateSiteComponent(it.fileName.toString()) }
                .forEach { child -> addAll(discoverMarkdownFiles(child)) }
        }
    }

    private fun createDraft(rootDirPath: Path, filePath: Path, newEntryPublishDate: String): EntryDraft {
        val article = ArticleSource.parse(Files.readAllLines(filePath))
        require(article.title.isNotBlank()) {
            "The first line of $filePath must contain an article title, either as plain text or as: title: Your Title"
        }
        val relativePath = rootDirPath.relativize(filePath.parent).toString().replace(File.separatorChar, '/')
        val urlPath = "/${if (relativePath.isBlank()) "" else "$relativePath/"}"
        val metaFilePath = filePath.parent.resolve("meta.toml")
        val existingMeta = metaStore.read(metaFilePath)
        return EntryDraft(
            filePath = filePath,
            metaFilePath = metaFilePath,
            title = article.title,
            markdown = article.body,
            urlPath = urlPath,
            sourceSha256 = sha256Hex(filePath),
            existingMeta = existingMeta,
            publishDate = existingMeta?.publishDate ?: newEntryPublishDate,
            tags = article.tags,
        )
    }

    private fun canReuse(
        draft: EntryDraft,
        root: Path,
        conf: Configuration,
        renderConfigSha256: String,
        navigationSha256: String,
    ): Boolean {
        val meta = draft.existingMeta ?: return false
        if (meta.generatorVersion != ENTRY_CACHE_VERSION ||
            meta.sourceSha256 != draft.sourceSha256 ||
            meta.renderConfigSha256 != renderConfigSha256 ||
            meta.navigationSha256 != navigationSha256 ||
            meta.title == null ||
            meta.title != draft.title ||
            meta.summary == null ||
            meta.indexSummary == null ||
            meta.tags != draft.tags ||
            !draft.filePath.parent.resolve("index.html").isRegularFile(NOFOLLOW_LINKS)
        ) {
            return false
        }
        if (conf.ogp.enabled && !draft.filePath.parent.resolve("ogp.png").isRegularFile(NOFOLLOW_LINKS)) {
            return false
        }
        if (draft.markdown.contains("![") && meta.images.isEmpty()) {
            return false
        }
        return meta.images.all { imageCacheIsValid(root, draft.filePath.parent, it) }
    }

    private fun imageCacheIsValid(root: Path, entryDir: Path, image: EntryImageMeta): Boolean {
        val source = articleImagePath(root, entryDir, image.sourcePath) ?: return false
        return source.isRegularFile() &&
            sha256Hex(source) == image.sourceSha256 &&
            articleImagePath(entryDir, entryDir, image.fullPath)?.isRegularFile() == true &&
            articleImagePath(entryDir, entryDir, image.thumbPath)?.isRegularFile() == true
    }

    private fun reuseEntry(draft: EntryDraft, conf: Configuration): Entry {
        val meta = requireNotNull(draft.existingMeta)
        val ogpPath = draft.filePath.parent.resolve("ogp.png")
        return Entry(
            filePath = draft.filePath,
            urlPath = draft.urlPath,
            title = requireNotNull(meta.title),
            publishDate = rssDate(meta.publishDate, GMT),
            publishDateLocal = rssDate(meta.publishDate, JST),
            markdown = "",
            html = "",
            body = requireNotNull(meta.indexSummary),
            ogpImageUrl = if (conf.ogp.enabled && ogpPath.isRegularFile()) {
                resolveDocumentUrl(conf.site.documentBaseUrl, "${draft.urlPath}ogp.png")
            } else {
                null
            },
            ogpDescription = if (conf.ogp.enabled) meta.summary else null,
            toc = meta.toc,
            needsRender = false,
            tags = meta.tags,
        )
    }

    private fun loadMarkdown(
        conf: Configuration,
        draft: EntryDraft,
        root: Path,
        configBaseDir: Path,
        renderConfigSha256: String,
        navigationSha256: String,
    ): Entry {
        val renderedMarkdown = imageProcessor.process(
            draft.markdown,
            draft.filePath.parent,
            conf.images,
            draft.existingMeta?.images.orEmpty(),
        ) { articleImagePath(root, draft.filePath.parent, it) }
        val html = renderedMarkdown.html
        val body = stripHtml(html)
        val indexSummary = if (body.length > 140) body.take(140) + "..." else body
        val metaState = metaStore.synchronize(
            metaFilePath = draft.metaFilePath,
            body = body,
            title = draft.title,
            summary = truncateSummary(body),
            toc = renderedMarkdown.toc,
            indexSummary = indexSummary,
            sourceSha256 = draft.sourceSha256,
            renderConfigSha256 = renderConfigSha256,
            navigationSha256 = navigationSha256,
            images = renderedMarkdown.images,
            tags = draft.tags,
            initialPublishDate = draft.publishDate,
            existingMeta = draft.existingMeta,
        )
        val ogpMetadata = ogpImageService.prepare(
            conf,
            metaState,
            body,
            draft.title,
            draft.filePath,
            draft.urlPath,
            configBaseDir,
        )
        return Entry(
            filePath = draft.filePath,
            urlPath = draft.urlPath,
            title = draft.title,
            publishDate = rssDate(metaState.meta.publishDate, GMT),
            publishDateLocal = rssDate(metaState.meta.publishDate, JST),
            markdown = draft.markdown,
            html = html,
            body = body,
            ogpImageUrl = ogpMetadata.imageUrl,
            ogpDescription = ogpMetadata.description,
            toc = renderedMarkdown.toc,
            tags = draft.tags,
        )
    }

    private fun rssDate(value: String, zoneId: ZoneId): String = convertToRssDateTimeFormat(value, JST, zoneId)

    private fun templateFingerprint(conf: Configuration, configBaseDir: Path): String {
        val customDirectory = conf.templates.directory?.let { configuredPath ->
            val path = Path.of(configuredPath)
            if (path.isAbsolute) path.normalize() else configBaseDir.resolve(path).normalize()
        }
        if (customDirectory != null) {
            val fingerprints = templateNames(conf).map { templateName ->
                val templatePath = customDirectory.resolve(templateName)
                require(templatePath.isRegularFile()) { "Custom template is missing: $templatePath" }
                sha256Hex(templatePath)
            }
            return sha256Hex(fingerprints.joinToString("|"))
        }
        val classLoader = MarkdownService::class.java.classLoader
        val fingerprints = templateNames(conf).map { templateName ->
            val resourcePath = "templates/$templateName"
            val bytes = requireNotNull(classLoader.getResourceAsStream(resourcePath)) {
                "Bundled template is missing: $resourcePath"
            }.use { it.readBytes() }
            sha256Hex(bytes)
        }
        return sha256Hex(fingerprints.joinToString("|"))
    }

    private fun templateNames(conf: Configuration): List<String> =
        TEMPLATE_NAMES +
            (if (conf.archive.enabled) listOf("archive.kte") else emptyList()) +
            (if (conf.tags.enabled) listOf("tags.kte", "tag.kte") else emptyList())

    private data class EntryDraft(
        val filePath: Path,
        val metaFilePath: Path,
        val title: String,
        val markdown: String,
        override val urlPath: String,
        val sourceSha256: String,
        val existingMeta: EntryMeta?,
        val publishDate: String,
        override val tags: List<String>,
    ) : TaggedArticle {
        fun navigationData() = "$urlPath\u0000$title\u0000$publishDate"
    }

    private companion object {
        val JST: ZoneId = ZoneId.of("Asia/Tokyo")
        val GMT: ZoneId = ZoneId.of("GMT")
        val TEMPLATE_NAMES = listOf("entry.kte", "index.kte", "feed.kte")
    }
}
