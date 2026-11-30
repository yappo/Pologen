package jp.yappo.pologen.infrastructure.editor

import java.io.IOException
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class GitResult(val data: ByteArray, val code: Int, val truncated: Boolean) {
    val text get() = data.toString(Charsets.UTF_8)
}

// Repository-local variables reported by git rev-parse --local-env-vars. Keep the caller's
// transport, credential and author settings when launching from a terminal or a Git hook.
private val localGitEnvironment = setOf(
    "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_CONFIG", "GIT_CONFIG_PARAMETERS", "GIT_CONFIG_COUNT",
    "GIT_OBJECT_DIRECTORY", "GIT_DIR", "GIT_WORK_TREE", "GIT_IMPLICIT_WORK_TREE", "GIT_GRAFT_FILE",
    "GIT_INDEX_FILE", "GIT_NO_REPLACE_OBJECTS", "GIT_REPLACE_REF_BASE", "GIT_PREFIX", "GIT_SHALLOW_FILE", "GIT_COMMON_DIR",
)

private fun startGit(dir: Path, args: List<String>, action: Boolean): Process {
    val command = listOf("git", "--no-pager", "--no-optional-locks", "--literal-pathspecs", "-c", "core.fsmonitor=false",
        "-c", "core.quotePath=false", "-C", dir.toString()) + args
    val builder = ProcessBuilder(command)
    if (action) builder.redirectErrorStream(true) else builder.redirectError(ProcessBuilder.Redirect.DISCARD)
    builder.environment().keys.removeAll(localGitEnvironment)
    builder.environment().putAll(mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_NO_LAZY_FETCH" to "1", "LC_ALL" to "C"))
    return try { builder.start() } catch (e: IOException) {
        throw IllegalStateException("Git を起動できませんでした。Git がインストールされているか確認してください。", e)
    }
}

internal fun git(dir: Path, args: List<String>, limit: Int, allowed: Set<Int> = setOf(0)): GitResult {
    val process = startGit(dir, args, false)
    try {
        process.outputStream.close()
        val output = CompletableFuture.supplyAsync { process.inputStream.use { it.readNBytes(limit + 1) } }
        val bytes = output.get(20, TimeUnit.SECONDS)
        if (bytes.size > limit) return GitResult(bytes.copyOf(limit), 0, true)
        if (!process.waitFor(20, TimeUnit.SECONDS)) throw TimeoutException()
        val code = process.exitValue()
        check(code in allowed) { "Git の読み込みに失敗しました（${args.first()}、終了コード $code）。" }
        return GitResult(bytes, code, false)
    } catch (_: TimeoutException) {
        error("Git の読み込みがタイムアウトしました。更新して再試行してください。")
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

internal fun gitAction(dir: Path, args: List<String>, input: ByteArray = byteArrayOf(), timeoutSeconds: Long = 30) {
    val process = startGit(dir, args, true)
    try {
        val output = CompletableFuture.supplyAsync {
            process.inputStream.use {
                val prefix = it.readNBytes(16 * 1024)
                it.transferTo(OutputStream.nullOutputStream())
                prefix.toString(Charsets.UTF_8)
            }
        }
        val writer = CompletableFuture.runAsync { process.outputStream.use { it.write(input) } }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw TimeoutException()
        val log = output.get(5, TimeUnit.SECONDS)
        if (process.exitValue() != 0) {
            val reason = when {
                "non-fast-forward" in log || "fetch first" in log -> "送信先に手元にない変更があります。Git で変更を取り込んでから再試行してください。"
                "Authentication failed" in log || "Permission denied" in log || "could not read Username" in log ->
                    "送信先の認証に失敗しました。Git の認証情報と書き込み権限を確認してください。"
                "Author identity unknown" in log || "unable to auto-detect email" in log -> "Git の user.name と user.email を設定してください。"
                else -> log.trim().replace(Regex("""([a-zA-Z][\w+.-]*://)[^/\s@]+@"""), "$1")
                    .replace(Regex("""(https?://[^\s?#]+)[?#][^\s]*"""), "$1").take(1600)
            }
            error("git ${args.first()} に失敗しました。\n$reason".trimEnd())
        }
        writer.get(5, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        error("git ${args.first()} がタイムアウトしました。Git の状態を確認してから再試行してください。")
    } finally {
        if (process.isAlive) {
            process.descendants().use { children -> children.forEach { it.destroyForcibly() } }
            process.destroyForcibly()
        }
    }
}
