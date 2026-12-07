package dev.dshn.app.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class LocalPluginPackageMeta(
    val name: String,
    val version: String? = null,
    val description: String? = null,
    val hasDshBundle: Boolean = false
)

data class StagedLocalPlugin(
    val containerPath: String,
    val hostFile: File,
    val stagingEntry: File,
    val kind: String, // "tarball" or "directory"
    val packageMeta: LocalPluginPackageMeta? = null
)

/**
 * Safely stages a user-selected local plugin package (`.tgz`, `.tar.gz`, or `.zip`)
 * into `<rootfs>/root/.dsh/local-plugins/` for installation via DSH `pluginManager.installBundle`.
 *
 * Security & reliability invariants:
 * - Enforces hard compressed (128 MB), extracted (256 MB / 4,000 entries), and total staging
 *   directory (256 MB) ceilings with oldest-first pruning while protecting entries still referenced
 *   by `~/.dsh/profiles/acp/package.json`.
 * - Pre-validates `package.json` (`name` + `dsh.bundle`) for both `.zip` and `.tgz`/`.tar.gz`
 *   archives so invalid packages fail immediately with clear diagnostics before invoking `pnpm`.
 * - Rejects Zip-Slip path traversal (`..` / absolute paths escaping destination directory).
 * - Ensures extracted intermediate directories receive `0755` permissions and scripts under `bin/`
 *   remain executable inside the container.
 */
object LocalPluginImporter {
    const val CONTAINER_LOCAL_PLUGINS_DIR = "/root/.dsh/local-plugins"
    private const val MAX_ARCHIVE_BYTES = 128L * 1024L * 1024L
    private const val MAX_EXTRACTED_BYTES = 256L * 1024L * 1024L
    const val MAX_TOTAL_STAGING_BYTES = 256L * 1024L * 1024L
    private const val MAX_ZIP_ENTRIES = 4_000
    private const val MAX_PACKAGE_JSON_BYTES = 256 * 1024
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun stagingRoot(rootfs: File): File = File(rootfs, "root/.dsh/local-plugins")

    fun stagingUsageBytes(rootfs: File): Long {
        val root = stagingRoot(rootfs)
        if (!root.exists()) return 0L
        return computeSizeRecursive(root)
    }

    fun deleteStagedArtifact(staged: StagedLocalPlugin): Boolean =
        runCatching { staged.stagingEntry.deleteRecursively() }.getOrDefault(false)

    /**
     * Finds top-level entry names under `root/.dsh/local-plugins/` that are actively referenced
     * by `~/.dsh/profiles/acp/package.json` dependencies so quota pruning or cache cleanup does
     * not break already-installed local plugins.
     */
    internal fun referencedLocalPluginEntryNames(rootfs: File): Set<String> {
        val pkgFile = File(rootfs, "root/.dsh/profiles/acp/package.json")
        if (!pkgFile.isFile) return emptySet()
        return runCatching {
            val obj = json.parseToJsonElement(pkgFile.readText(Charsets.UTF_8)).jsonObject
            val deps = obj["dependencies"]?.jsonObject ?: return@runCatching emptySet()
            val out = LinkedHashSet<String>()
            for ((_, v) in deps) {
                val spec = v.jsonPrimitive.contentOrNull.orEmpty()
                val marker = "local-plugins/"
                val idx = spec.indexOf(marker)
                if (idx >= 0) {
                    val rest = spec.substring(idx + marker.length)
                    val firstSeg = rest.substringBefore('/').substringBefore('#').trim()
                    if (firstSeg.isNotEmpty() && firstSeg != "." && firstSeg != "..") {
                        out.add(firstSeg)
                    }
                }
            }
            out
        }.getOrDefault(emptySet())
    }

