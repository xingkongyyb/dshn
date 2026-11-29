package dev.dshn.app.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

enum class GitHostKind {
    GITHUB,
    GITLAB,
    GITEE,
    DIRECT_ARCHIVE
}

data class ParsedGitPluginSpec(
    val hostKind: GitHostKind,
    val owner: String = "",
    val repo: String = "",
    val ref: String = "",
    val subdir: String = "",
    val directUrl: String = ""
) {
    val displayLabel: String
        get() = when (hostKind) {
            GitHostKind.DIRECT_ARCHIVE -> directUrl.substringAfterLast('/').ifBlank { directUrl }
            else -> buildString {
                append("$owner/$repo")
                if (ref.isNotBlank()) append("@$ref")
                if (subdir.isNotBlank()) append(":$subdir")
            }
        }
}

/**
 * Downloads and stages a DSH plugin directly from a Git repository (GitHub, GitLab, Gitee, or
 * direct `.tar.gz`/`.zip` archive URL) into `/root/.dsh/local-plugins/` using pure Kotlin HTTPS +
 * hardened extraction — requiring NO `git` binary inside the Ubuntu container.
 *
 * Supports:
 * - `https://github.com/owner/repo`, `.git`, `/tree/<ref>/<subdir>`, `#<ref>`
 * - `github:owner/repo#ref` and `owner/repo#ref`
 * - `https://gitlab.com/owner/repo` (including `/-/tree/<ref>/<subdir>`)
 * - `https://gitee.com/owner/repo` (including `/tree/<ref>/<subdir>`)
 * - Optional branch/tag/commit override, monorepo subdirectory selection (with auto-discovery of
 *   `dsh.bundle` packages), and optional bearer/access token for private repositories.
 */
object GitPluginImporter {
    private const val MAX_ARCHIVE_BYTES = 96L * 1024L * 1024L
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun looksLikeGitUrl(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        return s.startsWith("github:", ignoreCase = true) ||
            s.startsWith("git+https://", ignoreCase = true) ||
            s.startsWith("git+http://", ignoreCase = true) ||
            s.startsWith("https://github.com/", ignoreCase = true) ||
            s.startsWith("https://gitlab.com/", ignoreCase = true) ||
            s.startsWith("https://gitee.com/", ignoreCase = true) ||
            (s.startsWith("https://") && (s.endsWith(".git") || s.endsWith(".tar.gz") || s.endsWith(".tgz") || s.endsWith(".zip"))) ||
            (!s.startsWith("@") && !s.startsWith("/") && !s.startsWith(".") && s.count { it == '/' } == 1 && !s.contains(' '))
    }

