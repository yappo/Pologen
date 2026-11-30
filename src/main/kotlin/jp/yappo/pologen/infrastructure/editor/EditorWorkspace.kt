package jp.yappo.pologen.infrastructure.editor

import com.google.gson.Gson
import jp.yappo.pologen.application.SiteBuildPaths
import jp.yappo.pologen.domain.config.Configuration
import jp.yappo.pologen.domain.config.EntryImageMeta
import jp.yappo.pologen.domain.model.Entry
import jp.yappo.pologen.domain.support.convertToRssDateTimeFormat
import jp.yappo.pologen.domain.support.currentDateTimeInJST
import jp.yappo.pologen.domain.support.sha256Hex
import jp.yappo.pologen.domain.support.stripHtml
import jp.yappo.pologen.infrastructure.config.ConfigurationLoader
import jp.yappo.pologen.infrastructure.markdown.ArticleSource
import jp.yappo.pologen.infrastructure.markdown.EntryMetaStore
import jp.yappo.pologen.infrastructure.markdown.MarkdownImageProcessor
import jp.yappo.pologen.infrastructure.rendering.SiteRenderer
import jp.yappo.pologen.infrastructure.util.articleImagePath
import jp.yappo.pologen.infrastructure.util.confinedPath
import jp.yappo.pologen.infrastructure.util.isPrivateSiteComponent
import java.net.URI
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal val json = Gson()

internal data class Draft(
    val id: String,
    val article: String?,
    val originalHash: String?,
    val source: String,
    val revision: Long = 0,
    val destination: String? = null,
    val pendingHash: String? = null,
    val sourceRoot: String? = null,
)
internal data class ArticleLink(val path: String, val title: String)
internal data class DraftLink(val id: String, val title: String, val article: String?, val revision: Long)
internal data class SettingsDocument(val source: String, val revision: String, val values: Configuration)
internal data class SettingsResult(val revision: String, val buildError: String?)
internal class EditConflict(message: String) : IllegalStateException(message)

internal fun atomicWrite(file: Path, text: String) {
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, ".saving-", ".tmp")
    try {
        Files.writeString(temp, text)
        if (Files.exists(file) && Files.getFileAttributeView(file, PosixFileAttributeView::class.java) != null) {
            Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(file))
        }
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}

internal fun inside(root: Path, relative: String): Path {
    require(!Path.of(relative).isAbsolute && relative.split('/').none { it == ".." } && '\\' !in relative)
    return requireNotNull(confinedPath(root, Path.of(relative))) { "シンボリックリンクは使用できません" }
}

