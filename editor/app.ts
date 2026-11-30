import { documentHeadings, makeEditor } from "./markdown"
import { EditorView } from "@codemirror/view"
import type { ChangeSet } from "@codemirror/state"
import { setupSettings } from "./settings"
import { setupDiff } from "./diff"
import { normalizeTags, parseManuscript } from "./manuscript"

type Draft = { id: string, article?: string, source: string, revision: number, destination?: string }

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T
const title = $<HTMLTextAreaElement>("title")
const tags = $<HTMLInputElement>("articleTags")
const urlDate = $<HTMLInputElement>("urlDate")
const slug = $<HTMLInputElement>("slug")
const proof = $<HTMLIFrameElement>("proof")
const outline = $<HTMLDetailsElement>("outline")
const params = new URLSearchParams(location.search)
const draftId = params.get("draft")
let article = params.get("article")
let draft: Draft
let contentOrigin: string
let editor: EditorView
let manuscript: ReturnType<typeof parseManuscript>
let tagsEnabled: boolean
const imagePositions = new Map<symbol, number>()
let timer, previewTimer, saving = Promise.resolve(), busy = false, dirty = false
let uploading = Promise.resolve()
const errorBox = $("error")
let outlinePositions: number[] = []
let infoTimer: number

function setStatus(message: string) {
    $("status").textContent = message
    $("status").toggleAttribute("data-pending", message !== "保存済み")
}

function refreshOutline() {
    if (!outline.open) return
    const headings = documentHeadings(editor.state)
    outlinePositions = headings.map(h => h.position)
    const list = $("headings")
    if (!headings.length) {
        const empty = document.createElement("p")
        empty.className = "empty-note"
        empty.textContent = "見出しはまだありません"
        list.replaceChildren(empty)
        return
    }
    const firstLevel = headings.reduce((min, h) => Math.min(min, h.level), 6)
    list.replaceChildren(...headings.map((heading, index) => {
        const button = document.createElement("button")
        button.textContent = heading.text
        button.style.setProperty("--indent", String(heading.level - firstLevel))
        button.onclick = () => {
            const position = outlinePositions[index]
            editor.dispatch({
                selection: {anchor: position},
                effects: EditorView.scrollIntoView(position, {y: "center"}),
            })
            editor.focus()
        }
        return button
    }))
}

function updateManuscriptInfo() {
    const body = editor.state.doc.toString()
    $("characterCount").textContent = Array.from(body.replace(/\n/g, "")).length.toLocaleString("ja-JP") + " 字"
    $("body").toggleAttribute("data-empty", !body.trim())
    refreshOutline()
}

function showError(error) {
    errorBox.hidden = false
    errorBox.textContent = error.message || String(error)
}
async function api(action, data = {}) {
    const response = await fetch("/api/" + action, {
        method: "POST",
        headers: {"X-Pologen-Editor": "1", "Content-Type": "application/json"},
        body: JSON.stringify(data),
    })
    if (!response.ok) throw new Error(await response.text())
    return response.json()
}
function run(task: () => Promise<unknown>) {
    errorBox.hidden = true
    task().catch(showError)
}

function source() {
    return manuscript.serialize(title.value, tags.value, editor.state.doc.toString())
}
function updateTagField() {
    $("tagField").hidden = !tagsEnabled && !manuscript.hasTagLine && !tags.value
}
function flush() {
    clearTimeout(timer)
    const snapshot = source()
    const work = saving.catch(() => {}).then(async () => {
        if (draft.source !== snapshot) draft = await api("save", {id: draft.id, revision: draft.revision, source: snapshot})
        dirty = source() !== draft.source
        if (!dirty) setStatus("保存済み")
    }).catch(error => {
        setStatus("保存できませんでした")
        throw error
    })
    saving = work
    return work
}
async function saveAfterUploads(beforeSave?: () => void) {
    await uploading
    beforeSave?.()
    await flush()
}
function refreshPreview() {
    if (proof.hidden) return
    if (!proof.hasAttribute("src")) proof.src = contentOrigin + "/preview-shell?draft=" + encodeURIComponent(draft.id)
    else proof.contentWindow?.postMessage({type: "render", revision: draft.revision}, contentOrigin)
}
window.addEventListener("message", event => {
    if (event.source === proof.contentWindow && event.origin === contentOrigin && event.data === "preview-ready") refreshPreview()
})
function cancelPendingPreview() {
    if (proof.hasAttribute("src")) proof.contentWindow?.postMessage({type: "cancel"}, contentOrigin)
}

