(() => {
    // Draft revisions share a pathname, while each tab has its own session storage.
    const key = "pologen.preview.scroll:" + location.pathname
    let targetY = Number(sessionStorage.getItem(key))
    window.addEventListener("pagehide", () => {
        sessionStorage.setItem(key, String(targetY || window.scrollY))
    })
    if (!(targetY > 0)) return

    // Images and embedded posts can make the saved position reachable after first layout.
    const resize = new ResizeObserver(restore)
    const input = new AbortController()
    function stop() {
        targetY = 0
        resize.disconnect()
        input.abort()
    }
    function restore() {
        window.scrollTo({top: targetY, behavior: "instant"})
        if (Math.abs(window.scrollY - targetY) < 1) stop()
    }
    for (const event of ["wheel", "touchstart", "pointerdown", "keydown"]) {
        window.addEventListener(event, stop, {capture: true, passive: true, signal: input.signal})
    }
    resize.observe(document.body)
    restore()
})()
