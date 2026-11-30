import { parse, patch } from "@decimalturn/toml-patch"

type Kind = "text" | "long" | "lines" | "integer" | "quality" | "toggle" | "scale" | "optional"
type Field = [key: string, label: string, kind?: Kind, hint?: string]
type Section = { key: string, title: string, fields: Field[] }
const sections: Section[] = [
    {key: "site", title: "ブログ", fields: [
        ["title", "ブログ名"], ["description", "ブログの説明", "long"], ["language", "言語", "text", "日本語は ja、英語は en。"],
        ["blogTopUrl", "トップページの URL"], ["documentBaseUrl", "記事のベース URL"], ["feedXmlUrl", "RSS フィードの URL"], ["faviconUrl", "ファビコンの URL"],
    ]},
    {key: "author", title: "著者", fields: [["name", "著者名"], ["url", "プロフィールの URL"], ["iconUrl", "著者アイコンの URL"]]},
    {key: "images", title: "記事の画像", fields: [
        ["thumbWidth", "サムネイルの幅（px）", "integer"], ["fullMaxWidth", "拡大画像の最大幅（px）", "integer"],
        ["scaleMethod", "リサイズ方式", "scale"], ["jpegQuality", "JPEG 品質", "quality", "0 から 1 の範囲で指定します。"],
    ]},
    {key: "ogp", title: "シェア画像", fields: [
        ["enabled", "OGP 画像を生成する", "toggle"], ["width", "画像の幅（px）", "integer"], ["height", "画像の高さ（px）", "integer"],
        ["backgroundColor", "背景色"], ["titleColor", "タイトルの色"], ["bodyColor", "本文の色"], ["accentColor", "アクセント色"],
        ["fontPath", "フォントのパス", "optional"], ["authorIconPath", "著者アイコンのパス", "optional"],
    ]},
    {key: "sidebar", title: "サイドバー", fields: [["recentEntryCount", "カスタムテンプレートに渡す最近の記事の件数", "integer"]]},
    {key: "links", title: "リンク", fields: []},
    {key: "archive", title: "アーカイブ", fields: [
        ["enabled", "アーカイブを生成する", "toggle"], ["output", "出力ファイル", "text", "記事ディレクトリからの相対パス。"], ["url", "アーカイブの URL"],
    ]},
    {key: "tags", title: "タグ", fields: [
        ["enabled", "タグページを生成する", "toggle"], ["output", "出力ディレクトリ", "text", "記事ディレクトリからの相対パス。"],
        ["url", "タグ一覧の URL"], ["relatedEntryCount", "関連記事の表示件数", "integer"],
    ]},
    {key: "assets", title: "CSS・JavaScript", fields: [
        ["stylesheets", "追加の CSS", "lines", "読み込む順に URL を1行ずつ入力します。"],
        ["scripts", "追加の JavaScript", "lines", "読み込む順に URL を1行ずつ入力します。"],
    ]},
    {key: "templates", title: "テンプレート", fields: [["directory", "テンプレートのディレクトリ", "optional", "空欄で Pologen 標準のテンプレートを使います。"]]},
    {key: "paths", title: "ファイルの場所", fields: [
        ["documentRoot", "記事ディレクトリ", "text", "記事の読み込み先と書き込み先です。相対パスは config.toml から解決します。"],
        ["indexHtml", "トップページの出力ファイル"], ["feedXml", "RSS の出力ファイル"],
    ]},
]
const scales = ["quality", "balanced", "speed", "ultra_quality", "automatic"]
type Value = string | number | boolean | string[] | undefined
type Config = Record<string, Record<string, Value>>
type Endpoint = (action: string, data?: Record<string, unknown>) => Promise<any>
const byId = <T extends HTMLElement>(id: string) => document.getElementById(id) as T
type Input = HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement

function editorField(section: string, [key, text, kind = "text", hint]: Field, value: Value) {
    const label = document.createElement("label")
    label.className = "setting-field"
    const title = document.createElement("span")
    title.textContent = text
    let input: Input
    if (kind === "scale") {
        input = document.createElement("select")
        for (const scale of scales) input.add(new Option(scale, scale))
    } else if (kind === "long" || kind === "lines") {
        input = document.createElement("textarea")
        input.rows = kind === "lines" ? 4 : 2
    } else {
        input = document.createElement("input")
        if (kind === "toggle") {
            input.type = "checkbox"
            input.checked = value === true
            label.classList.add("setting-toggle")
        } else if (kind === "integer" || kind === "quality") {
            input.type = "number"
            input.step = kind === "integer" ? "1" : "any"
            input.required = true
            if (kind === "quality") { input.min = "0"; input.max = "1" }
        }
    }
    input.name = section + "." + key
    if (kind !== "toggle") input.value = Array.isArray(value) ? value.join("\n") : String(value ?? "")
    label.append(...(kind === "toggle" ? [input, title] : [title, input]))
    if (hint) {
        const small = document.createElement("small")
        small.textContent = hint
        label.append(small)
    }
    function read(): Value {
        if (kind === "toggle") return (input as HTMLInputElement).checked
        if (kind === "quality" || kind === "integer") return (input as HTMLInputElement).valueAsNumber
        if (kind === "lines") return input.value.split("\n").map(line => line.trim()).filter(Boolean)
        if (kind === "optional" && !input.value.trim()) return undefined
        return input.value
    }
    return { label, input, read }
}

