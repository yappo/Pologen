package jp.yappo.pologen.infrastructure.util

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

fun resolveConfiguredPath(baseDir: Path, configuredPath: String?): Path? {
    if (configuredPath.isNullOrBlank()) return null
    val path = Path.of(configuredPath)
    return if (path.isAbsolute) path.normalize() else baseDir.resolve(path).normalize()
}

// The caller chooses the trusted root. Every component below it comes from site content.
internal fun confinedPath(root: Path, relative: Path): Path? {
    if (relative.root != null) return null
    val normalized = relative.normalize()
    if (normalized.startsWith("..")) return null
    var path = root
    for (part in normalized) {
        path = path.resolve(part)
        if (Files.isSymbolicLink(path)) return null
    }
    return path
}

internal fun isPrivateSiteComponent(name: String) = name.equals(".git", true) || name.equals(".pologen", true)

internal fun articleImagePath(root: Path, entryDir: Path, source: String): Path? {
    val relative = try {
        Path.of(source)
    } catch (_: InvalidPathException) {
        return null
    }
    if (relative.root != null || '\\' in source || source.isEmpty()) return null
    val path = root.relativize(entryDir).resolve(relative).normalize()
    if (path.any { isPrivateSiteComponent(it.toString()) }) return null
    return confinedPath(root, path)
}

// Publish a complete file by replacing its directory entry. ImageIO and TOML writers
// take filenames, so give each invocation its own file in the destination directory.
internal fun writeGeneratedFile(destination: Path, write: (Path) -> Unit) {
    val dir = destination.toAbsolutePath().parent
    Files.createDirectories(dir)
    val posix = Files.getFileAttributeView(dir, PosixFileAttributeView::class.java) != null
    val existingMode = if (posix && Files.isRegularFile(destination, NOFOLLOW_LINKS)) {
        Files.getPosixFilePermissions(destination, NOFOLLOW_LINKS)
    } else null
    val temp = if (posix) {
        val mode = existingMode ?: PosixFilePermissions.fromString("rw-rw-rw-")
        Files.createTempFile(dir, ".pologen-output-", ".tmp", PosixFilePermissions.asFileAttribute(mode))
    } else Files.createTempFile(dir, ".pologen-output-", ".tmp")
    try {
        write(temp)
        if (existingMode != null) Files.setPosixFilePermissions(temp, existingMode)
        try {
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}