internal class EditorWorkspace(
    config: Path,
    settings: Configuration,
    privateHome: Path = Path.of(System.getProperty("user.home")),
    private val build: () -> Boolean,
) {
    var settings = settings
        private set
    var paths = SiteBuildPaths.resolve(config, settings)
        private set
    var root = paths.documentRoot.toRealPath()
        private set
    var storage: Path
        private set
    private val storageName = ".pologen/${sha256Hex(config.toAbsolutePath().normalize().toString()).take(16)}"
    private val homeStorage = inside(privateHome.toRealPath(), storageName)
    private val imageCache = mutableMapOf<String, List<EntryImageMeta>>()
    private val configLoader = ConfigurationLoader()

    init {
        val base = paths.configBaseDir.toRealPath()
        val state = if (base.startsWith(root) || Files.exists(homeStorage)) homeStorage else inside(base, storageName)
        require(!state.startsWith(root)) { "下書き保存先が公開ディレクトリ内です" }
        storage = Files.createDirectories(state)
        if (Files.getFileAttributeView(storage, PosixFileAttributeView::class.java) != null) {
            Files.setPosixFilePermissions(storage, PosixFilePermissions.fromString("rwx------"))
        }
        // Blog repositories need no extra Git configuration to keep new drafts private.
        try {
            Files.writeString(storage.resolve(".gitignore"), "*\n", CREATE_NEW)
        } catch (_: FileAlreadyExistsException) {
            // Preserve the existing ignore file when reopening a workspace.
        }
    }

    fun settingsDocument(): SettingsDocument {
        val source = Files.readString(paths.configFile)
        return SettingsDocument(source, sha256Hex(source), configLoader.parse(source, paths.configFile))
    }

    fun applySettings(revision: String, source: String): SettingsResult {
        val nextRevision = configureSite(source, revision)
        val failure = runCatching { generateSite() }.exceptionOrNull()
        return SettingsResult(nextRevision, failure?.let { "設定は保存済みです。サイト生成に失敗しました。修正して再試行してください。\n${it.message.orEmpty()}" })
    }

    fun rebuild() {
        configureSite(Files.readString(paths.configFile))
        generateSite()
    }

    private fun generateSite() {
        check(build()) { "記事ディレクトリを確認してください" }
    }

    private fun configureSite(source: String, revisionToReplace: String? = null): String {
        val file = paths.configFile
        val next = configLoader.parse(source, file)
        val nextPaths = SiteBuildPaths.resolve(file, next)
        require(Files.isDirectory(nextPaths.documentRoot)) { "記事ディレクトリが見つかりません: ${nextPaths.documentRoot}" }
        val nextRoot = nextPaths.documentRoot.toRealPath()
        require(!nextRoot.startsWith(storage) && !homeStorage.startsWith(nextRoot)) { "下書きの保存先は公開できません" }
        val outputs = listOfNotNull(nextPaths.indexHtml, nextPaths.feedXml, nextPaths.archiveHtml, nextPaths.tagOutputRoot?.resolve("index.html"))
        require(outputs.distinct().size == outputs.size && outputs.none { it == file || it.startsWith(storage) || Files.isDirectory(it) }) {
            "出力ファイルの場所が重複しているか、ファイルを書き込めない場所です"
        }
        if (revisionToReplace != null && sha256Hex(file) != revisionToReplace) throw EditConflict("設定ファイルが更新されています。設定を開き直して変更内容を確認してください。")
        val nextRevision = sha256Hex(source)
        if (nextRoot != root) {
            // Drafts from earlier versions predate directory switching.
            drafts().map { read(it.id) }.filter { it.sourceRoot == null && (it.article != null || it.destination != null) }
                .forEach { store(it.copy(sourceRoot = root.toString())) }
        }
        if (storage.startsWith(nextRoot)) {
            // Move the entire private directory, including the live server lock, before it becomes public.
            Files.createDirectories(homeStorage.parent)
            require(!Files.exists(homeStorage)) { "移動先に下書き保存先が既にあります: $homeStorage" }
            Files.move(storage, homeStorage, StandardCopyOption.ATOMIC_MOVE)
            storage = homeStorage
        }
        if (revisionToReplace != null && revisionToReplace != nextRevision) atomicWrite(file, source)
        settings = next
        paths = nextPaths
        root = nextRoot
        imageCache.clear()
        return nextRevision
    }

    fun articles(): List<ArticleLink> = Files.walk(root).use { files ->
        files.filter { it.fileName.toString() == "index.md" && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
            .filter { path -> root.relativize(path).none { isPrivateSiteComponent(it.toString()) } }
            .map { file ->
                val title = Files.newBufferedReader(file).use { it.readLine().orEmpty() }
                ArticleLink(root.relativize(file.parent).toString(), ArticleSource.title(title))
            }.sorted(compareByDescending(ArticleLink::path)).toList()
    }

    private fun folder(id: String): Path = inside(storage, UUID.fromString(id).toString())
    private fun file(id: String) = inside(folder(id), "draft.json")
    fun read(id: String): Draft = try {
        json.fromJson(Files.readString(file(id)), Draft::class.java)
    } catch (_: NoSuchFileException) {
        throw NoSuchFileException("下書きが見つかりません。削除済みか、すでに記事が生成されています。")
    }
    private fun store(draft: Draft): Draft = draft.also { atomicWrite(file(it.id), json.toJson(it)) }

    fun drafts(): List<DraftLink> = Files.list(storage).use { files ->
        files.filter { Files.isRegularFile(it.resolve("draft.json")) }
            .map { read(it.fileName.toString()) }
            .map { DraftLink(it.id, ArticleSource.title(it.source.lineSequence().first()).ifBlank { "無題の下書き" }, it.article, it.revision) }.toList()
    }

    fun discard(id: String, revision: Long) {
        if (read(id).revision != revision) throw EditConflict("別のタブで下書きが更新されました。内容を確認してから削除してください。")
        removeDraftFiles(id)
    }

    private fun removeDraftFiles(id: String) {
        val dir = folder(id)
        val manifest = file(id)
        Files.walk(dir).use { paths ->
            paths.filter { it != dir && it != manifest }.sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
        Files.delete(manifest)
        Files.delete(dir)
        imageCache.remove(id)
    }

    fun open(article: String?): Draft {
        val source = article?.let {
            require(it.split('/').none(::isPrivateSiteComponent))
            drafts().asSequence().filter { draft -> draft.article == article }.map { read(it.id) }
                .firstOrNull { draft -> draft.sourceRoot == null || draft.sourceRoot == root.toString() }?.let { return it }
            Files.readString(inside(root, it).resolve("index.md").also { file -> require(!Files.isSymbolicLink(file)) })
        }
        return store(Draft(UUID.randomUUID().toString(), article, source?.let(::sha256Hex), source ?: "title: \n\n",
            sourceRoot = article?.let { root.toString() }))
    }

    fun save(id: String, revision: Long, source: String): Draft {
        val draft = checked(id, revision)
        return if (draft.source == source) draft else store(draft.copy(source = source, revision = revision + 1))
    }

    private fun checked(id: String, revision: Long): Draft = read(id).also {
        if (revision != it.revision) throw EditConflict("別のタブで下書きが更新されています。このタブの本文をコピーしてから再読み込みしてください。")
    }

    fun upload(id: String, bytes: ByteArray): String {
        read(id)
        val ext = when {
            bytes.take(8) == listOf(137, 80, 78, 71, 13, 10, 26, 10).map(Int::toByte) -> "png"
            bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "jpg"
            bytes.size >= 6 && String(bytes, 0, 6, Charsets.US_ASCII) in setOf("GIF89a", "GIF87a") -> "gif"
            else -> error("JPEG・PNG・GIF 画像を選んでください")
        }
        val name = "photo-${UUID.randomUUID()}.$ext"
        Files.write(Files.createDirectories(inside(folder(id), "images")).resolve(name), bytes)
        return name
    }

    private fun imageSource(draft: Draft, relative: String): Path? {
        val images = inside(folder(draft.id), "images")
        val staged = articleImagePath(images, images, relative)
        if (staged != null && Files.isRegularFile(staged)) return staged
        val article = draft.article ?: return null
        val originalRoot = draft.sourceRoot?.let(Path::of) ?: root
        return articleImagePath(originalRoot, inside(originalRoot, article), relative)?.takeIf(Files::isRegularFile)
    }

    fun preview(id: String): String {
        val draft = read(id)
        val article = ArticleSource.parse(draft.source.lines())
        val body = article.body
        val output = Files.createDirectories(inside(folder(id), "preview"))
        val rendered = MarkdownImageProcessor().process(body, output, settings.images, imageCache[id].orEmpty()) {
            runCatching { imageSource(draft, it) }.getOrNull()
        }
        imageCache[id] = rendered.images
        val html = rendered.html
        val originalRoot = draft.sourceRoot?.let(Path::of) ?: root
        val date = draft.article?.let { EntryMetaStore().read(inside(originalRoot, it).resolve("meta.toml"))?.publishDate } ?: currentDateTimeInJST()
        val location = draft.article ?: draft.destination
        val entry = Entry(output.resolve("index.md"), location?.let(::urlPath).orEmpty(), article.title.ifBlank { "無題" },
            date, displayDate(date), body, html, stripHtml(html), toc = rendered.toc, tags = article.tags)
        val otherEntries = articles().filter { it.path != location }.map { link ->
            val dir = inside(root, link.path)
            val meta = EntryMetaStore().read(dir.resolve("meta.toml"))
            val published = meta?.publishDate ?: date
            Entry(dir.resolve("index.md"), urlPath(link.path), link.title, published, displayDate(published),
                "", "", "", tags = meta?.tags.orEmpty())
        }
        val entries = (if (location == null) otherEntries else otherEntries + entry).sortedByDescending { it.urlPath }
        return SiteRenderer().renderEntryPage(settings, entry, entries)
    }

    private fun urlPath(relative: String) = if (relative.isEmpty()) "/" else "/$relative/"

    private fun displayDate(date: String): String {
        val zone = ZoneId.of("Asia/Tokyo")
        return convertToRssDateTimeFormat(date, zone, zone)
    }

    fun previewAsset(id: String, relative: String): Path? {
        val draft = read(id)
        return inside(inside(folder(id), "preview"), relative).takeIf(Files::isRegularFile) ?: imageSource(draft, relative)
    }

    fun publish(id: String, revision: Long, path: String): String {
        val draft = checked(id, revision)
        if (draft.sourceRoot != null && draft.sourceRoot != root.toString()) {
            throw EditConflict("この下書きの元記事は別のディレクトリにあります。ブログ設定で記事ディレクトリを ${draft.sourceRoot} に戻して記事を生成してください。")
        }
        require(ArticleSource.title(draft.source.lineSequence().first()).isNotBlank()) { "タイトルを入力してください" }
        val target = draft.article ?: draft.destination ?: path.trim('/')
        if (draft.article == null && draft.destination == null) {
            require(target.matches(Regex("""[0-9]{4}/[0-9]{2}/[0-9]{2}/[\p{L}\p{N}_-][\p{L}\p{N}._-]*"""))) {
                "記事 URL は /年/月/日/記事名 の形式で入力してください"
            }
            val date = runCatching { LocalDate.parse(target.substringBeforeLast('/').replace('/', '-')) }.getOrNull()
            require(date != null && date.year > 0) { "記事 URL の日付を確認してください" }
        }
        val dir = inside(root, target)
        val source = inside(root, root.relativize(dir.resolve("index.md")).toString())
        if (draft.article == null && draft.destination == null && Files.exists(dir)) throw EditConflict("この URL は使用済みです")
        val html = dir.resolve("index.html")
        require(html != paths.indexHtml && html != paths.archiveHtml && paths.tagOutputRoot?.let { !dir.startsWith(it) } != false) {
            "サイトの一覧ページと URL が重複しています"
        }
        val currentHash = if (Files.exists(source)) sha256Hex(source) else null
        if ((currentHash != draft.originalHash && currentHash != draft.pendingHash) || (draft.article != null && currentHash == null)) {
            throw EditConflict("元記事が編集後に変更されました。下書きは保存されています。")
        }
        // Record the destination before touching the site so a failed build can be retried.
        store(draft.copy(destination = target, pendingHash = sha256Hex(draft.source), sourceRoot = root.toString()))
        Files.createDirectories(dir)
        val uploads = inside(folder(id), "images")
        if (Files.isDirectory(uploads)) Files.list(uploads).use { files ->
            files.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.fileName.toString() in draft.source }.forEach {
                val dest = inside(dir, it.fileName.toString())
                if (Files.exists(dest)) {
                    require(Files.mismatch(it, dest) == -1L) { "同名の画像が既に存在します" }
                } else {
                    val temp = Files.createTempFile(dir, ".image-", ".tmp")
                    try {
                        Files.copy(it, temp, StandardCopyOption.REPLACE_EXISTING)
                        Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE)
                    } finally {
                        Files.deleteIfExists(temp)
                    }
                }
            }
        }
        atomicWrite(source, draft.source)
        check(build()) { "サイト生成に失敗しました。下書きから再試行してください。" }
        removeDraftFiles(id)
        return target
    }

    val publicPrefix: String get() = URI(settings.site.documentBaseUrl).path.orEmpty().trimEnd('/')
}
