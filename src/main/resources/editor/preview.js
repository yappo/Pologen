// Both article frames belong to the read-only content origin. The editor only requests revisions.
const editorOrigin = document.currentScript.dataset.editorOrigin
const draftId = new URLSearchParams(location.search).get("draft")
let displayed = null
let preparing = null
let nextPaint = 0
let releasePosition = () => {}

const blocksByDocument = new WeakMap()
function blocks(doc) {
    if (!blocksByDocument.has(doc)) {
        const nodes = doc.querySelectorAll("[data-pologen-scroll-anchor]")
        const anchors = new Map(Array.from(nodes, node => [node.dataset.pologenScrollAnchor, node]))
        const comments = doc.createTreeWalker(doc.body, NodeFilter.SHOW_COMMENT)
        for (let comment; (comment = comments.nextNode());) {
            const marker = /^pologen-widget-(start|end):([a-f0-9]+-\d+)$/.exec(comment.data)
            if (!marker) continue
            const [, side, key] = marker
            if (side === "start") {
                anchors.set(key, {start: comment})
            } else if (anchors.get(key)?.start) {
                anchors.get(key).end = comment
            }
        }
        blocksByDocument.set(doc, anchors)
    }
    return blocksByDocument.get(doc)
}

function anchorElement(anchor) {
    if (!anchor?.start) return anchor
    let fallback
    for (let child = anchor.start.nextSibling; child && child !== anchor.end; child = child.nextSibling) {
        if (child.nodeType !== Node.ELEMENT_NODE) continue
        fallback ??= child
        const frame = child.matches?.("iframe") ? child : child.querySelector?.("iframe")
        if (frame) return frame
    }
    return fallback
}

function scrollsWithDocument(node) {
    for (let element = node; element; element = element.parentElement) {
        const position = getComputedStyle(element).position
        if (position === "fixed" || position === "sticky") return false
    }
    return true
}

function readingPosition(frame) {
    const visible = [], widgets = []
    if (!frame?.contentDocument?.body) return {y: 0, anchors: visible, widgets}
    const y = frame.contentWindow.scrollY
    for (const [id, anchor] of blocks(frame.contentDocument)) {
        if (!y && !anchor.start) continue
        const element = anchorElement(anchor)
        if (!element?.isConnected) continue
        const rect = element.getBoundingClientRect()
        if (rect.width && rect.height && rect.bottom > 0 && rect.top < frame.clientHeight && scrollsWithDocument(element)) {
            if (y) visible.push({id, top: rect.top, article: !!element.closest("article")})
            if (anchor.start && element.tagName === "IFRAME") widgets.push({id, height: rect.height})
        }
    }
    // Keep neighbours too, in case the paragraph at the top was itself edited or removed.
    visible.sort((a, b) => Number(b.article) - Number(a.article) || Math.abs(a.top) - Math.abs(b.top))
    return {y, anchors: visible.slice(0, 4), widgets}
}

function align(frame, position) {
    const win = frame.contentWindow
    let y = position.y
    for (const anchor of position.anchors) {
        const block = anchorElement(blocks(frame.contentDocument).get(anchor.id))
        if (block?.isConnected && block.getClientRects().length) {
            y = win.scrollY + block.getBoundingClientRect().top - anchor.top
            break
        }
    }
    if (Math.abs(win.scrollY - y) >= 0.5) win.scrollTo({top: y, behavior: "instant"})
    return win.scrollY
}

function followLateMedia(frame, position) {
    if (!position.y) return () => {}
    const win = frame.contentWindow, doc = frame.contentDocument
    let appliedY = win.scrollY
    const resize = new ResizeObserver(() => { appliedY = align(frame, position) })
    const input = new AbortController()
    function release() {
        resize.disconnect()
        input.abort()
        doc.documentElement.style.removeProperty("overflow-anchor")
    }
    for (const type of ["wheel", "touchstart", "pointerdown", "keydown"]) {
        win.addEventListener(type, release, {capture: true, passive: true, signal: input.signal})
    }
    win.addEventListener("scroll", () => {
        if (Math.abs(win.scrollY - appliedY) > 1) release()
    }, {signal: input.signal})
    resize.observe(doc.body)
    const article = doc.querySelector("article")
    if (article) resize.observe(article)
    return release
}

function cancel() {
    cancelAnimationFrame(nextPaint)
    preparing?.remove()
    preparing = null
}

function render(revision) {
    cancel()
    const frame = document.createElement("iframe")
    frame.title = "記事"
    frame.inert = true
    frame.src = "/preview/" + encodeURIComponent(draftId) + "/?r=" + revision
    preparing = frame
    document.body.append(frame)
    let lastY, lastHeight, parsedAt
    function prepare(now) {
        if (preparing !== frame) return
        const doc = frame.contentDocument
        if (doc?.body && doc.URL !== "about:blank" && doc.readyState !== "loading") {
            parsedAt ??= now
            doc.documentElement.style.overflowAnchor = "none"
            // Sample the displayed frame until the actual swap. The reader can scroll while we load.
            const position = readingPosition(displayed)
            const y = align(frame, position), height = doc.scrollingElement.scrollHeight
            const visibleImagePending = Array.from(doc.images).some(image => {
                if (image.complete) return false
                const rect = image.getBoundingClientRect()
                return rect.width && rect.bottom > 0 && rect.top < frame.clientHeight
            })
            // A slow offscreen resource need not delay a viewport that is already painted and aligned.
            const resourcesReady = doc.readyState === "complete" || now - parsedAt >= 3000
            const widgetsReady = position.widgets.every(({id, height}) => {
                const anchor = blocks(doc).get(id)
                if (!anchor?.start) return true
                const widget = anchorElement(anchor)
                return widget?.tagName === "IFRAME" && Math.abs(widget.getBoundingClientRect().height - height) < 1
            })
            if (y === lastY && height === lastHeight && resourcesReady && !visibleImagePending &&
                doc.fonts.status !== "loading" && (widgetsReady || now - parsedAt >= 10000)) {
                releasePosition()
                frame.inert = false
                frame.dataset.displayed = ""
                displayed?.remove()
                displayed = frame
                preparing = null
                if (!position.y) doc.documentElement.style.removeProperty("overflow-anchor")
                releasePosition = followLateMedia(frame, position)
                return
            }
            lastY = y
            lastHeight = height
        }
        nextPaint = requestAnimationFrame(prepare)
    }
    nextPaint = requestAnimationFrame(prepare)
}

window.addEventListener("message", event => {
    if (event.source !== parent || event.origin !== editorOrigin) return
    if (event.data?.type === "cancel") cancel()
    if (event.data?.type === "render" && Number.isSafeInteger(event.data.revision)) render(event.data.revision)
})
parent.postMessage("preview-ready", editorOrigin)