    fun parseGitSpec(
        rawSpec: String,
        explicitRef: String = "",
        explicitSubdir: String = ""
    ): Result<ParsedGitPluginSpec> = runCatching {
        var input = rawSpec.trim()
        require(input.isNotEmpty()) { "请输入 Git 仓库地址" }
        input = input.removePrefix("git+")

        var hashRef = ""
        val hashIdx = input.indexOf('#')
        if (hashIdx >= 0) {
            hashRef = input.substring(hashIdx + 1).trim()
            input = input.substring(0, hashIdx).trim()
        }

        // Shorthand: `github:owner/repo` or `owner/repo`
        if (input.startsWith("github:", ignoreCase = true) ||
            (!input.contains("://") && !input.startsWith("@") && input.contains('/'))
        ) {
            val cleaned = input.removePrefix("github:").removePrefix("GITHUB:").trim('/').removeSuffix(".git")
            val segs = cleaned.split('/').filter { it.isNotBlank() }
            require(segs.size >= 2) { "GitHub 简写格式应为 owner/repo" }
            val owner = segs[0]
            val repo = segs[1].removeSuffix(".git")
            val inlineSubdir = if (segs.size > 2) segs.drop(2).joinToString("/") else ""
            return@runCatching ParsedGitPluginSpec(
                hostKind = GitHostKind.GITHUB,
                owner = owner,
                repo = repo,
                ref = explicitRef.trim().ifEmpty { hashRef },
                subdir = normalizeSubdir(explicitSubdir.ifBlank { inlineSubdir })
            )
        }

        val uri = runCatching { URI(input) }.getOrNull()
            ?: throw IllegalArgumentException("无法解析仓库 URL：$input")
        val scheme = uri.scheme?.lowercase()
        require(scheme == "https" || scheme == "http") { "仅支持 https:// 或 http:// Git 仓库地址" }
        val host = uri.host?.lowercase().orEmpty()
        require(host.isNotBlank()) { "仓库 URL 缺少域名" }

        val pathSegs = (uri.path ?: "").split('/').filter { it.isNotBlank() }
        val lowerPath = (uri.path ?: "").lowercase()
        if (lowerPath.endsWith(".tar.gz") || lowerPath.endsWith(".tgz") || lowerPath.endsWith(".zip")) {
            return@runCatching ParsedGitPluginSpec(
                hostKind = GitHostKind.DIRECT_ARCHIVE,
                ref = explicitRef.trim().ifEmpty { hashRef },
                subdir = normalizeSubdir(explicitSubdir),
                directUrl = input
            )
        }

        val hostKind = when {
            host == "github.com" || host == "www.github.com" -> GitHostKind.GITHUB
            host == "gitlab.com" || host == "www.gitlab.com" -> GitHostKind.GITLAB
            host == "gitee.com" || host == "www.gitee.com" -> GitHostKind.GITEE
            else -> throw IllegalArgumentException(
                "暂不支持直接下载主机 $host；请使用 GitHub / GitLab / Gitee 仓库地址，或直接提供 .tar.gz / .zip 归档链接"
            )
        }
        require(pathSegs.size >= 2) { "仓库路径不完整，应包含 owner/repo" }
        val owner = pathSegs[0]
        val repo = pathSegs[1].removeSuffix(".git")
        var parsedRef = hashRef
        var parsedSubdir = ""

        if (hostKind == GitHostKind.GITLAB && pathSegs.size >= 5 && pathSegs[2] == "-" && pathSegs[3] == "tree") {
            parsedRef = pathSegs[4]
            if (pathSegs.size > 5) parsedSubdir = pathSegs.drop(5).joinToString("/")
        } else if ((hostKind == GitHostKind.GITHUB || hostKind == GitHostKind.GITEE) && pathSegs.size >= 4 && pathSegs[2] == "tree") {
            parsedRef = pathSegs[3]
            if (pathSegs.size > 4) parsedSubdir = pathSegs.drop(4).joinToString("/")
        }

        ParsedGitPluginSpec(
            hostKind = hostKind,
            owner = owner,
            repo = repo,
            ref = explicitRef.trim().ifEmpty { parsedRef },
            subdir = normalizeSubdir(explicitSubdir.ifBlank { parsedSubdir })
        )
    }

    internal fun buildCandidateArchiveUrls(spec: ParsedGitPluginSpec): List<Pair<String, String>> {
        if (spec.hostKind == GitHostKind.DIRECT_ARCHIVE) {
            val kind = if (spec.directUrl.lowercase().endsWith(".zip")) "zip" else "tgz"
            return listOf(spec.directUrl to kind)
        }
        val refs = if (spec.ref.isNotBlank()) {
            listOf(spec.ref)
        } else {
            when (spec.hostKind) {
                GitHostKind.GITHUB -> listOf("HEAD", "main", "master")
                GitHostKind.GITLAB -> listOf("HEAD", "main", "master")
                GitHostKind.GITEE -> listOf("master", "main")
                GitHostKind.DIRECT_ARCHIVE -> emptyList()
            }
        }
        return refs.map { r ->
            when (spec.hostKind) {
                GitHostKind.GITHUB ->
                    "https://codeload.github.com/${spec.owner}/${spec.repo}/tar.gz/$r" to "tgz"
                GitHostKind.GITLAB ->
                    "https://gitlab.com/${spec.owner}/${spec.repo}/-/archive/$r/${spec.repo}-$r.tar.gz" to "tgz"
                GitHostKind.GITEE ->
                    "https://gitee.com/${spec.owner}/${spec.repo}/repository/archive/$r.zip" to "zip"
                GitHostKind.DIRECT_ARCHIVE -> spec.directUrl to "tgz"
            }
        }
    }

