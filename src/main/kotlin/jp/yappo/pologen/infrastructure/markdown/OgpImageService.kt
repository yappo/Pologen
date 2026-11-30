package jp.yappo.pologen.infrastructure.markdown

import jp.yappo.pologen.domain.config.Configuration
import jp.yappo.pologen.domain.config.OgpConfig
import jp.yappo.pologen.domain.support.resolveDocumentUrl
import jp.yappo.pologen.domain.support.truncateSummary
import jp.yappo.pologen.infrastructure.ogp.OGPGenerator
import jp.yappo.pologen.infrastructure.util.resolveConfiguredPath
import jp.yappo.pologen.infrastructure.util.writeGeneratedFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isRegularFile

class OgpImageService(
    private val generateImage: (OgpConfig, String, String, String?, Path) -> Unit = OGPGenerator::generate,
) {
    fun prepare(
        configuration: Configuration,
        metaState: EntryMetaState,
        body: String,
        title: String,
        entryFile: Path,
        urlPath: String,
        configBaseDir: Path,
    ): OgpImageMetadata {
        if (!configuration.ogp.enabled) {
            return OgpImageMetadata()
        }

        val ogpPath = entryFile.parent.resolve("ogp.png")
        val description = truncateSummary(body)
        val needsOgp = !ogpPath.isRegularFile(NOFOLLOW_LINKS) || metaState.entryChanged
        var imageAvailable = ogpPath.isRegularFile(NOFOLLOW_LINKS)
        if (needsOgp) {
            try {
                val resolvedFont = resolveConfiguredPath(configBaseDir, configuration.ogp.fontPath)
                val resolvedIcon = resolveConfiguredPath(configBaseDir, configuration.ogp.authorIconPath)
                val resolvedOgp = configuration.ogp.copy(
                    fontPath = resolvedFont?.toString(),
                    authorIconPath = resolvedIcon?.toString(),
                )
                writeGeneratedFile(ogpPath) { temporaryPath ->
                    generateImage(
                        resolvedOgp,
                        truncateSummary(configuration.site.title, 60),
                        truncateSummary(title, 80),
                        description,
                        temporaryPath,
                    )
                    require(temporaryPath.isRegularFile(NOFOLLOW_LINKS) && Files.size(temporaryPath) > 0) { "OGP generator did not create $temporaryPath" }
                }
                imageAvailable = true
            } catch (e: Exception) {
                println("Failed to generate OGP image for $entryFile: ${e.message}")
                imageAvailable = false
            }
        }

        return OgpImageMetadata(
            imageUrl = if (imageAvailable) {
                resolveOgpUrl(configuration.site.documentBaseUrl, urlPath, ogpPath.fileName.toString())
            } else {
                null
            },
            description = description,
        )
    }

    private fun resolveOgpUrl(documentBaseUrl: String, urlPath: String, fileName: String): String {
        return resolveDocumentUrl(documentBaseUrl, "${urlPath.trimEnd('/')}/$fileName")
    }
}

data class OgpImageMetadata(
    val imageUrl: String? = null,
    val description: String? = null,
)
