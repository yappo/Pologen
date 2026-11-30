package jp.yappo.pologen.infrastructure.markdown

internal data class ArticleSource(val title: String, val tags: List<String>, val body: String) {
    companion object {
        fun title(line: String?) = line.orEmpty().let {
            if (it == "title:") "" else it.removePrefix("title: ").trim()
        }

        fun parse(lines: List<String>): ArticleSource {
            val tagsLine = lines.getOrNull(1)?.takeIf { it.startsWith("tags:") }
            val tags = tagsLine?.removePrefix("tags:")?.split(',').orEmpty()
                .map(String::trim).filter(String::isNotBlank).distinct()
            return ArticleSource(title(lines.firstOrNull()), tags, lines.drop(if (tagsLine == null) 1 else 2).joinToString("\n").trim())
        }
    }
}