function setupPreviewDivider(workspace: HTMLElement) {
    const divider = $("previewDivider")
    const min = Number(divider.getAttribute("aria-valuemin"))
    const max = Number(divider.getAttribute("aria-valuemax"))
    let grabOffset = 0
    function setShare(percent: number) {
        const share = Math.min(max, Math.max(min, percent))
        workspace.style.setProperty("--editor-share", String(share))
        divider.setAttribute("aria-valuenow", String(Math.round(share)))
    }
    divider.onpointerdown = event => {
        if (!event.isPrimary || event.button !== 0) return
        grabOffset = event.clientX - divider.getBoundingClientRect().left
        divider.setPointerCapture(event.pointerId)
        workspace.classList.add("resizing")
    }
    divider.onpointermove = event => {
        if (!divider.hasPointerCapture(event.pointerId)) return
        const bounds = workspace.getBoundingClientRect()
        setShare(100 * (event.clientX - bounds.left - grabOffset) / (bounds.width - divider.offsetWidth))
    }
    divider.onlostpointercapture = () => workspace.classList.remove("resizing")
    divider.onkeydown = event => {
        const share = Number(divider.getAttribute("aria-valuenow"))
        switch (event.key) {
            case "ArrowLeft": setShare(share - 1); break
            case "ArrowRight": setShare(share + 1); break
            case "Home": setShare(min); break
            case "End": setShare(max); break
            default: return
        }
        event.preventDefault()
    }
}