    fun stageFromGitSpec(
        rootfs: File,
        rawUrl: String,
        ref: String = "",
        subdir: String = "",
        accessToken: String? = null
    ): Result<StagedLocalPlugin> = runCatching {
        val spec = parseGitSpec(rawUrl, explicitRef = ref, explicitSubdir = subdir).getOrThrow()
        val candidates = buildCandidateArchiveUrls(spec)
        require(candidates.isNotEmpty()) { "无法生成仓库归档下载地址" }

        val token = accessToken?.trim()?.takeIf { it.isNotEmpty() }
        var lastError: Throwable? = null
        var downloadedBytes: ByteArray? = null
        var archiveKind = "tgz"

        for ((url, kind) in candidates) {
            val attempt = downloadBounded(url, token, spec.hostKind)
            if (attempt.isSuccess) {
                downloadedBytes = attempt.getOrThrow()
                archiveKind = kind
                break
            } else {
                lastError = attempt.exceptionOrNull()
            }
        }

        val bytes = downloadedBytes
            ?: throw IllegalStateException(lastError?.message ?: "下载 Git 仓库失败，请检查网络、仓库地址或分支名称")

        val stagingRoot = LocalPluginImporter.stagingRoot(rootfs).apply { mkdirs() }
        stagingRoot.setReadable(true, false)
        stagingRoot.setExecutable(true, false)

        val safeRepo = (spec.repo.ifBlank { "git-plugin" })
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .take(36)
            .ifEmpty { "git-plugin" }
        val ts = System.currentTimeMillis()
        val extractDirName = "git-$safeRepo-$ts"
        val extractDir = File(stagingRoot, extractDirName).apply { mkdirs() }

        try {
            if (archiveKind == "zip" || isZipBytes(bytes)) {
                val stagedZip = LocalPluginImporter.stageLocalPluginStream(
                    rootfs = rootfs,
                    displayName = "$safeRepo.zip",
                    input = ByteArrayInputStream(bytes)
                )
                // If no explicit subdir and LocalPluginImporter already resolved root package.json, use it directly
                if (spec.subdir.isBlank() && stagedZip.isSuccess) {
                    extractDir.deleteRecursively()
                    return@runCatching stagedZip.getOrThrow()
                }
                // Otherwise extract manually to resolve subdir or monorepo bundle
                stagedZip.getOrNull()?.let { LocalPluginImporter.deleteStagedArtifact(it) }
                extractZipInto(bytes, extractDir)
            } else {
                TarGzExtractor.extract(
                    gzipStream = ByteArrayInputStream(bytes),
                    destDir = extractDir,
                    stripComponents = 1
                )
            }

            val repoRoot = unwrapSingleTopDirIfNeeded(extractDir)
            val resolvedPkgDir = resolvePluginPackageDir(repoRoot, spec.subdir)
            val relPath = resolvedPkgDir.canonicalFile.toRelativeString(stagingRoot.canonicalFile)
                .replace(File.separatorChar, '/')
            LocalPluginImporter.enforceStagingQuota(stagingRoot, preserveEntry = extractDir)
            StagedLocalPlugin(
                containerPath = "${LocalPluginImporter.CONTAINER_LOCAL_PLUGINS_DIR}/$relPath",
                hostFile = resolvedPkgDir,
                stagingEntry = extractDir,
                kind = "directory"
            )
        } catch (t: Throwable) {
            extractDir.deleteRecursively()
            throw t
        }
    }

    internal fun resolvePluginPackageDir(repoRoot: File, subdir: String): File {
        val canonicalRoot = repoRoot.canonicalFile
        if (subdir.isNotBlank()) {
            val target = File(canonicalRoot, subdir).canonicalFile
            val rootPrefix = canonicalRoot.path + File.separator
            require(target.path == canonicalRoot.path || target.path.startsWith(rootPrefix)) {
                "子目录路径越界：$subdir"
            }
            require(File(target, "package.json").isFile) {
                "指定子目录「$subdir」中未找到 package.json"
            }
            return target
        }

        // Prefer root if it declares `package.json` with `dsh.bundle` (or has no nested bundles)
        val rootPkg = File(canonicalRoot, "package.json")
        if (rootPkg.isFile && declaresDshBundle(rootPkg)) {
            return canonicalRoot
        }

        // Discover nested DSH bundle packages in monorepos (up to depth 2, e.g. packages/<name>)
        val discovered = mutableListOf<File>()
        discoverDshBundleDirs(canonicalRoot, depth = 0, maxDepth = 2, out = discovered)
        when {
            discovered.size == 1 -> return discovered.first()
            discovered.size > 1 -> {
                val rels = discovered.take(6).map {
                    it.canonicalFile.toRelativeString(canonicalRoot).replace(File.separatorChar, '/')
                }
                throw IllegalStateException(
                    "该仓库包含多个 DSH 插件包，请在「子目录」中指定其一：${rels.joinToString(", ")}"
                )
            }
            rootPkg.isFile -> return canonicalRoot
            else -> throw IllegalStateException("仓库根目录及子目录均未找到 package.json，不是有效的 DSH 插件仓库")
        }
    }