function editLinks(panel: HTMLElement, values: Record<string, string>) {
    const list = document.createElement("div")
    function addRow(name = "", url = "") {
        const row = document.createElement("div")
        row.className = "settings-link"
        const inputs = [name, url].map((value, i) => {
            const input = document.createElement("input")
            input.value = value
            input.placeholder = i === 0 ? "表示名" : "URL"
            input.setAttribute("aria-label", i === 0 ? "リンクの表示名" : "リンクの URL")
            return input
        })
        const remove = document.createElement("button")
        remove.type = "button"; remove.textContent = "削除"; remove.onclick = () => row.remove()
        row.append(...inputs, remove)
        list.append(row)
        return inputs[0]
    }
    Object.entries(values).forEach(([name, url]) => addRow(name, url))
    const add = document.createElement("button")
    add.type = "button"; add.textContent = "＋ リンクを追加"; add.onclick = () => addRow().focus()
    panel.append(list, add)
    return () => {
        const result = new Map<string, string>()
        for (const row of Array.from(list.children)) {
            const [name, url] = row.querySelectorAll("input")
            if (!name.value && !url.value) continue
            if (!name.value.trim() || !url.value.trim() || result.has(name.value)) {
                throw new Error("リンクの表示名と URL を入力し、表示名の重複を解消してください。")
            }
            result.set(name.value, url.value)
        }
        return Object.fromEntries(result)
    }
}

export function setupSettings(api: Endpoint, refresh: () => Promise<void>) {
    const trigger = byId<HTMLButtonElement>("settingsButton")
    const dialog = byId<HTMLDialogElement>("settingsDialog")
    const form = byId<HTMLFormElement>("settingsForm")
    const nav = byId("settingsNav"), panel = byId("settingsPanel")
    const select = byId<HTMLSelectElement>("settingsSelect")
    const error = byId("settingsError")
    const save = byId<HTMLButtonElement>("settingsSave")
    const close = byId<HTMLButtonElement>("settingsClose")
    const channel = new BroadcastChannel("pologen-settings")
    channel.onmessage = () => refresh().catch(e => { byId("error").textContent = e.message; byId("error").hidden = false })
    let submitChanges: () => Promise<void>
    function section(key: string) {
        select.value = key
        for (const node of panel.querySelectorAll<HTMLElement>("section")) node.hidden = node.dataset.section !== key
        for (const button of nav.querySelectorAll("button")) button.setAttribute("aria-current", String(button.value === key))
        panel.scrollTop = 0
    }
    select.onchange = () => section(select.value)
    function report(e: Error) { error.textContent = e.message; error.hidden = false }
    async function open() {
        const snapshot = await api("settings")
        let revision: string = snapshot.revision
        const original: Config = parse(snapshot.source)
        const readers: ((updated: Config) => void)[] = []
        panel.replaceChildren(); nav.replaceChildren(); select.replaceChildren()
        error.hidden = true
        for (const group of sections) {
            const item = document.createElement("button")
            item.type = "button"; item.textContent = group.title; item.value = group.key
            item.onclick = () => section(group.key)
            nav.append(item)
            select.add(new Option(group.title, group.key))
            const block = document.createElement("section")
            block.dataset.section = group.key
            const heading = document.createElement("h3")
            heading.textContent = group.title
            block.append(heading); panel.append(block)
            if (group.key === "links") {
                const getLinks = editLinks(block, (original.links ?? {}) as Record<string, string>)
                readers.push(updated => {
                    try {
                        const links = getLinks()
                        if (original.links || Object.keys(links).length) updated.links = links
                    } catch (e) { section("links"); throw e }
                })
            }
            for (const field of group.fields) {
                const [key, , kind] = field
                let value: Value = original[group.key]?.[key] ?? snapshot.values[group.key]?.[key]
                if (kind === "scale") value = String(value).toLowerCase()
                const {label, input, read} = editorField(group.key, field, value)
                const initial = JSON.stringify(read())
                block.append(label)
                readers.push(updated => {
                    if (!input.checkValidity()) {
                        section(group.key); input.reportValidity(); throw new Error("入力内容を確認してください。")
                    }
                    const current = read()
                    if (JSON.stringify(current) === initial) return
                    const values = updated[group.key] ??= {}
                    if (current === undefined) delete values[key]
                    else values[key] = current
                })
            }
        }
        section("site")
        submitChanges = async () => {
            // Start each attempt from the file that was opened, including omitted defaults and comments.
            const updated: Config = parse(snapshot.source)
            readers.forEach(read => read(updated))
            const nextSource = patch(snapshot.source, updated)
            const result = await api("settings/save", {source: nextSource, revision})
            revision = result.revision
            channel.postMessage("saved")
            await refresh()
            if (result.buildError) throw new Error(result.buildError)
            dialog.close()
        }
        dialog.showModal()
    }
    trigger.hidden = false
    trigger.onclick = async () => {
        trigger.disabled = true
        try { await open() }
        catch (e) { byId("error").textContent = e.message; byId("error").hidden = false }
        finally { trigger.disabled = false }
    }
    close.onclick = () => dialog.close()
    dialog.oncancel = e => { if (save.disabled) e.preventDefault() }
    form.onsubmit = async event => {
        event.preventDefault()
        if (save.disabled) return
        save.disabled = close.disabled = true
        save.textContent = "反映中…"; error.hidden = true
        form.querySelector<HTMLElement>(".settings-layout")!.inert = true
        try { await submitChanges() } catch (e) { report(e) }
        finally {
            save.disabled = close.disabled = false
            form.querySelector<HTMLElement>(".settings-layout")!.inert = false
            save.textContent = "保存して反映"
        }
    }
}
