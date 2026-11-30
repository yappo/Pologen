type Stage = "worktree" | "staged"
type FileChange = {path: string, previousPath?: string, stage: Stage, status: string}
type PublishState = {
    branch?: string, remote?: string, destination?: string, head?: string, headSubject?: string, ahead?: number,
    revision: string, targetId: string, blocked?: string, targetProblem?: string
}
type ImageSide = {bytes: number, data?: string}
type Detail = {patch: string, truncated: boolean, note?: string, before?: ImageSide, after?: ImageSide}
type DiffLine = {kind: "hunk" | "info" | "context" | "add" | "remove", text: string, old?: number, next?: number, pair?: string}

const statusNames: Record<string, string> = {M: "変更", A: "追加", D: "削除", R: "移動", C: "コピー", T: "種類変更", U: "競合", "?": "未追跡"}
const stageNames = {worktree: "未ステージ", staged: "ステージ済み"}
const groups = ["原稿・設定", "画像", "生成ファイル", "その他", "エディタの作業ファイル"]
function groupOf(path: string) {
    if (path.split("/").includes(".pologen")) return 4
    if (/\.(png|jpe?g|gif|webp|avif)$/i.test(path)) return 1
    if (/(^|\/)(meta\.toml|pologen\.(css|js))$|\.(html|xml)$/i.test(path)) return 2
    if (/\.(md|toml|kte)$/i.test(path)) return 0
    return 3
}
function el<K extends keyof HTMLElementTagNameMap>(tag: K, css: string, text?: string) {
    const node = document.createElement(tag)
    node.className = css
    if (text != null) node.textContent = text
    return node
}
function parsePatch(patch: string) {
    const rows: DiffLine[] = []
    let old = 0, next = 0, inHunk = false
    const lines = patch.split("\n")
    if (lines.at(-1) === "") lines.pop()
    for (const text of lines) {
        const match = /^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@/.exec(text)
        if (match) {
            old = Number(match[1]); next = Number(match[2]); inHunk = true
            rows.push({kind: "hunk", text})
        } else if (inHunk && text.startsWith("+")) rows.push({kind: "add", text: text.slice(1), next: next++})
        else if (inHunk && text.startsWith("-")) rows.push({kind: "remove", text: text.slice(1), old: old++})
        else if (inHunk && text.startsWith(" ")) rows.push({kind: "context", text: text.slice(1), old: old++, next: next++})
        else if (!/^(diff --git |index |--- |\+\+\+ )/.test(text)) {
            rows.push({kind: "info", text: text === "\\ No newline at end of file" ? "ファイル末尾に改行がありません" : text})
        }
    }
    // Equal-sized runs can be paired line by line to emphasize the changed characters.
    for (let i = 0; i < rows.length;) {
        if (rows[i].kind !== "remove") { i++; continue }
        const start = i
        while (rows[i]?.kind === "remove") i++
        const middle = i
        while (rows[i]?.kind === "add") i++
        if (middle - start === i - middle) {
            for (let j = 0; j < middle - start; j++) {
                const left = rows[start + j], right = rows[middle + j]
                left.pair = right.text
                right.pair = left.text
            }
        }
    }
    return rows
}
function lineContent(line: DiffLine) {
    const code = el("code", "diff-code")
    const text = line.text, peer = line.pair
    let first = 0, end = text.length
    if (peer != null) {
        while (first < text.length && text[first] === peer[first]) first++
        let suffix = 0
        while (end > first && peer.length - suffix > first && text[end - 1] === peer[peer.length - 1 - suffix]) { end--; suffix++ }
    }
    const short = text.length > 1400
    let prefix = text.slice(0, first), middle = text.slice(first, end), tail = text.slice(end)
    if (short) {
        if (prefix.length > 180) prefix = "…" + prefix.slice(-180)
        if (middle.length > 600) middle = middle.slice(0, 380) + " … " + middle.slice(-180)
        if (tail.length > 180) tail = tail.slice(0, 180) + "…"
    }
    code.append(prefix, peer != null && (first || tail) ? el("mark", "", middle) : middle, tail)
    if (short) {
        const more = el("details", "diff-full-line")
        more.append(el("summary", "", "行全体を表示（" + text.length.toLocaleString() + " 字）"))
        more.ontoggle = () => { if (more.open && more.childElementCount === 1) more.append(el("code", "", text)) }
        code.append(more)
    }
    return code
}
function imageSide(label: string, side?: ImageSide) {
    const figure = el("figure", "diff-image")
    const size = side ? (side.bytes / 1024).toLocaleString("ja-JP", {maximumFractionDigits: 1}) + " KB" : ""
    figure.append(el("figcaption", "", label + (size ? " · " + size : "")))
    if (side?.data) {
        const image = el("img", "")
        image.alt = label
        image.onerror = () => image.replaceWith(el("p", "diff-note", "画像を表示できませんでした。"))
        image.src = side.data
        figure.append(image)
    } else figure.append(el("p", "diff-note", side ? "6 MiB を超えるため画像の表示を省略しました。" : "ファイルなし"))
    return figure
}
function renderDetail(panel: HTMLElement, file: FileChange, detail: Detail) {
    const header = el("header", "diff-file-heading")
    header.append(el("span", "diff-badge", statusNames[file.status] ?? file.status), el("h3", "", file.path))
    panel.replaceChildren(header)
    if (file.previousPath) panel.append(el("p", "diff-note", "変更前のパス　" + file.previousPath))
    if (detail.note) panel.append(el("p", "diff-note", detail.note))
    if (detail.before || detail.after) {
        const images = el("div", "diff-images")
        images.append(imageSide("変更前", detail.before), imageSide("変更後", detail.after))
        panel.append(images)
        return
    }
    if (detail.truncated) panel.append(el("p", "diff-note", "差分が大きいため先頭 512 KiB を表示しています。"))
    if (/^Binary files .* differ$/m.test(detail.patch)) {
        panel.append(el("p", "diff-note", "バイナリファイルの変更です。"))
        return
    }
    const rows = parsePatch(detail.patch)
    if (!rows.length) {
        if (!detail.note) panel.append(el("p", "diff-note", "表示する行の差分はありません。"))
        return
    }
    const stats = el("span", "diff-counts")
    stats.append(el("span", "plus", "+" + rows.filter(r => r.kind === "add").length),
        el("span", "minus", "−" + rows.filter(r => r.kind === "remove").length))
    stats.setAttribute("aria-label", "追加行・削除行" + (detail.truncated ? "（表示分）" : ""))
    if (rows.some(line => line.kind === "add" || line.kind === "remove")) header.append(stats)
    const body = el("div", "diff-lines")
    const more = el("button", "diff-more", "続きを表示")
    panel.append(body, more)
    let shown = 0
    function appendRows() {
        const fragment = document.createDocumentFragment()
        for (const line of rows.slice(shown, shown + 300)) {
            const row = el("div", "diff-line " + line.kind)
            if (line.kind === "hunk" || line.kind === "info") row.textContent = line.text
            else {
                const marker = line.kind === "add" ? "+" : line.kind === "remove" ? "−" : ""
                row.append(el("span", "line-number", line.old?.toString()), el("span", "line-number", line.next?.toString()),
                    el("span", "line-marker", marker), lineContent(line))
            }
            fragment.append(row)
        }
        body.append(fragment)
        shown += 300
        more.hidden = shown >= rows.length
    }
    more.onclick = appendRows
    appendRows()
}