    fun clearStagingDir(rootfs: File, includeReferenced: Boolean = false): Pair<Int, Long> {
        val root = stagingRoot(rootfs)
        if (!root.exists()) return 0 to 0L
        val referenced = if (includeReferenced) emptySet() else referencedLocalPluginEntryNames(rootfs)
        val children = root.listFiles().orEmpty()
        var removedCount = 0
        var freedBytes = 0L
        for (child in children) {
            if (child.name in referenced) continue
            val sz = computeSizeRecursive(child)
            if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                removedCount++
                freedBytes += sz
            }
        }
        return removedCount to freedBytes
    }

    internal fun enforceStagingQuota(
        stagingRoot: File,
        maxTotalBytes: Long = MAX_TOTAL_STAGING_BYTES,
        preserveEntry: File? = null,
        protectedNames: Set<String> = emptySet()
    ): Int {
        if (!stagingRoot.isDirectory) return 0
        val preserveCanonical = runCatching { preserveEntry?.canonicalFile }.getOrNull()
        val entries = stagingRoot.listFiles()
            ?.filter { !it.name.startsWith(".import-") }
            ?.map { it to computeSizeRecursive(it) }
            ?.toMutableList()
            ?: return 0
        var total = entries.sumOf { it.second }
        if (total <= maxTotalBytes) return 0
        entries.sortBy { it.first.lastModified() }
        var removed = 0
        for ((file, size) in entries) {
            if (total <= maxTotalBytes) break
            if (file.name in protectedNames) continue
            val canonical = runCatching { file.canonicalFile }.getOrNull()
            if (preserveCanonical != null && canonical == preserveCanonical) continue
            if (runCatching { file.deleteRecursively() }.getOrDefault(false)) {
                total -= size
                removed++
            }
        }
        return removed
    }

    private fun computeSizeRecursive(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { computeSizeRecursive(it) } ?: 0L
    }

    fun stageLocalPluginUri(
        context: Context,
        rootfs: File,
        uri: Uri
    ): Result<StagedLocalPlugin> = runCatching {
        val displayName = resolveDisplayName(context, uri) ?: "local-plugin.tgz"
        val stream = context.contentResolver.openInputStream(uri)
            ?: error("无法读取所选文件 / Unable to open selected file")
        stream.use { input ->
            stageLocalPluginStream(rootfs, displayName, input).getOrThrow()
        }
    }

    fun stageLocalPluginStream(
        rootfs: File,
        displayName: String,
        input: InputStream,
        maxArchiveBytes: Long = MAX_ARCHIVE_BYTES,
        maxTotalStagingBytes: Long = MAX_TOTAL_STAGING_BYTES
    ): Result<StagedLocalPlugin> = runCatching {
        val stagingRoot = stagingRoot(rootfs).apply { mkdirs() }
        stagingRoot.setReadable(true, false)
        stagingRoot.setExecutable(true, false)
        val protectedNames = referencedLocalPluginEntryNames(rootfs)

        val rawBase = sanitizeBaseName(displayName)
        val ts = System.currentTimeMillis()
        val tmpFile = File(stagingRoot, ".import-$ts.tmp")

        try {
            val buffered = BufferedInputStream(input, 32 * 1024)
            buffered.mark(8)
            val header = ByteArray(4)
            val headerRead = buffered.read(header)
            buffered.reset()

            val lowerName = displayName.lowercase()
            val isGzipMagic = headerRead >= 2 && (header[0].toInt() and 0xFF) == 0x1F && (header[1].toInt() and 0xFF) == 0x8B
            val isZipMagic = headerRead >= 2 && (header[0].toInt() and 0xFF) == 0x50 && (header[1].toInt() and 0xFF) == 0x4B

            val isTarball = isGzipMagic || lowerName.endsWith(".tgz") || lowerName.endsWith(".tar.gz")
            val isZip = !isTarball && (isZipMagic || lowerName.endsWith(".zip"))

            if (!isTarball && !isZip) {
                error("不支持的文件格式「$displayName」，请选择 .tgz、.tar.gz 或 .zip 插件包")
            }

            // Copy bounded archive to temp file first
            var totalRead = 0L
            FileOutputStream(tmpFile).use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = buffered.read(buf)
                    if (n < 0) break
                    totalRead += n
                    if (totalRead > maxArchiveBytes) {
                        error("插件包体积超过限制（最大 ${maxArchiveBytes / (1024 * 1024)} MB）")
                    }
                    out.write(buf, 0, n)
                }
                out.flush()
            }
            if (totalRead == 0L) {
                error("所选文件为空")
            }

            if (isTarball) {
                if (!isGzipMagic) {
                    error("「$displayName」不是有效的 Gzip (.tgz / .tar.gz) 压缩包")
                }
                val meta = inspectTarballPackageMeta(tmpFile)
                    ?: error("「$displayName」内未找到有效的 package.json，不是可安装的 DSH 插件包")
                if (!meta.hasDshBundle) {
                    error("「${meta.name}」的 package.json 缺少 dsh.bundle 声明，不是有效的 DSH 插件包")
                }
                val finalName = "$rawBase-$ts.tgz"
                val finalFile = File(stagingRoot, finalName)
                check(tmpFile.renameTo(finalFile)) { "写入本地插件缓存失败" }
                finalFile.setReadable(true, false)
                enforceStagingQuota(
                    stagingRoot = stagingRoot,
                    maxTotalBytes = maxTotalStagingBytes,
                    preserveEntry = finalFile,
                    protectedNames = protectedNames
                )
                StagedLocalPlugin(
                    containerPath = "$CONTAINER_LOCAL_PLUGINS_DIR/$finalName",
                    hostFile = finalFile,
                    stagingEntry = finalFile,
                    kind = "tarball",
                    packageMeta = meta
                )
            } else {
                val extractDirName = "$rawBase-$ts"
                val extractDir = File(stagingRoot, extractDirName).apply {
                    mkdirs()
                    setReadable(true, false)
                    setExecutable(true, false)
                }
                try {
                    extractZipSafely(tmpFile, extractDir)
                    val resolvedDir = resolvePackageRoot(extractDir)
                        ?: error("ZIP 压缩包内未找到 package.json，不是有效的 DSH 插件包")
                    val pkgFile = File(resolvedDir, "package.json")
                    val meta = parsePackageJsonMeta(pkgFile.readText(Charsets.UTF_8))
                        ?: error("ZIP 压缩包内的 package.json 缺少有效 name 字段或格式损坏")
                    if (!meta.hasDshBundle) {
                        error("「${meta.name}」的 package.json 缺少 dsh.bundle 声明，不是有效的 DSH 插件包")
                    }
                    val relPath = resolvedDir.canonicalFile.toRelativeString(stagingRoot.canonicalFile)
                        .replace(File.separatorChar, '/')
                    enforceStagingQuota(
                        stagingRoot = stagingRoot,
                        maxTotalBytes = maxTotalStagingBytes,
                        preserveEntry = extractDir,
                        protectedNames = protectedNames
                    )
                    StagedLocalPlugin(
                        containerPath = "$CONTAINER_LOCAL_PLUGINS_DIR/$relPath",
                        hostFile = resolvedDir,
                        stagingEntry = extractDir,
                        kind = "directory",
                        packageMeta = meta
                    )
                } catch (t: Throwable) {
                    extractDir.deleteRecursively()
                    throw t
                }
            }
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    internal fun parsePackageJsonMeta(rawJson: String): LocalPluginPackageMeta? {
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val pkgName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@runCatching null
            val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val dshObj = runCatching { obj["dsh"]?.jsonObject }.getOrNull()
            val hasBundle = dshObj != null && dshObj["bundle"] != null
            LocalPluginPackageMeta(
                name = pkgName,
                version = version,
                description = description,
                hasDshBundle = hasBundle
            )
        }.getOrNull()
    }

    /**
     * Streams a `.tgz` / `.tar.gz` archive to inspect top-level or single-folder `package.json`
     * metadata (`name`, `version`, `dsh.bundle`) without unpacking the entire archive.
     */
    internal fun inspectTarballPackageMeta(tarGzFile: File): LocalPluginPackageMeta? {
        return runCatching {
            GZIPInputStream(tarGzFile.inputStream().buffered()).use { gzis ->
                val header = ByteArray(512)
                var paxPath: String? = null
                var fallbackMeta: LocalPluginPackageMeta? = null
                var entriesScanned = 0
                while (entriesScanned < MAX_ZIP_ENTRIES) {
                    val read = readFully(gzis, header)
                    if (read < 512 || header.all { it == 0.toByte() }) break
                    entriesScanned++
                    val typeFlag = header[156].toInt().toChar()
                    val rawName = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val combinedName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                    val size = parseTarOctal(header, 124, 12)
                    val paddedSkip = ((size + 511L) / 512L) * 512L

                    if (typeFlag == 'L' && size in 1..65536) {
                        val nameBytes = readExactBytes(gzis, size.toInt())
                        skipFully(gzis, paddedSkip - size)
                        paxPath = nameBytes.toString(Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                        continue
                    }
                    if (typeFlag == 'x' && size in 1..65536) {
                        val paxBytes = readExactBytes(gzis, size.toInt())
                        skipFully(gzis, paddedSkip - size)
                        val paxText = paxBytes.toString(Charsets.UTF_8)
                        Regex("""\d+ path=([^\n]+)\n""").find(paxText)?.groupValues?.getOrNull(1)?.let {
                            paxPath = it
                        }
                        continue
                    }

                    val entryName = (paxPath ?: combinedName).replace('\\', '/').removePrefix("./").trimStart('/')
                    paxPath = null

                    val isNormalFile = typeFlag == '0' || typeFlag == '\u0000'
                    val segments = entryName.split('/').filter { it.isNotEmpty() }
                    val isRootPkg = isNormalFile && segments.size == 1 && segments[0] == "package.json"
                    val isSingleWrapPkg = isNormalFile && segments.size == 2 && segments[1] == "package.json" &&
                        segments[0] != "node_modules" && !segments[0].startsWith(".")

                    if ((isRootPkg || isSingleWrapPkg) && size in 2..MAX_PACKAGE_JSON_BYTES) {
                        val pkgBytes = readExactBytes(gzis, size.toInt())
                        skipFully(gzis, paddedSkip - size)
                        val parsed = parsePackageJsonMeta(pkgBytes.toString(Charsets.UTF_8))
                        if (parsed != null) {
                            if (isRootPkg || segments[0] == "package") return@runCatching parsed
                            if (fallbackMeta == null) fallbackMeta = parsed
                        }
                    } else if (paddedSkip > 0L) {
                        skipFully(gzis, paddedSkip)
                    }
                }
                fallbackMeta
            }
        }.getOrNull()
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readExactBytes(input: InputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        val n = readFully(input, out)
        return if (n == len) out else out.copyOf(n)
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var rem = bytes
        val scratch = ByteArray(8192)
        while (rem > 0L) {
            val toRead = minOf(rem, scratch.size.toLong()).toInt()
            val n = input.read(scratch, 0, toRead)
            if (n < 0) break
            rem -= n
        }
    }

    private fun parseTarString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = (offset + length).coerceAtMost(header.size)
        while (end < limit && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseTarOctal(header: ByteArray, offset: Int, length: Int): Long {
        val raw = parseTarString(header, offset, length).trim()
        if (raw.isEmpty()) return 0L
        return raw.toLongOrNull(8) ?: 0L
    }

    private fun ensureDirPermissionsUpTo(dir: File?, boundary: File) {
        var cur = dir
        val boundaryPath = boundary.canonicalPath
        while (cur != null) {
            cur.setReadable(true, false)
            cur.setExecutable(true, false)
            if (runCatching { cur.canonicalPath }.getOrNull() == boundaryPath) break
            cur = cur.parentFile
        }
    }

    private fun extractZipSafely(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        var entryCount = 0
        var totalExtracted = 0L
        val buf = ByteArray(16 * 1024)

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    error("ZIP 内文件数量超过限制（>$MAX_ZIP_ENTRIES）")
                }
                val name = entry.name.replace('\\', '/')
                if (name.isBlank() || name.startsWith("/") || name.split('/').any { it == ".." }) {
                    error("检测到不安全的压缩包路径：$name")
                }
                val outFile = File(canonicalDest, name).canonicalFile
                val destPrefix = canonicalDest.path + File.separator
                if (outFile.path != canonicalDest.path && !outFile.path.startsWith(destPrefix)) {
                    error("检测到路径穿越条目：$name")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                    ensureDirPermissionsUpTo(outFile, canonicalDest)
                } else {
                    val parent = outFile.parentFile
                    parent?.mkdirs()
                    ensureDirPermissionsUpTo(parent, canonicalDest)
                    var startsWithShebang = false
                    var checkedHeader = false
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            if (!checkedHeader && n >= 2) {
                                checkedHeader = true
                                startsWithShebang = buf[0] == '#'.code.toByte() && buf[1] == '!'.code.toByte()
                            }
                            totalExtracted += n
                            if (totalExtracted > MAX_EXTRACTED_BYTES) {
                                error("ZIP 解压后体积超过限制（最大 ${MAX_EXTRACTED_BYTES / (1024 * 1024)} MB）")
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                    outFile.setReadable(true, false)
                    val isBinEntry = name.contains("/bin/") || name.startsWith("bin/") || name.endsWith(".sh")
                    if (startsWithShebang || isBinEntry) {
                        outFile.setExecutable(true, false)
                    }
                }
                zis.closeEntry()
            }
        }
    }

    /**
     * Resolves the directory containing `package.json`. Supports both flat archives and
     * single top-level wrapper folders (such as GitHub "Download ZIP" or `npm pack` `package/`).
     */
    private fun resolvePackageRoot(extractDir: File): File? {
        if (File(extractDir, "package.json").isFile) return extractDir
        val children = extractDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && it.name != "__MACOSX" }
            .orEmpty()
        if (children.size == 1 && File(children[0], "package.json").isFile) {
            return children[0]
        }
        return null
    }

    private fun sanitizeBaseName(displayName: String): String {
        val stripped = displayName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .removeSuffix(".tar.gz")
            .removeSuffix(".TAR.GZ")
            .removeSuffix(".tgz")
            .removeSuffix(".TGZ")
            .removeSuffix(".zip")
            .removeSuffix(".ZIP")
        val clean = stripped.replace(Regex("""[^A-Za-z0-9._-]"""), "_").trim('_', '.')
        return clean.take(40).ifEmpty { "plugin" }
    }

    fun resolveDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    fun resolveFileSize(context: Context, uri: Uri): Long? {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).takeIf(File::isFile)?.length() }
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()?.takeIf { it >= 0L }
    }
}
