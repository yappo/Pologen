package jp.yappo.pologen.infrastructure.markdown

import jp.yappo.pologen.domain.config.EntryImageMeta
import jp.yappo.pologen.domain.config.ImagesConfig
import jp.yappo.pologen.domain.support.sha256Hex
import jp.yappo.pologen.infrastructure.image.generateResizedImages
import jp.yappo.pologen.infrastructure.util.articleImagePath
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

class MarkdownImageProcessor(private val renderer: MarkdownRenderer = MarkdownRenderer()) {
    fun process(
        markdown: String,
        entryDir: Path,
        config: ImagesConfig,
        previousImages: List<EntryImageMeta> = emptyList(),
        findSource: (String) -> Path? = { articleImagePath(entryDir, entryDir, it) },
    ): RenderedMarkdown {
        val configSha256 = sha256Hex(
            "$IMAGE_OUTPUT_FORMAT_VERSION:${config.thumbWidth}:${config.fullMaxWidth}:${config.scaleMethod}:${config.jpegQuality}"
        )
        return renderer.render(markdown) { src ->
            val url = runCatching { URI(src) }.getOrNull() ?: return@render null
            val relativeSource = url.path
            if (url.isAbsolute || url.rawAuthority != null || relativeSource.isNullOrBlank() ||
                relativeSource.startsWith('/') || '\u0000' in relativeSource
            ) return@render null

            val sourcePath = findSource(relativeSource)
            if (sourcePath == null || !sourcePath.isRegularFile()) {
                println("Image not found, skipping: $sourcePath")
                return@render null
            }

            val originalName = sourcePath.fileName.toString()
            val baseName = originalName.substringBeforeLast(".", originalName)
            val extension = originalName.substringAfterLast('.', "jpg").ifBlank { "jpg" }
            val destFull = entryDir.resolve("$baseName-full.$extension")
            val destThumb = entryDir.resolve("$baseName-thumb.$extension")
            if (Files.isSymbolicLink(destFull) || Files.isSymbolicLink(destThumb)) return@render null
            val sourcePathText = entryDir.resolve(relativeSource).normalize().relativeTo(entryDir).toString().replace(File.separatorChar, '/')
            val sourceSha256 = sha256Hex(sourcePath)
            val previous = previousImages.firstOrNull {
                it.sourcePath == sourcePathText &&
                    it.sourceSha256 == sourceSha256 &&
                    it.configSha256 == configSha256 &&
                    it.fullPath == destFull.fileName.toString() && destFull.isRegularFile(NOFOLLOW_LINKS) &&
                    it.thumbPath == destThumb.fileName.toString() && destThumb.isRegularFile(NOFOLLOW_LINKS)
            }

            if (previous == null) {
                try {
                    generateResizedImages(
                        source = sourcePath,
                        destFull = destFull,
                        destThumb = destThumb,
                        fullMaxWidth = config.fullMaxWidth,
                        thumbWidth = config.thumbWidth,
                        scaleMethod = config.scaleMethod,
                        jpegQuality = config.jpegQuality,
                    )
                } catch (e: Exception) {
                    println("Failed to resize image $sourcePath: ${e.message}")
                    return@render null
                }
            }

            EntryImageMeta(
                sourcePath = sourcePathText,
                sourceSha256 = sourceSha256,
                fullPath = destFull.relativeTo(entryDir).toString().replace(File.separatorChar, '/'),
                thumbPath = destThumb.relativeTo(entryDir).toString().replace(File.separatorChar, '/'),
                configSha256 = configSha256,
            )
        }
    }

    private companion object {
        const val IMAGE_OUTPUT_FORMAT_VERSION = 2
    }
}
