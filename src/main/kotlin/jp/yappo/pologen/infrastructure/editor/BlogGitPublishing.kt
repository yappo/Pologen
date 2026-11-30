package jp.yappo.pologen.infrastructure.editor

import jp.yappo.pologen.domain.support.sha256Hex
import java.nio.file.Files
import java.nio.file.Path

internal data class GitPushRequest(val head: String, val targetId: String)

internal data class GitPublishState(
    val branch: String?,
    val remote: String?,
    val destination: String?,
    val head: String?,
    val headSubject: String?,
    val ahead: Int?,
    val blocked: String?,
    val targetProblem: String?,
    val targetId: String,
    val revision: String,
) {
    fun requireTarget() {
        val problem = blocked ?: targetProblem
        check(problem == null) { problem.orEmpty() }
    }
}

internal fun gitPublishState(root: Path, indexRevision: String): GitPublishState {
    fun read(vararg args: String) = git(root, args.toList(), 65536).text.trimEnd('\n')
    fun optional(vararg args: String): String? {
        val result = git(root, args.toList(), 65536, setOf(0, 1, 128))
        return result.text.trimEnd('\n').takeIf { result.code == 0 && it.isNotEmpty() }
    }
    val ref = optional("symbolic-ref", "--quiet", "HEAD")
    val branch = ref?.removePrefix("refs/heads/")
    val head = optional("rev-parse", "--verify", "--quiet", "HEAD")
    val gitDir = Path.of(read("rev-parse", "--absolute-git-dir"))
    val blocked = when {
        branch == null -> "ブランチが選択されていません。Git でブログのブランチに切り替えてください。"
        listOf("MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD", "rebase-merge", "rebase-apply", "sequencer").any { Files.exists(gitDir.resolve(it)) } ->
            "進行中の Git 操作を完了してから、差分を更新してください。"
        git(root, listOf("ls-files", "--unmerged", "-z"), 1).data.isNotEmpty() -> "未解決の競合があります。Git で解決してから差分を更新してください。"
        else -> null
    }
    val remotes = read("remote").lines().filter { it.isNotEmpty() }
    val upstreamRemote = branch?.let { optional("config", "--get", "branch.$it.remote") }
    val remote = branch?.let { optional("config", "--get", "branch.$it.pushRemote") }
        ?: optional("config", "--get", "remote.pushDefault") ?: upstreamRemote
        ?: "origin".takeIf { it in remotes } ?: remotes.singleOrNull()
    // The push refspec, push tracking ref and upstream can point at different branches.
    val refs = if (head != null && ref != null) {
        read("for-each-ref", "--format=%(push:remoteref)%00%(push)%00%(upstream)%00%(subject)", ref).split('\u0000')
    } else emptyList()
    val mapped = refs.getOrNull(0)?.takeIf { it.isNotBlank() }
    val pushTracking = refs.getOrNull(1)?.takeIf { it.isNotBlank() }
    val upstreamTracking = refs.getOrNull(2)?.takeIf { it.isNotBlank() }
    val mergeRef = if (branch != null && remote == upstreamRemote) optional("config", "--get", "branch.$branch.merge") else null
    val targetRef = mapped ?: if (pushTracking != null && pushTracking != upstreamTracking) ref else mergeRef ?: ref
    val destination = targetRef?.removePrefix("refs/heads/")
    val urls = if (remote in remotes) read("remote", "get-url", "--push", "--all", "--", remote!!).lines() else emptyList()
    val targetProblem = when {
        remote !in remotes -> "push 先を特定できません。ブログの Git リポジトリでリモートを設定してください。"
        targetRef?.startsWith("refs/heads/") != true -> "送信先のブランチを特定できません。Git の設定を確認してください。"
        urls.size != 1 || optional("config", "--bool", "--get", "remote.$remote.mirror") == "true" ->
            "このリモートは複数の送信先またはミラーを使用しています。ブログの送信先を一つに設定してください。"
        else -> null
    }
    val targetId = sha256Hex(listOf(root.toString(), ref, remote, targetRef, urls.joinToString("\n")).joinToString("\u0000"))
    val revision = sha256Hex("$targetId\u0000$head\u0000$indexRevision")
    // A tracking ref is the last locally known remote state. Push itself checks the actual remote.
    val tracking = if (targetProblem == null && head != null) {
        pushTracking ?: upstreamTracking?.takeIf { targetRef == mergeRef } ?: "refs/remotes/$remote/$destination"
    } else null
    val tip = tracking?.let { optional("rev-parse", "--verify", "--quiet", "$it^{commit}") }
    val ahead = tip?.let { read("rev-list", "--count", "$it..$head").toInt() }
    return GitPublishState(branch, remote, destination, head, refs.getOrNull(3), ahead, blocked, targetProblem, targetId, revision)
}
