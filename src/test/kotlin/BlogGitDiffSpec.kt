package jp.yappo.pologen

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import jp.yappo.pologen.infrastructure.editor.BlogGitDiff
import java.nio.file.Files
import java.nio.file.Path

private fun gitFixture(repo: Path, vararg args: String): String {
    val process = ProcessBuilder(listOf("git", "-C", repo.toString(), "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
        "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null") + args).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { output }
    return output.trimEnd('\n')
}

class BlogGitDiffSpec : FunSpec({
    test("shows index and working tree separately, from the blog repository containing the config") {
        val repo = Files.createTempDirectory("pologen-diff")
        val blog = Files.createDirectory(repo.resolve("blog"))
        val report = BlogGitDiff(blog, blog)
        report.overview().repository shouldBe null
        gitFixture(repo, "init", "-q")
        val markdown = blog.resolve("日本語 [原稿].md")
        Files.writeString(markdown, "原文\n")
        gitFixture(repo, "add", ".")
        report.overview().files.single().status shouldBe "A"
        report.detail("staged", "blog/日本語 [原稿].md").patch shouldContain "+原文"
        gitFixture(repo, "commit", "-qm", "initial")
        report.overview().files.size shouldBe 0

        Files.writeString(markdown, "ステージに保存\n")
        gitFixture(repo, "add", ".")
        Files.writeString(markdown, "編集中\n")
        val newFile = blog.resolve("draft.md")
        Files.writeString(newFile, "新しい記事\n")
        val index = Files.readAllBytes(repo.resolve(".git/index"))
        report.overview().files.size shouldBe 3
        report.detail("staged", "blog/日本語 [原稿].md").patch shouldContain "-原文\n+ステージに保存"
        report.detail("worktree", "blog/日本語 [原稿].md").patch shouldContain "-ステージに保存\n+編集中"
        report.detail("worktree", "blog/draft.md").patch shouldContain "+新しい記事"
        Files.readAllBytes(repo.resolve(".git/index")).contentEquals(index) shouldBe true
        Files.write(newFile, ByteArray(600_000) { 'a'.code.toByte() })
        report.detail("worktree", "blog/draft.md").truncated shouldBe true
    }

    test("compares image bytes on the correct sides of a rename, an edit and a deletion") {
        val repo = Files.createTempDirectory("pologen-image-diff")
        gitFixture(repo, "init", "-q")
        val original = byteArrayOf(1, 2, 3)
        Files.write(repo.resolve("old.png"), original)
        gitFixture(repo, "add", ".")
        gitFixture(repo, "commit", "-qm", "image")
        gitFixture(repo, "mv", "old.png", "new.png")
        val report = BlogGitDiff(repo, repo)
        report.overview().files.single().previousPath shouldBe "old.png"
        Files.write(repo.resolve("new.png"), byteArrayOf(7, 8, 9, 10))
        val staged = report.detail("staged", "new.png")
        staged.before shouldBe staged.after
        val working = report.detail("worktree", "new.png")
        working.before?.bytes shouldBe 3L
        working.after?.bytes shouldBe 4L
        Files.delete(repo.resolve("new.png"))
        val deleted = report.detail("worktree", "new.png")
        deleted.before?.bytes shouldBe 3L
        deleted.after shouldBe null
        report.changeStage("staged", listOf("new.png"), report.overview().publish!!.revision)
        gitFixture(repo, "ls-files") shouldBe "old.png"
        Files.exists(repo.resolve("new.png")) shouldBe false
    }

    test("stages literal paths on an unborn branch and publishes exactly the reviewed index to its configured remote branch") {
        val parent = Files.createTempDirectory("pologen-publish")
        val repo = Files.createDirectory(parent.resolve("blog"))
        val remote = Files.createDirectory(parent.resolve("upstream.git"))
        gitFixture(remote, "init", "-q", "--bare")
        gitFixture(repo, "init", "-q", "-b", "writing")
        gitFixture(repo, "config", "user.name", "Editor Test")
        gitFixture(repo, "config", "user.email", "editor@example.invalid")
        gitFixture(repo, "config", "commit.gpgsign", "false")
        gitFixture(repo, "config", "core.hooksPath", "/dev/null")
        gitFixture(repo, "remote", "add", "origin", remote.toString())
        gitFixture(repo, "config", "branch.writing.remote", "origin")
        gitFixture(repo, "config", "branch.writing.merge", "refs/heads/published")
        val report = BlogGitDiff(repo, repo)
        fun state() = report.overview().publish!!
        val path = "原稿 [1].md"
        Files.writeString(repo.resolve(path), "レビュー済み")
        Files.writeString(repo.resolve("未選択.md"), "手元だけ")
        report.changeStage("worktree", listOf(path), state().revision)
        report.changeStage("staged", listOf(path), state().revision)
        gitFixture(repo, "ls-files") shouldBe ""
        Files.readString(repo.resolve(path)) shouldBe "レビュー済み"
        report.changeStage("worktree", listOf(path), state().revision)
        val revision = state().revision
        Files.writeString(repo.resolve(path), "推敲中")
        val request = report.commit(revision, "原稿を公開")
        report.push(request.head, request.targetId) shouldBe request.head
        gitFixture(remote, "show", "published:$path") shouldBe "レビュー済み"
        gitFixture(remote, "ls-tree", "--name-only", "-z", "published") shouldBe "$path\u0000"
        Files.readString(repo.resolve(path)) shouldBe "推敲中"
        state().ahead shouldBe 0
        shouldThrow<IllegalStateException> { report.commit(revision, "二重送信") }
        gitFixture(repo, "rev-list", "--count", "HEAD") shouldBe "1"

        val second = parent.resolve("another-checkout")
        gitFixture(parent, "clone", "-q", "-b", "published", remote.toString(), second.toString())
        gitFixture(second, "commit", "--allow-empty", "-qm", "remote update")
        gitFixture(second, "push", "-q", "origin", "published")
        val remoteTip = gitFixture(remote, "rev-parse", "published")
        shouldThrow<IllegalStateException> { report.push(request.head, request.targetId) }.message shouldContain "送信先に手元にない変更"
        gitFixture(remote, "rev-parse", "published") shouldBe remoteTip
        gitFixture(repo, "rev-parse", "HEAD") shouldBe request.head
    }

    test("requires a fresh review if another Git client changes the index, branch or push URL") {
        val parent = Files.createTempDirectory("pologen-stale-review")
        val repo = Files.createDirectory(parent.resolve("blog"))
        gitFixture(repo, "init", "-q", "-b", "main")
        gitFixture(repo, "remote", "add", "origin", parent.resolve("first.git").toString())
        val report = BlogGitDiff(repo, repo)
        val article = repo.resolve("index.md")
        Files.writeString(article, "first")
        gitFixture(repo, "add", ".")
        gitFixture(repo, "commit", "-qm", "initial")
        Files.writeString(article, "reviewed")
        gitFixture(repo, "add", ".")
        val state = report.overview().publish!!
        Files.writeString(article, "changed elsewhere")
        gitFixture(repo, "add", ".")
        shouldThrow<IllegalStateException> { report.commit(state.revision, "古い差分") }
        gitFixture(repo, "remote", "set-url", "--push", "origin", parent.resolve("second.git").toString())
        shouldThrow<IllegalStateException> { report.push(state.head!!, state.targetId) }.message shouldContain "送信先が変わりました"
        gitFixture(repo, "switch", "-qc", "other")
        shouldThrow<IllegalStateException> { report.changeStage("staged", listOf("index.md"), state.revision) }
        gitFixture(repo, "show", ":index.md") shouldBe "changed elsewhere"
        gitFixture(repo, "rev-list", "--count", "HEAD") shouldBe "1"
    }
})
