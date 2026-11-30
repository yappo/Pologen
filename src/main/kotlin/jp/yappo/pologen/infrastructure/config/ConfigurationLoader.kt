package jp.yappo.pologen.infrastructure.config

import com.akuleshov7.ktoml.file.TomlFileReader
import jp.yappo.pologen.application.port.ConfigurationReader
import jp.yappo.pologen.domain.config.Configuration
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

class ConfigurationLoader(
    private val reader: TomlFileReader = TomlFileReader(),
) : ConfigurationReader {
    override fun load(path: Path): Configuration {
        require(path.isRegularFile()) {
            "Configuration file does not exist: $path"
        }
        return parse(Files.readString(path), path)
    }

    internal fun parse(source: String, path: Path): Configuration {
        val decoded = reader.decodeFromString(Configuration.serializer(), source)
        val configBaseDir = path.toAbsolutePath().normalize().parent
        val resolved = decoded.copy(
            templates = decoded.templates.copy(
                directory = decoded.templates.directory?.let { configuredPath ->
                    configBaseDir.resolve(configuredPath).normalize().toString()
                }
            )
        )
        validateConfiguration(resolved)
        validateTemplateDirectory(resolved)
        return resolved
    }
}

internal fun validateConfiguration(configuration: Configuration) {
    require(configuration.paths.documentRoot.isNotBlank()) { "paths.documentRoot must not be blank" }
    require(configuration.paths.indexHtml.isNotBlank()) { "paths.indexHtml must not be blank" }
    require(configuration.paths.feedXml.isNotBlank()) { "paths.feedXml must not be blank" }
    require(configuration.site.title.isNotBlank()) { "site.title must not be blank" }
    require(configuration.site.language.isNotBlank()) { "site.language must not be blank" }
    require(configuration.author.name.isNotBlank()) { "author.name must not be blank" }
    require(configuration.images.thumbWidth > 0) { "images.thumbWidth must be greater than zero" }
    require(configuration.images.fullMaxWidth > 0) { "images.fullMaxWidth must be greater than zero" }
    require(configuration.images.jpegQuality in 0.0f..1.0f) { "images.jpegQuality must be between 0.0 and 1.0" }
    require(configuration.sidebar.recentEntryCount >= 0) { "sidebar.recentEntryCount must not be negative" }
    require(configuration.templates.directory?.isNotBlank() != false) {
        "templates.directory must not be blank"
    }
    if (configuration.ogp.enabled) {
        require(configuration.ogp.width > 0) { "ogp.width must be greater than zero" }
        require(configuration.ogp.height > 0) { "ogp.height must be greater than zero" }
    }
    if (configuration.archive.enabled) {
        val archiveOutput = Path.of(configuration.archive.output)
        require(configuration.archive.output.isNotBlank() && !archiveOutput.isAbsolute) {
            "archive.output must be a non-blank relative path"
        }
        require(!archiveOutput.normalize().startsWith("..")) {
            "archive.output must stay inside paths.documentRoot"
        }
        require(configuration.archive.url.startsWith("/")) {
            "archive.url must start with /"
        }
    }
    if (configuration.tags.enabled) {
        val tagsOutput = Path.of(configuration.tags.output)
        require(configuration.tags.output.isNotBlank() && !tagsOutput.isAbsolute) {
            "tags.output must be a non-blank relative path"
        }
        require(!tagsOutput.normalize().startsWith("..")) {
            "tags.output must stay inside paths.documentRoot"
        }
        require(configuration.tags.url.startsWith("/")) {
            "tags.url must start with /"
        }
        require(configuration.tags.relatedEntryCount >= 0) {
            "tags.relatedEntryCount must not be negative"
        }
    }
    val documentBaseUri = runCatching { URI(configuration.site.documentBaseUrl) }.getOrNull()
    require(
        documentBaseUri?.isAbsolute == true &&
            documentBaseUri.scheme?.lowercase() in setOf("http", "https") &&
            documentBaseUri.rawQuery == null &&
            documentBaseUri.rawFragment == null
    ) {
        "site.documentBaseUrl must be an absolute HTTP or HTTPS URL without a query or fragment"
    }
}

private fun validateTemplateDirectory(configuration: Configuration) {
    val directory = configuration.templates.directory?.let(Path::of) ?: return
    require(Files.isDirectory(directory)) {
        "templates.directory does not exist or is not a directory: $directory"
    }
    configuration.requiredTemplateNames().forEach { templateName ->
        require(Files.isRegularFile(directory.resolve(templateName))) {
            "Custom template is missing: ${directory.resolve(templateName)}"
        }
    }
}

// This order is part of the existing entry cache fingerprint.
internal fun Configuration.requiredTemplateNames(): List<String> = buildList {
    add("entry.kte")
    add("index.kte")
    add("feed.kte")
    if (archive.enabled) add("archive.kte")
    if (tags.enabled) {
        add("tags.kte")
        add("tag.kte")
    }
}
