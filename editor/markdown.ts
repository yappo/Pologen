import { syntaxTree, syntaxTreeAvailable } from "@codemirror/language"
import { commonmarkLanguage, markdown } from "@codemirror/lang-markdown"
import { Decoration, EditorView, ViewPlugin } from "@codemirror/view"
import { EditorState, type ChangeSet } from "@codemirror/state"
import { defaultKeymap, history, historyKeymap } from "@codemirror/commands"
import { keymap } from "@codemirror/view"

export function documentHeadings(state: EditorState) {
    const headings: { text: string, position: number, level: number }[] = []
    const tree = syntaxTreeAvailable(state, state.doc.length)
        ? syntaxTree(state)
        : commonmarkLanguage.parser.parse(state.doc.toString())
    tree.iterate({
        enter({name, node, from, to}) {
            const match = /^(?:ATX|Setext)Heading([1-6])$/.exec(name)
            if (!match) return
            const first = node.firstChild, last = node.lastChild
            const start = first?.name === "HeaderMark" && first.from === from ? first.to : from
            const end = last?.name === "HeaderMark" && last.from >= start ? last.from : to
            const text = state.sliceDoc(start, end).trim()
            if (text) headings.push({text, position: start, level: Number(match[1])})
            return false
        },
    })
    return headings
}

function decorations(view: EditorView) {
    const ranges = []
    const selected = view.state.selection.ranges
    for (const visible of view.visibleRanges) {
        syntaxTree(view.state).iterate({
            from: visible.from, to: visible.to,
            enter({name, from, to, node}) {
                const active = selected.some(range => range.from <= to && range.to >= from)
                let style: string
                let markers: string[]
                if (/^ATXHeading[1-6]$/.test(name)) {
                    style = "md-heading md-h" + name.slice(-1); markers = ["HeaderMark"]
                } else if (name === "StrongEmphasis") {
                    style = "md-bold"; markers = ["EmphasisMark"]
                } else if (name === "Link") {
                    style = "md-link"; markers = ["LinkMark", "URL", "LinkTitle"]
                } else if (name === "InlineCode") {
                    style = "md-code"; markers = ["CodeMark"]
                } else return
                ranges.push(Decoration.mark({class: style}).range(from, to))
                if (active || view.composing) return
                for (let child = node.firstChild; child; child = child.nextSibling) {
                    if (markers.includes(child.name) && view.state.doc.lineAt(child.from).number === view.state.doc.lineAt(child.to).number) {
                        const space = child.name === "HeaderMark" && view.state.sliceDoc(child.to, child.to + 1) === " "
                        ranges.push(Decoration.replace({}).range(child.from, child.to + (space ? 1 : 0)))
                    }
                }
            },
        })
    }
    return Decoration.set(ranges, true)
}

export function makeEditor(parent: HTMLElement, source: string, onChange: (changes: ChangeSet) => void, insertImages: (files: File[], pos: number) => void) {
    const richText = ViewPlugin.fromClass(class {
        decorations
        constructor(view: EditorView) { this.decorations = decorations(view) }
        update(update) {
            this.decorations = update.view.composing
                ? this.decorations.map(update.changes)
                : decorations(update.view)
        }
    }, {decorations: plugin => plugin.decorations})
    return new EditorView({
        parent,
        state: EditorState.create({doc: source, extensions: [
            markdown(), richText, history(), keymap.of([...defaultKeymap, ...historyKeymap]),
            EditorView.lineWrapping, EditorView.contentAttributes.of({"aria-label": "記事本文", role: "textbox"}),
            EditorView.updateListener.of(update => { if (update.docChanged) onChange(update.changes) }),
            EditorView.domEventHandlers({
                paste(event, view) {
                    const files = Array.from(event.clipboardData?.files ?? [])
                    if (!files.length) return false
                    insertImages(files, view.state.selection.main.head)
                    return true
                },
                drop(event, view) {
                    const files = Array.from(event.dataTransfer?.files ?? [])
                    if (!files.length) return false
                    insertImages(files, view.posAtCoords({x: event.clientX, y: event.clientY}) ?? view.state.selection.main.head)
                    return true
                },
                dragover(event) { if (event.dataTransfer?.types.includes("Files")) { event.preventDefault(); return true } },
            }),
        ]}),
    })
}