    private fun discoverDshBundleDirs(dir: File, depth: Int, maxDepth: Int, out: MutableList<File>) {
        if (depth > maxDepth) return
        val children = dir.listFiles().orEmpty()
        for (child in children) {
            if (!child.isDirectory) continue
            if (child.name.startsWith(".") || child.name == "node_modules" || child.name == "__MACOSX") continue
            val pkg = File(child, "package.json")
            if (pkg.isFile && declaresDshBundle(pkg)) {
                out.add(child)
            } else if (depth < maxDepth) {
                discoverDshBundleDirs(child, depth + 1, maxDepth, out)
            }
        }
    }

    private fun declaresDshBundle(pkgJsonFile: File): Boolean = runCatching {
        val obj = json.parseToJsonElement(pkgJsonFile.readText(Charsets.UTF_8)).jsonObject
        val dsh = obj["dsh"]?.jsonObject ?: return@runCatching false
        dsh["bundle"] != null
    }.getOrDefault(false)

    private fun unwrapSingleTopDirIfNeeded(dir: File): File {
        if (File(dir, "package.json").isFile) return dir
        val children = dir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && it.name != "__MACOSX" }
            .orEmpty()
        return if (children.size == 1) children[0] else dir
    }

    private fun extractZipInto(zipBytes: ByteArray, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        val buf = ByteArray(16 * 1024)
        var entries = 0
        var total = 0L
        java.util.zip.ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries++
                require(entries <= 5_000) { "仓库文件数量超过限制（>5000）" }
                val name = entry.name.replace('\\', '/')
                require(name.isNotBlank() && !name.startsWith("/") && name.split('/').none { it == ".." }) {
                    "检测到不安全的压缩包路径：$name"
                }
                val outFile = File(canonicalDest, name).canonicalFile
                val destPrefix = canonicalDest.path + File.separator
                require(outFile.path == canonicalDest.path || outFile.path.startsWith(destPrefix)) {
                    "检测到路径穿越条目：$name"
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { fos ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 192L * 1024L * 1024L) { "仓库解压体积超过 192 MB 限制" }
                            fos.write(buf, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun downloadBounded(
        urlStr: String,
        token: String?,
        hostKind: GitHostKind
    ): Result<ByteArray> = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DSHN/1.0")
            if (!token.isNullOrBlank()) {
                when (hostKind) {
                    GitHostKind.GITLAB -> setRequestProperty("PRIVATE-TOKEN", token)
                    else -> setRequestProperty("Authorization", "Bearer $token")
                }
            }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> "仓库鉴权失败（HTTP $code），若是私有仓库请填写 Access Token"
                    404 -> "未找到仓库或分支（HTTP 404）：$urlStr"
                    else -> "下载失败（HTTP $code）"
                }
                throw IllegalStateException(hint)
            }
            conn.inputStream.use { readBoundedBytes(it, MAX_ARCHIVE_BYTES) }
        } finally {
            conn.disconnect()
        }
    }

    private fun readBoundedBytes(inp: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBytes) { "仓库压缩包超过 ${maxBytes / (1024 * 1024)} MB 上限" }
            out.write(buf, 0, n)
        }
        require(total > 0L) { "下载的归档内容为空" }
        return out.toByteArray()
    }

    private fun isZipBytes(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x50 && (bytes[1].toInt() and 0xFF) == 0x4B

    private fun normalizeSubdir(raw: String): String =
        raw.trim().replace('\\', '/').trim('/').also { clean ->
            require(clean.split('/').none { it == ".." }) { "子目录不允许包含 .." }
        }
}
