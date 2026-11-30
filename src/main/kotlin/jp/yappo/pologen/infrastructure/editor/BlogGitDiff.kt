package jp.yappo.pologen.infrastructure.editor

import jp.yappo.pologen.domain.support.sha256Hex
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Base64

internal data class ChangedFile(val path: String, val previousPath: String?, val stage: String, val status: String)
internal data class GitOverview(val repository: String?, val files: List<ChangedFile>, val publish: GitPublishState? = null)
internal data class DiffImage(val bytes: Long, val data: String?)
internal data class FileDiff(
    val patch: String = "",
    val truncated: Boolean = false,
    val note: String? = null,
    val before: DiffImage? = null,
    val after: DiffImage? = null,
)

private const val LIST_LIMIT = 8 * 1024 * 1024
private const val PATCH_LIMIT = 512 * 1024
private const val IMAGE_LIMIT = 6 * 1024 * 1024
private val diffOptions = listOf("diff", "--no-ext-diff", "--no-textconv", "--no-color", "--find-renames", "--ignore-submodules=none")

private data class Change(val file: ChangedFile, val oldMode: String, val newMode: String, val oldOid: String, val newOid: String)

internal class BlogGitDiff(private val configDirectory: Path, private val documentRoot: Path) {
    private fun repository(): Path? {
        for (dir in listOf(configDirectory, documentRoot).distinct()) {
            if (!Files.isDirectory(dir)) continue
            val result = git(dir, listOf("rev-parse", "--show-toplevel"), 65536, setOf(0, 128))
            if (result.code == 0) return Path.of(result.text.removeSuffix("\n")).toRealPath()
        }
        return null
    }

    fun overview(): GitOverview {
        val root = repository() ?: return GitOverview(null, emptyList())
        val staged = changes(root, "staged")
        return GitOverview(root.fileName?.toString() ?: root.toString(), (changes(root, "worktree") + staged).map { it.file },
            publishState(root, staged))
    }

    private fun requiredRoot() = repository() ?: error("ブログの Git リポジトリが見つかりません。")

    private fun publishState(root: Path, staged: List<Change>): GitPublishState {
        val fingerprint = staged.joinToString("\u0000") { change ->
            listOf(change.file.path, change.file.previousPath.orEmpty(), change.file.status, change.oldMode,
                change.newMode, change.oldOid, change.newOid).joinToString("\u0000")
        }
        return gitPublishState(root, sha256Hex(fingerprint))
    }

    private fun reviewed(root: Path, revision: String): GitPublishState {
        val current = publishState(root, changes(root, "staged"))
        if (current.revision != revision) throw EditConflict("ブランチ、送信先、またはステージの内容が変わりました。差分をもう一度確認してください。")
        return current
    }

    fun changeStage(stage: String, paths: List<String>, revision: String) {
        val root = requiredRoot()
        val state = reviewed(root, revision)
        check(state.blocked == null) { state.blocked.orEmpty() }
        val available = changes(root, stage).associateBy { it.file.path }
        require(paths.isNotEmpty())
        val selected = paths.distinct().flatMap { path ->
            val file = available[path]?.file ?: throw EditConflict("変更ファイルの一覧が変わりました。差分をもう一度確認してください。")
            listOfNotNull(file.previousPath, file.path)
        }.distinct()
        val command = if (stage == "worktree") listOf("add", "-A") else listOf("reset", "-q")
        gitAction(root, command + listOf("--pathspec-from-file=-", "--pathspec-file-nul"),
            selected.joinToString("\u0000", postfix = "\u0000").toByteArray())
    }

    fun commit(revision: String, message: String): GitPushRequest {
        val root = requiredRoot()
        val tree = git(root, listOf("write-tree"), 128).text.trim()
        val before = reviewed(root, revision)
        before.requireTarget()
        require(message.isNotBlank()) { "コミットメッセージを入力してください。" }
        gitAction(root, listOf("commit", "--file=-"), message.toByteArray())
        val head = git(root, listOf("show", "-s", "--no-notes", "--no-show-signature", "--format=%H%x00%T%x00%P", "HEAD"), 1024).text.trimEnd('\n').split('\u0000')
        if (head[1] != tree || head[2] != before.head.orEmpty()) {
            throw EditConflict("コミット後に内容または履歴が変わりました。送信前に Git でコミットを確認してください。")
        }
        return GitPushRequest(head[0], before.targetId)
    }

    fun push(head: String, targetId: String): String {
        val root = requiredRoot()
        val state = gitPublishState(root, "")
        state.requireTarget()
        if (head != state.head || targetId != state.targetId) throw EditConflict("コミットまたは送信先が変わりました。更新して確認してください。")
        gitAction(root, listOf("push", "--porcelain", "--no-follow-tags", "--recurse-submodules=no", "--",
            state.remote!!, "$head:refs/heads/${state.destination}"), timeoutSeconds = 120)
        return head
    }

