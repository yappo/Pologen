package jp.yappo.pologen.application

import jp.yappo.pologen.domain.config.Configuration
import jp.yappo.pologen.infrastructure.util.confinedPath
import java.nio.file.Path

data class SiteBuildPaths(
    val configFile: Path,
    val configBaseDir: Path,
    val documentRoot: Path,
    val indexHtml: Path,
    val feedXml: Path,
    val archiveHtml: Path?,
    val tagOutputRoot: Path?,
) {
    companion object {
        fun resolve(configPath: Path, configuration: Configuration): SiteBuildPaths {
            val configFile = configPath.toAbsolutePath().normalize()
            val configBaseDir = configFile.parent ?: Path.of(".").toAbsolutePath().normalize()
            val documentRoot = configBaseDir.resolve(configuration.paths.documentRoot).normalize()
            fun publicOutput(relative: String) = requireNotNull(confinedPath(documentRoot, Path.of(relative))) {
                "Output must stay inside the document root: $relative"
            }
            fun configuredOutput(value: String): Path {
                val path = configBaseDir.resolve(value).normalize()
                val base = when {
                    path.startsWith(documentRoot) -> documentRoot
                    path.startsWith(configBaseDir) -> configBaseDir
                    else -> return path
                }
                return requireNotNull(confinedPath(base, base.relativize(path))) { "Invalid output path: $path" }
            }
            return SiteBuildPaths(
                configFile = configFile,
                configBaseDir = configBaseDir,
                documentRoot = documentRoot,
                indexHtml = configuredOutput(configuration.paths.indexHtml),
                feedXml = configuredOutput(configuration.paths.feedXml),
                archiveHtml = if (configuration.archive.enabled) {
                    publicOutput(configuration.archive.output)
                } else {
                    null
                },
                tagOutputRoot = if (configuration.tags.enabled) {
                    publicOutput(configuration.tags.output)
                } else {
                    null
                },
            )
        }
    }
}
