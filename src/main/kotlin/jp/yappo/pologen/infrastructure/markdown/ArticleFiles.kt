package jp.yappo.pologen.infrastructure.markdown

import jp.yappo.pologen.infrastructure.util.isPrivateSiteComponent
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal fun discoverArticleFiles(root: Path, requireExactFileName: Boolean = false): List<Path> = buildList {
    fun visit(directory: Path) {
        val children = Files.list(directory).use { it.toList() }
        val article = directory.resolve("index.md")
        // On case-insensitive volumes the generator accepts Index.md, but the editor lists only index.md.
        val matchesName = !requireExactFileName || children.any { it.fileName.toString() == "index.md" }
        if (matchesName && Files.isRegularFile(article, NOFOLLOW_LINKS)) {
            add(article)
        }
        children.filter { !isPrivateSiteComponent(it.fileName.toString()) && Files.isDirectory(it, NOFOLLOW_LINKS) }
            .sortedDescending()
            .forEach(::visit)
    }
    visit(root)
}
