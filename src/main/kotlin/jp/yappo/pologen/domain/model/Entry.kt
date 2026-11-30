package jp.yappo.pologen.domain.model

import kotlinx.serialization.Serializable
import java.nio.file.Path

interface TaggedArticle {
    val urlPath: String
    val tags: List<String>
}

internal fun <T : TaggedArticle> relatedArticles(entries: List<T>, current: T, limit: Int): List<T> {
    if (limit == 0 || current.tags.isEmpty()) return emptyList()
    val tags = current.tags.toSet()
    // Stable sorting preserves the article order when two candidates share the same number of tags.
    return entries.filter { it.urlPath != current.urlPath && it.tags.any(tags::contains) }
        .sortedByDescending { it.tags.count(tags::contains) }
        .take(limit)
}

data class Entry(
    val filePath: Path,
    override val urlPath: String,
    val title: String,
    val publishDate: String,
    val publishDateLocal: String,
    val markdown: String,
    val html: String,
    val body: String,
    val ogpImageUrl: String? = null,
    val ogpDescription: String? = null,
    val toc: List<TocEntry> = emptyList(),
    val needsRender: Boolean = true,
    override val tags: List<String> = emptyList(),
) : TaggedArticle {
    val summary: String by lazy {
        if (body.length > 140) {
            body.take(140) + "..."
        } else {
            body
        }
    }
}

@Serializable
data class TocEntry(
    val level: Int,
    val text: String,
    val id: String,
)
