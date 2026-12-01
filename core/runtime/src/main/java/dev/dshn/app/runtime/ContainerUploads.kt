package dev.dshn.app.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/** One file copied into the container's `<cwd>/uploads` directory, pending send. */
data class UiPendingUpload(
    val id: String,
    val displayName: String,
    val sizeBytes: Long,
    /** Path as seen from *inside* the container, e.g. `/root/uploads/report.pdf`. */
    val containerPath: String
)

/**
 * Copies user-picked files into the active session's `uploads` directory inside the bxroot
 * container (see the attach-sheet "文件" flow, P4 of the DSHN redesign), and formats the prompt
 * block DSH sees on send. All functions here are pure except [copyToContainer], which performs the
 * actual disk I/O; the pure pieces (name sanitizing/de-dup, path mapping, size formatting, prompt
 * block) are covered by [dev.dshn.app.runtime.ContainerUploadsTest] below in the test source set.
 */
object ContainerUploads {
    const val MAX_FILE_BYTES = 100L * 1024 * 1024
    private const val MAX_NAME_LENGTH = 120

    /**
     * Strips path separators and control characters from a user/content-resolver supplied file
     * name, keeps its extension, and caps the overall length so the name is always safe to use as
     * a single path segment inside the container.
     */
    fun sanitizeFileName(raw: String, maxLength: Int = MAX_NAME_LENGTH): String {
        val cleaned = raw.trim().replace(Regex("[/\\\\\\x00-\\x1F]"), "_").trim('_', ' ')
        val name = if (cleaned.isBlank() || cleaned.all { it == '.' }) "file" else cleaned
        val dot = name.lastIndexOf('.')
        val hasExt = dot > 0 && dot < name.length - 1 && (name.length - dot - 1) <= 12
        val base = if (hasExt) name.substring(0, dot) else name
        val ext = if (hasExt) name.substring(dot) else ""
        val maxBase = (maxLength - ext.length).coerceAtLeast(1)
        val truncatedBase = if (base.length > maxBase) base.take(maxBase) else base
        val result = (truncatedBase.ifBlank { "file" }) + ext
        return if (result == "." || result == ".." || result.all { it == '.' }) "file" else result
    }

    /** De-duplicates [name] against files already present ([existing]), using " (2)", " (3)", ... suffixes. */
    fun dedupeName(name: String, existing: Set<String>): String {
        if (name !in existing) return name
        val dot = name.lastIndexOf('.')
        val hasExt = dot > 0 && dot < name.length - 1
        val base = if (hasExt) name.substring(0, dot) else name
        val ext = if (hasExt) name.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = "$base ($n)$ext"
            if (candidate !in existing) return candidate
            n++
        }
    }

    /**
     * Maps a container-visible path to its host filesystem path: paths under `/mnt/workspace` map
     * into the configured host workspace-bind dir (when one is set), everything else lives directly
     * under the rootfs dir, since bxroot's guest `/` *is* [rootfsDir] on the host.
     */
    fun containerPathToHost(containerPath: String, rootfsDir: File, workspaceBindHostDir: File?): File {
        val normalized = containerPath.removePrefix("/")
        val workspacePrefix = "mnt/workspace"
        return if (workspaceBindHostDir != null && (normalized == workspacePrefix || normalized.startsWith("$workspacePrefix/"))) {
            val rel = normalized.removePrefix(workspacePrefix).removePrefix("/")
            if (rel.isBlank()) workspaceBindHostDir else File(workspaceBindHostDir, rel)
        } else {
            File(rootfsDir, normalized)
        }
    }

    /** Human-readable size, e.g. `1.2 MB` / `340 KB` / `96 B`. */
    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** The localized block appended to the outgoing prompt when there are pending uploads, else `""`. */
    fun promptBlock(uploads: List<UiPendingUpload>, isZh: Boolean = true): String {
        if (uploads.isEmpty()) return ""
        return if (isZh) {
            val lines = uploads.joinToString("\n") { "- ${it.containerPath}（${formatSize(it.sizeBytes)}）" }
            "附件（已复制到容器）：\n$lines"
        } else {
            val lines = uploads.joinToString("\n") { "- ${it.containerPath} (${formatSize(it.sizeBytes)})" }
            "Attachments (copied to container):\n$lines"
        }
    }

    /**
     * Copies [uri]'s content into `<containerDir>/<sanitized, de-duped name>` on the host filesystem
     * mapped from [rootfsDir] / [workspaceBindHostDir], enforcing [MAX_FILE_BYTES]. Runs on
     * [Dispatchers.IO]; caller is responsible for checking the rootfs is ready first.
     */
    suspend fun copyToContainer(
        context: Context,
        uri: Uri,
        containerDir: String,
        rootfsDir: File,
        workspaceBindHostDir: File?,
        existingNames: Set<String>
    ): Result<UiPendingUpload> = withContext(Dispatchers.IO) {
        var createdFile: File? = null
        runCatching {
            val resolver = context.contentResolver
            val rawName = resolveName(context, uri) ?: "file"
            val normalizedDir = containerDir.trimEnd('/')
            val hostDir = containerPathToHost(normalizedDir, rootfsDir, workspaceBindHostDir)
            hostDir.mkdirs()
            // Merge on-disk names with draft names so a later turn never silently overwrites
            // a previously uploaded file of the same name.
            val diskNames = hostDir.list()?.toSet().orEmpty()
            val finalName = dedupeName(sanitizeFileName(rawName), existingNames + diskNames)
            val containerPath = "$normalizedDir/$finalName"
            val hostFile = containerPathToHost(containerPath, rootfsDir, workspaceBindHostDir)
            var total = 0L
            val input = resolver.openInputStream(uri) ?: error("无法打开文件")
            input.use { inStream ->
                createdFile = hostFile
                hostFile.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inStream.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE_BYTES) {
                            error("文件超过 100 MB 限制")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            UiPendingUpload(
                id = "up-${UUID.randomUUID()}",
                displayName = finalName,
                sizeBytes = total,
                containerPath = containerPath
            )
        }.onFailure {
            // Only delete a file we actually started writing; never touch pre-existing files on disk.
            runCatching {
                createdFile?.takeIf { it.isFile }?.delete()
            }
        }
    }

    private fun resolveName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