export function setupDiff(api: (action: string, data?: Record<string, unknown>) => Promise<any>) {
    const get = <T extends HTMLElement>(id: string) => document.getElementById(id) as T
    const button = get<HTMLButtonElement>("diffButton"), dialog = get<HTMLDialogElement>("diffDialog")
    const stages = get("diffStages"), layout = get("diffLayout"), message = get("diffMessage")
    const files = get("diffFiles"), picker = get<HTMLSelectElement>("diffSelect"), panel = get("diffDetail")
    let changes: FileChange[] = [], stage: Stage = "worktree", selected = ""
    const toolbar = get("diffToolbar"), footer = get("diffPublish"), target = get("diffTarget"), result = get("diffResult")
    const fileButton = get<HTMLButtonElement>("diffStageFile"), allButton = get<HTMLButtonElement>("diffStageAll")
    const commitMessage = get<HTMLInputElement>("diffCommitMessage"), commitButton = get<HTMLButtonElement>("diffCommit")
    const pushButton = get<HTMLButtonElement>("diffPushOnly"), reloadButton = get<HTMLButtonElement>("diffReload")
    let listRequest = 0, detailRequest = 0, busy = false
    let publish: PublishState | undefined
    function status(text: string, failed = false) {
        result.textContent = text
        result.hidden = !text
        result.classList.toggle("failed", failed)
    }
    function stageableFiles() {
        return changes.filter(f => f.stage === "worktree" && groupOf(f.path) !== 4)
    }
    function controls() {
        reloadButton.disabled = busy
        footer.hidden = !publish && !result.textContent
        const file = changes.find(f => f.stage === stage && f.path === selected)
        fileButton.hidden = !file || !!publish?.blocked
        fileButton.disabled = busy
        fileButton.textContent = stage === "worktree" ? "このファイルをステージ" : "ステージから外す"
        const bulk = stageableFiles()
        allButton.hidden = stage !== "worktree" || bulk.length < 2 || !!publish?.blocked
        allButton.disabled = busy
        allButton.textContent = bulk.length === changes.filter(f => f.stage === "worktree").length ? "すべてステージ" : "作業ファイル以外をステージ"
        const count = changes.filter(f => f.stage === "staged").length
        const problem = publish?.blocked || publish?.targetProblem
        const label = publish?.branch ? publish.branch + " → " + publish.remote + "/" + publish.destination : ""
        const pending = publish?.ahead == null && publish?.head ? "送信先の履歴は未取得" : publish?.ahead ? "未送信 " + publish.ahead + " 件" : ""
        target.textContent = publish ? (problem || [label, count + " ファイルをステージ済み", pending].filter(Boolean).join(" · ")) : ""
        get("diffCommitForm").hidden = !publish || !!problem || count === 0
        commitButton.disabled = busy || !commitMessage.value.trim()
        commitMessage.disabled = busy
        pushButton.hidden = !publish?.head || !!problem || publish.ahead === 0
        pushButton.disabled = busy
        const tip = get("diffPushHead")
        tip.hidden = pushButton.hidden
        tip.textContent = pushButton.hidden ? "" : [publish!.head!.slice(0, 8), publish!.headSubject].filter(Boolean).join("　")
    }
    commitMessage.oninput = () => { commitButton.disabled = busy || !commitMessage.value.trim() }
    async function action(task: () => Promise<void>) {
        if (busy || !publish) return
        busy = true
        controls()
        status("")
        try { await task() }
        catch (error) { status(error.message, true) }
        finally {
            busy = false
            if (dialog.open) await reload()
            else controls()
        }
    }
    async function updateStage(paths: string[]) {
        const scope = stage
        await api("git/stage", {stage: scope, paths, revision: publish!.revision})
        status(scope === "worktree" ? paths.length + " ファイルをステージしました。" : "ステージから外しました。")
    }
    fileButton.onclick = () => action(() => updateStage([selected]))
    allButton.onclick = () => action(() => updateStage(stageableFiles().map(f => f.path)))
    async function sendCommit(head: string, targetId: string, created: boolean) {
        const id = head.slice(0, 8), name = publish!.remote + "/" + publish!.destination
        status((created ? id + " をコミットしました。" : "") + name + " に push 中…")
        try { await api("git/push", {head, targetId}) }
        catch (error) {
            throw new Error(id + " は手元にコミット済みです。push が完了したか確認できませんでした。\n" + error.message)
        }
        status(id + " を " + name + " に push しました。")
    }
    commitButton.onclick = () => action(async () => {
        status("コミット中…")
        const {head, targetId} = await api("git/commit", {revision: publish!.revision, message: commitMessage.value})
        commitMessage.value = ""
        await sendCommit(head, targetId, true)
    })
    pushButton.onclick = () => action(() => sendCommit(publish!.head!, publish!.targetId, false))
    function notice(text: string) { message.textContent = text; message.hidden = !text }
    async function select(file: FileChange) {
        selected = file.path
        controls()
        picker.value = selected
        for (const b of files.querySelectorAll("button")) b.setAttribute("aria-current", String(b.value === selected))
        const request = ++detailRequest
        panel.scrollTop = 0
        panel.replaceChildren(el("p", "diff-note", "差分を読み込み中…"))
        try {
            const data = await api("git/file", {stage, path: file.path})
            if (request === detailRequest) renderDetail(panel, file, data)
        } catch (error) {
            if (request === detailRequest) panel.replaceChildren(el("p", "diff-note", error.message))
        }
    }
    function display() {
        detailRequest++
        const entries = changes.filter(f => f.stage === stage)
        for (const b of stages.querySelectorAll("button")) {
            const scope = b.value as Stage
            b.textContent = stageNames[scope] + "　" + changes.filter(f => f.stage === scope).length
            b.setAttribute("aria-pressed", String(scope === stage))
        }
        layout.hidden = entries.length === 0
        notice(entries.length ? "" : stageNames[stage] + "の変更はありません。")
        if (!entries.length) { selected = ""; controls(); return }
        const ordered = entries.slice().sort((a,b) => groupOf(a.path) - groupOf(b.path) || a.path.localeCompare(b.path, "ja"))
        const initial = ordered.find(f => f.path === selected) ?? ordered.find(f => groupOf(f.path) !== 4)
        files.replaceChildren()
        const placeholder = new Option("ファイルを選択", "")
        placeholder.disabled = true
        picker.replaceChildren(placeholder)
        groups.forEach((label, index) => {
            const group = ordered.filter(f => groupOf(f.path) === index)
            if (!group.length) return
            const section = el("details", "diff-group")
            section.open = index === groupOf(initial?.path ?? "") || index === 0
            section.append(el("summary", "", label + "（" + group.length + "）"))
            const opts = document.createElement("optgroup")
            opts.label = label
            for (const file of group) {
                const b = el("button", "diff-file")
                b.type = "button"; b.value = file.path
                const name = file.path.split("/").pop() || file.path
                const basename = el("span", "diff-filename", name)
                basename.append(el("small", "", file.path.slice(0, file.path.length - name.length)))
                b.append(el("span", "diff-type type-" + file.status, statusNames[file.status] ?? file.status), basename)
                b.title = file.path
                b.onclick = () => select(file)
                section.append(b)
                opts.append(new Option((statusNames[file.status] ?? file.status) + " · " + file.path, file.path))
            }
            files.append(section); picker.append(opts)
        })
        picker.onchange = () => { const file = ordered.find(f => f.path === picker.value); if (file) select(file) }
        if (initial) select(initial)
        else {
            selected = ""
            controls()
            panel.replaceChildren(el("p", "diff-note", "確認したい作業ファイルを選んでください。"))
        }
    }
    async function reload() {
        const request = ++listRequest
        detailRequest++
        layout.hidden = toolbar.hidden = true
        publish = undefined
        changes = []
        controls()
        get("diffRepository").textContent = ""
        notice("変更ファイルを読み込み中…")
        try {
            const data = await api("git/changes")
            if (request !== listRequest) return
            get("diffRepository").textContent = data.repository ?? ""
            changes = data.files
            publish = data.publish
            controls()
            if (!data.repository) return notice("このブログの Git リポジトリが見つかりません。")
            if (!changes.length) return notice("未コミットの変更はありません。")
            if (!changes.some(f => f.stage === stage)) stage = changes[0].stage
            toolbar.hidden = false
            display()
        } catch (error) { if (request === listRequest) notice(error.message) }
    }
    for (const b of stages.querySelectorAll("button")) b.onclick = () => { stage = b.value as Stage; display() }
    reloadButton.onclick = () => { status(""); reload() }
    dialog.onclose = () => {
        if (dialog.open) return
        listRequest++
        detailRequest++
        panel.replaceChildren()
    }
    button.hidden = false
    button.onclick = () => { dialog.showModal(); if (!busy) reload() }
}
