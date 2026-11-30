package jp.yappo.pologen.infrastructure.editor

import jp.yappo.pologen.application.BuildSiteUseCase
import jp.yappo.pologen.infrastructure.config.ConfigurationLoader
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.prefs.Preferences

internal fun launchEditor(argument: String?) {
    val preferences by lazy { Preferences.userNodeForPackage(EditorServer::class.java) }
    val config = when {
        argument != null -> Path.of(argument)
        Files.isRegularFile(Path.of("config.toml")) -> Path.of("config.toml")
        else -> preferences.get("lastConfig", null)?.let(Path::of)?.takeIf(Files::isRegularFile)
            ?: chooseConfig() ?: return
    }.toRealPath()
    val settings = ConfigurationLoader().load(config)
    val workspace = EditorWorkspace(config, settings) { BuildSiteUseCase().execute(config) }
    val addressFile = workspace.storage.resolve("address")
    FileChannel.open(workspace.storage.resolve("server.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
        val lock = channel.tryLock()
        if (lock == null) {
            // The first process may still be binding its socket.
            repeat(40) {
                val address = runCatching { Files.readString(addressFile) }.getOrNull()
                if (address != null && Regex("http://127\\.0\\.0\\.1:[0-9]+/").matches(address)) {
                    openBrowser(address)
                    return
                }
                Thread.sleep(100)
            }
            error("先に起動した Pologen のターミナルを確認してください")
        }
        lock.use {
            Files.deleteIfExists(addressFile)
            EditorServer(workspace).use { server ->
                server.start()
                val address = "http://127.0.0.1:${server.port}/"
                atomicWrite(addressFile, address)
                Runtime.getRuntime().addShutdownHook(Thread { Files.deleteIfExists(workspace.storage.resolve("address")) })
                if (!GraphicsEnvironment.isHeadless()) preferences.put("lastConfig", config.toString())
                openBrowser(address)
                CountDownLatch(1).await()
            }
        }
    }
}

private fun chooseConfig(): Path? {
    require(!GraphicsEnvironment.isHeadless()) { "./pologen edit /path/to/config.toml で設定を指定してください" }
    val dialog = FileDialog(null as Frame?, "ブログの config.toml を選択", FileDialog.LOAD)
    return try {
        dialog.isVisible = true
        dialog.file?.let { Path.of(dialog.directory, it) }
    } finally {
        dialog.dispose()
    }
}

private fun openBrowser(address: String) {
    println("Pologen: $address")
    if (GraphicsEnvironment.isHeadless()) return
    val opened = runCatching {
        if (System.getProperty("os.name").startsWith("Mac")) {
            ProcessBuilder("/usr/bin/open", address).start().waitFor() == 0
        } else {
            Desktop.getDesktop().browse(URI(address))
            true
        }
    }.getOrDefault(false)
    if (!opened) println("ブラウザで $address を開いてください")
}