    private fun records(root: Path, args: List<String>): List<String> {
        val result = git(root, args, LIST_LIMIT)
        check(!result.truncated) { "変更ファイルの一覧が大きすぎて読み込めませんでした。" }
        return result.text.split('\u0000').dropLast(1)
    }

    private fun changes(root: Path, stage: String): List<Change> {
        require(stage == "worktree" || stage == "staged")
        val cached = if (stage == "staged") listOf("--cached") else emptyList()
        val raw = records(root, diffOptions + cached + listOf("--raw", "-z", "--no-abbrev", "--")).iterator()
        val files = mutableListOf<Change>()
        while (raw.hasNext()) {
            val (oldMode, newMode, oldOid, newOid, status) = raw.next().removePrefix(":").split(' ')
            val first = raw.next()
            val rename = status.first() in "RC"
            val path = if (rename) raw.next() else first
            files.add(Change(ChangedFile(path, first.takeIf { rename }, stage, status.take(1)), oldMode, newMode, oldOid, newOid))
        }
        if (stage == "worktree") {
            for (path in records(root, listOf("ls-files", "-z", "--others", "--exclude-standard"))) {
                files.add(Change(ChangedFile(path, null, stage, "?"), "000000", "", "", ""))
            }
        }
        // Unmerged files can have both U and M raw records.
        return files.distinctBy { it.file.path }
    }

    fun detail(stage: String, path: String): FileDiff {
        val root = repository() ?: error("ブログの Git リポジトリが見つかりません。")
        val change = changes(root, stage).firstOrNull { it.file.path == path }
            ?: throw EditConflict("差分が変わりました。「更新」で一覧を読み直してください。")
        val file = change.file
        if (file.status == "U") {
            val result = git(root, diffOptions + listOf("--cc", "--", path), PATCH_LIMIT)
            return FileDiff(patch = result.text, truncated = result.truncated, note = "このファイルには未解決の競合があります。")
        }
        val mime = when (path.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "avif" -> "image/avif"
            else -> null
        }
        if (mime != null && change.oldMode in regularModes && change.newMode in regularModes) {
            val before = blobImage(root, change.oldOid, mime)
            val after = if (stage == "staged") blobImage(root, change.newOid, mime) else workingImage(root, change, mime)
            if (before != null || after != null) return FileDiff(before = before, after = after)
        }
        val args = if (file.status == "?") {
            val local = workingPath(root, path)
            if (!Files.isRegularFile(local, NOFOLLOW_LINKS) && !Files.isSymbolicLink(local)) {
                return FileDiff(note = "この項目は通常のファイルではありません。")
            }
            diffOptions + listOf("--no-index", "--", "/dev/null", path)
        } else {
            val cached = if (stage == "staged") listOf("--cached") else emptyList()
            diffOptions + cached + listOf("--unified=3", "--", path) + listOfNotNull(file.previousPath)
        }
        val result = git(root, args, PATCH_LIMIT, if (file.status == "?") setOf(0, 1) else setOf(0))
        return FileDiff(patch = result.text, truncated = result.truncated)
    }

    private fun workingPath(root: Path, path: String): Path {
        val relative = Path.of(path)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." })
        val parent = root.resolve(relative).parent.toRealPath()
        require(parent.startsWith(root)) { "ファイルの場所が変更されました。一覧を更新してください。" }
        return parent.resolve(relative.fileName)
    }

    private fun blobImage(root: Path, oid: String, mime: String): DiffImage? {
        if (oid.isEmpty() || oid.all { it == '0' }) return null
        val size = git(root, listOf("cat-file", "-s", oid), 100).text.trim().toLong()
        if (size > IMAGE_LIMIT) return DiffImage(size, null)
        return image(size, git(root, listOf("cat-file", "blob", oid), IMAGE_LIMIT).data, mime)
    }

    private fun workingImage(root: Path, change: Change, mime: String): DiffImage? {
        if (change.newMode == "000000") return null
        val file = workingPath(root, change.file.path)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        val size = Files.size(file)
        if (size > IMAGE_LIMIT) return DiffImage(size, null)
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(IMAGE_LIMIT + 1) }
        return if (bytes.size > IMAGE_LIMIT) DiffImage(bytes.size.toLong(), null) else image(bytes.size.toLong(), bytes, mime)
    }

    private fun image(size: Long, bytes: ByteArray, mime: String) =
        DiffImage(size, "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes))

    private companion object {
        val regularModes = setOf("", "000000", "100644", "100755")
    }
}