function changed(changes?: ChangeSet) {
    if (changes) {
        for (const [key, pos] of imagePositions) imagePositions.set(key, changes.mapPos(pos, 1))
        outlinePositions = outlinePositions.map(pos => changes.mapPos(pos, 1))
        $("body").removeAttribute("data-empty")
        clearTimeout(infoTimer)
        infoTimer = window.setTimeout(updateManuscriptInfo, 150)
    }
    dirty = true
    setStatus("保存中…")
    clearTimeout(timer)
    clearTimeout(previewTimer)
    cancelPendingPreview()
    timer = setTimeout(() => run(async () => {
        await flush()
        if (!dirty) previewTimer = setTimeout(refreshPreview, 200)
    }), 250)
}
async function attach(files: File[], pos: number) {
    const key = Symbol()
    imagePositions.set(key, pos)
    const images = []
    try {
        for (const file of files) {
            const response = await fetch("/api/image?id=" + draft.id, {method: "POST", headers: {"X-Pologen-Editor":"1"}, body: file})
            if (!response.ok) throw new Error(await response.text())
            const {filename} = await response.json()
            images.push("![](" + filename + ")")
        }
    } finally {
        const at = imagePositions.get(key)!
        imagePositions.delete(key)
        if (images.length) editor.dispatch({changes: {from: at, insert: images.join("\n")}})
    }
}
function startWriting() {
    manuscript = parseManuscript(draft.source)
    title.value = manuscript.title
    $("titleMeasure").textContent = title.value
    tags.value = manuscript.tags
    updateTagField()
    tags.addEventListener("input", () => changed())
    tags.addEventListener("blur", () => { tags.value = normalizeTags(tags.value) })
    const workspace = $("workspace")
    workspace.hidden = $("writing").hidden = false
    $("documentKind").textContent = draft.article == null ? "新規の下書き" : "記事の編集"
    if (draft.article != null) {
        $("articlePath").hidden = false
        $("articlePath").textContent = "/" + draft.article
    }
    editor = makeEditor($("body"), manuscript.body, changed, (files, pos) => {
        const job = attach(files, pos)
        uploading = Promise.all([uploading, job]).then(() => {}, showError)
    })
    const wide = matchMedia("(min-width: 901px)")
    outline.open = wide.matches
    outline.ontoggle = refreshOutline
    wide.addEventListener("change", () => { outline.open = wide.matches && proof.hidden })
    updateManuscriptInfo()
    title.addEventListener("keydown", event => {
        if (event.key === "Enter" && !event.isComposing && event.keyCode !== 229) {
            event.preventDefault()
            editor.focus()
        }
    })
    title.addEventListener("input", () => {
        // The title occupies one source line, including when pasting multiline text.
        if (title.value.includes("\n")) {
            const caret = title.value.slice(0, title.selectionStart).replaceAll("\n", "").length
            title.value = title.value.replaceAll("\n", "")
            title.setSelectionRange(caret, caret)
        }
        $("titleMeasure").textContent = title.value
        changed()
    })
    setStatus("保存済み")
    window.addEventListener("beforeunload", e => { if (dirty || imagePositions.size) { e.preventDefault(); e.returnValue = "" } })
    document.querySelector(".brand").addEventListener("click", e => {
        e.preventDefault()
        run(async () => { await saveAfterUploads(); location.href = "/" })
    })
    let outlineBeforePreview = outline.open
    function setPreview(visible: boolean) {
        if (!visible) cancelPendingPreview()
        if (visible) outlineBeforePreview = outline.open
        proof.hidden = $("proofPane").hidden = !visible
        outline.open = !visible && outlineBeforePreview && wide.matches
        workspace.classList.toggle("split", visible)
        $("preview").setAttribute("aria-pressed", String(visible))
    }
    $("preview").onclick = () => run(async () => {
        setPreview(proof.hidden)
        if (!proof.hidden) { await flush(); refreshPreview() }
    })
    setupPreviewDivider(workspace)
    setPreview(true)
    refreshPreview()
    if ($("paper").getClientRects().length) editor.focus()
    const destination = $<HTMLDialogElement>("destination")
    const pathFields = $<HTMLFieldSetElement>("newArticlePath")
    const fixedPath = () => draft.article ?? draft.destination
    const urlPath = (name = slug.value) => fixedPath() ?? (urlDate.value.replace(/-/g, "/") + "/" + name)
    function updatePath() {
        pathFields.hidden = pathFields.disabled = fixedPath() != null
        $("publishPath").textContent = "/" + urlPath(slug.value || "記事名")
        $("publishError").hidden = true
    }
    urlDate.oninput = slug.oninput = updatePath
    $("publish").onclick = () => run(async () => {
        if (!title.value.trim()) {
            if (!proof.hidden && !title.getClientRects().length) setPreview(false)
            title.focus()
            throw new Error("タイトルを入力してください")
        }
        if (fixedPath() == null && !urlDate.value) urlDate.value = (await api("suggest")).date
        $("publishTitle").textContent = title.value
        updatePath()
        destination.showModal()
        if (pathFields.hidden) $("cancel").focus()
        else slug.focus()
    })
    $("cancel").onclick = () => destination.close()
    destination.oncancel = e => { if (busy) e.preventDefault() }
    const publishForm = $<HTMLFormElement>("publishForm")
    publishForm.onsubmit = async e => {
        e.preventDefault()
        if (busy) return
        $("publishError").hidden = true
        publishForm.inert = true
        try {
            await publish(urlPath())
        } catch (error) {
            // A failed build may already have reserved the destination for a retry.
            const latest = await api("draft", {id: draft.id}).catch(() => null)
            if (latest?.destination != null) {
                draft.destination = latest.destination
                updatePath()
            }
            $("publishError").textContent = error.message
            $("publishError").hidden = false
        } finally {
            publishForm.inert = false
        }
    }
}
async function publish(target) {
    if (busy) return
    busy = true
    try {
        await saveAfterUploads(() => { $("workspace").inert = true })
        setStatus("記事を生成中…")
        const result = await api("publish", {id: draft.id, revision: draft.revision, path: target})
        location.replace("/?article=" + encodeURIComponent(result.article))
    } finally {
        busy = false
        $("workspace").inert = false
        if ($("status").textContent === "記事を生成中…") setStatus("保存済み")
    }
}
async function openArticle(existing?) {
    const result = await api("open", existing == null ? {} : {article: existing})
    location.href = "/?draft=" + result.id
}
async function refreshSite() {
    const data = await api("list")
    contentOrigin = data.contentOrigin
    tagsEnabled = data.tagsEnabled
    $("siteName").textContent = data.title
    document.title = data.title + " · Pologen"
    if (draftId) {
        if (manuscript) updateTagField()
        if (draft && !proof.hidden) {
            await saveAfterUploads()
            refreshPreview()
        }
        return
    }
    if (article != null && !data.articles.some(entry => entry.path === article)) {
        article = null
        history.replaceState(null, "", "/")
    }
    $("edit").hidden = article == null
    const frame = $<HTMLIFrameElement>("site")
    frame.src = contentOrigin + "/view" + (article == null ? "" : "?article=" + encodeURIComponent(article))
}
async function main() {
    await refreshSite()
    setupSettings(api, refreshSite)
    setupDiff(api)
    if (draftId) {
        draft = await api("draft", {id: draftId})
        startWriting()
        return
    }
    $("browse").hidden = false
    const frame = $<HTMLIFrameElement>("site")
    frame.hidden = false
    const rebuild = $<HTMLButtonElement>("rebuild")
    const rebuildDialog = $<HTMLDialogElement>("rebuildDialog")
    const rebuildStatus = $("rebuildStatus")
    rebuild.hidden = false
    rebuild.onclick = () => {
        $("rebuildSiteName").textContent = $("siteName").textContent
        rebuildDialog.showModal()
    }
    $("confirmRebuild").onclick = () => run(async () => {
        rebuildDialog.close()
        rebuild.disabled = true
        rebuild.textContent = "再生成中…"
        rebuildStatus.hidden = true
        try {
            await api("rebuild")
        } catch (error) {
            throw new Error("ブログを再生成できませんでした。" + error.message)
        } finally {
            rebuild.disabled = false
            rebuild.textContent = "ブログを再生成"
        }
        rebuildStatus.textContent = "ブログを再生成しました。"
        rebuildStatus.hidden = false
        await refreshSite()
    })
    $("new").onclick = () => run(() => openArticle())
    $("edit").onclick = () => run(() => openArticle(article))
    const drawer = $<HTMLDialogElement>("drawer")
    const drawerError = $("drawerError")
    async function showList(draftsOnly: boolean) {
        const data = await api("list")
        const items = draftsOnly ? data.drafts : data.articles
        $("drawerTitle").textContent = draftsOnly ? "下書き" : "記事一覧"
        const list = $("draftList")
        drawerError.hidden = true
        list.replaceChildren()
        if (!items.length) list.textContent = draftsOnly ? "下書きはありません" : "記事はありません"
        for (const item of items) {
            const a = document.createElement("a")
            a.href = draftsOnly ? "/?draft=" + item.id : "/?article=" + encodeURIComponent(item.path)
            a.textContent = item.title
            const itemPath = draftsOnly ? item.article : item.path
            if (itemPath != null) {
                const detail = document.createElement("small")
                detail.textContent = "/" + itemPath
                a.append(detail)
            }
            const row = document.createElement("div")
            row.className = "list-row"
            row.append(a)
            if (draftsOnly) {
                const remove = document.createElement("button")
                remove.type = "button"
                remove.className = "discard"
                remove.textContent = "削除"
                remove.setAttribute("aria-label", "「" + item.title + "」の下書きを削除")
                remove.onclick = async () => {
                    if (!window.confirm("「" + item.title + "」の下書きと下書き用の画像を削除しますか？ 生成済みの記事と画像は残ります。")) return
                    remove.disabled = true
                    try {
                        await api("discard", {id: item.id, revision: item.revision})
                        row.remove()
                        drawerError.hidden = true
                        if (!list.children.length) list.textContent = "下書きはありません"
                    } catch (error) {
                        remove.disabled = false
                        if (drawer.open) {
                            await showList(true).catch(() => {})
                            drawerError.textContent = error.message
                            drawerError.hidden = false
                        }
                    }
                }
                row.append(remove)
            }
            list.append(row)
        }
        if (!drawer.open) drawer.showModal()
    }
    $("drafts").onclick = () => run(() => showList(true))
    $("articles").onclick = () => run(() => showList(false))
}
run(main)
