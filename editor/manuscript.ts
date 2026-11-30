function firstLine(source: string) {
    const match = /^([^\r\n]*)(\r\n|\r|\n|$)/.exec(source)!
    return {text: match[1], ending: match[2], rest: source.slice(match[0].length)}
}

export function normalizeTags(value: string) {
    const names = value.split(",").map(tag => tag.trim()).filter(Boolean)
    return Array.from(new Set(names)).join(", ")
}

export function parseManuscript(source: string) {
    const first = firstLine(source)
    const title = first.text.replace(/^title:( |$)/, "")
    const header = first.rest.startsWith("tags:") ? firstLine(first.rest) : null
    const tags = normalizeTags(header?.text.slice("tags:".length) ?? "")
    const body = header ? header.rest : first.rest
    const normalizedBody = body.replace(/\r\n|\r/g, "\n")
    const eol = first.ending || "\n"

    function serialize(nextTitle: string, tagInput: string, nextBody: string) {
        let result = nextTitle === title ? first.text :
            (/^title:( |$)/.test(first.text) ? "title: " : "") + nextTitle
        const nextTags = normalizeTags(tagInput)
        // Keep an untouched header byte-for-byte, including its spacing and line ending.
        const tagLine = header && nextTags === tags ? header.text : nextTags ? "tags: " + nextTags : null
        const bodyText = nextBody === normalizedBody ? body : nextBody.replace(/\n/g, eol)
        if (tagLine !== null) {
            result += eol + tagLine
            const ending = header ? header.ending : first.ending
            return result + (ending || (bodyText ? eol : "")) + bodyText
        }
        if (!first.ending && !bodyText) return result
        // Body text starting with "tags:" must not become metadata on the next read.
        return result + eol + (bodyText.startsWith("tags:") ? eol : "") + bodyText
    }

    return {title, tags, body, hasTagLine: header !== null, serialize}
}
