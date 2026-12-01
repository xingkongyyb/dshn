package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class EnvManagerTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private fun setupFakeRootfs(filesDir: File): File {
        val rootfs = File(filesDir, "linux/ubuntu")
        File(rootfs, "bin/sh").apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\n") }
        File(rootfs, "opt/node24/bin/node").apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\n") }
        File(rootfs, "opt/node24/lib/node_modules/@deepseek-ai/dsh/package.json").apply {
            parentFile!!.mkdirs()
            writeText("""{"version":"0.2.3-alpha.3"}""")
        }
        File(rootfs, "etc/resolv.conf").apply {
            parentFile!!.mkdirs()
            writeText("nameserver 127.0.0.53\n")
        }
        File(rootfs, "root/.dsh/sessions").mkdirs()
        File(rootfs, "root/.dsh/api_key").writeText("sk-live-keep-me")
        return rootfs
    }

    @Test
    fun syncsAssets_snapshots_andRejectsIncompatibleRollback() {
        val filesDir = tmp.newFolder("files")
        val rootfs = setupFakeRootfs(filesDir)

        val env = EnvManager(
            filesDir = filesDir,
            assetOpener = { path -> "// asset:$path\n".toByteArray() },
            commandRunner = { _, _ -> ContainerLauncher.Result(0, "PTY_LOAD_OK\nv24.22.3", "") }
        )

        val manifest = env.ensureRuntimeAssets()
        assertTrue(manifest.rootfsReady)
        assertEquals("0.2.3-alpha.3", manifest.dshVersion)
        assertTrue(EnvManager.isNodeVersionCompatible("v24.22.3"))
        assertTrue(EnvManager.isNodeVersionCompatible("v24.23.0"))
        assertFalse(EnvManager.isNodeVersionCompatible("v24.22.2"))
        assertFalse(EnvManager.isNodeVersionCompatible("v24.19.0"))
        assertFalse(EnvManager.isNodeVersionCompatible("v25.0.0"))
        assertFalse(EnvManager.isNodeVersionCompatible("v26.13.0"))
        assertTrue(EnvManager.isNodeVersionCompatible("v26.13.1"))
        assertTrue(EnvManager.isNodeVersionCompatible("v27.0.0"))
        assertTrue(EnvManager.isDshVersionAtTarget("0.2.3-alpha.3"))
        assertTrue(EnvManager.isDshVersionAtTarget("0.2.3-beta.1"))
        assertTrue(EnvManager.isDshVersionAtTarget("0.2.3"))
        assertFalse(EnvManager.isDshVersionAtTarget("0.2.3-alpha.2"))
        assertFalse(EnvManager.isDshVersionAtTarget("0.2.2-rc.5"))
        assertTrue(File(rootfs, "opt/dshn/dshn-bridge.patch.yml").exists())
        val resolv = File(rootfs, "etc/resolv.conf").readText()
        assertTrue(resolv.contains("223.5.5.5"))

        val sessFile = File(rootfs, "root/.dsh/sessions/s1.jsonl")
        sessFile.writeText("""{"id":"s1","formatVersion":1}""" + "\n")
        val snapRes = env.createSnapshot("baseline")
        assertTrue(snapRes.isSuccess)
        val snapId = snapRes.getOrThrow().id
        assertFalse(File(env.snapshotsDir, "$snapId/dsh-data/api_key").exists())

        sessFile.writeText("""{"id":"mutated"}""" + "\n")
        val restoreOk = env.restoreSnapshot(snapId)
        assertTrue(restoreOk.isSuccess)
        assertTrue(sessFile.readText().contains("formatVersion"))
        assertEquals("sk-live-keep-me", File(rootfs, "root/.dsh/api_key").readText())

        val snapSess = File(env.snapshotsDir, "$snapId/dsh-data/sessions/s1.jsonl")
        snapSess.writeText("""{"id":"s1","formatVersion":99}""" + "\n")
        val badRestore = env.restoreSnapshot(snapId)
        assertTrue(badRestore.isFailure)
        assertTrue(sessFile.readText().contains("formatVersion\":1"))

        snapSess.writeText("""{"id":"s1","formatVersion":4}""" + "\n")
        val futureZstd = File(env.snapshotsDir, "$snapId/dsh-data/sessions/proj/s1/session.v99.jsonl.zstd")
        futureZstd.parentFile!!.mkdirs()
        futureZstd.writeBytes(byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte()))
        val badZstdRestore = env.restoreSnapshot(snapId)
        assertTrue(badZstdRestore.isFailure)
    }

    @Test
    fun upgradesDshTransactionallyWithPreUpgradeSnapshot() {
        val filesDir = tmp.newFolder("files-upgrade")
        val rootfs = setupFakeRootfs(filesDir)
        val pkgJson = File(rootfs, "opt/node24/lib/node_modules/@deepseek-ai/dsh/package.json")
        pkgJson.writeText("""{"version":"0.2.2-rc.5"}""")

        val env = EnvManager(
            filesDir = filesDir,
            assetOpener = { path -> "// asset:$path\n".toByteArray() },
            commandRunner = { _, _ -> ContainerLauncher.Result(0, "PTY_LOAD_OK\nv24.22.3", "") },
            longCommandRunner = { exe, args, _ ->
                assertEquals("/opt/node24/bin/npm", exe)
                assertTrue(args.contains("@deepseek-ai/dsh@0.2.3-alpha.3"))
                assertTrue(args.any { it.startsWith("--allow-scripts=") })
                pkgJson.writeText("""{"version":"0.2.3-alpha.3"}""")
                ContainerLauncher.Result(0, "added 1 package", "")
            }
        )

        val res = env.upgradeDshToVersion("0.2.3-alpha.3")
        assertTrue(res.isSuccess)
        val report = res.getOrThrow()
        assertEquals("0.2.2-rc.5", report.previousVersion)
        assertEquals("0.2.3-alpha.3", report.installedVersion)
        assertTrue(report.selfTestPassed)
        assertTrue(!report.snapshotId.isNullOrBlank())
    }

    @Test
    fun installsBundledEnvironmentAtomicallyAndPreservesUserState() {
        val filesDir = tmp.newFolder("files-bundled")
        val oldDsh = File(filesDir, "linux/ubuntu/root/.dsh/sessions").apply { mkdirs() }
        File(filesDir, "linux/ubuntu/root/.dsh/api_key").writeText("sk-preserve-on-reinstall")
        File(oldDsh, "existing.jsonl").writeText("""{"id":"keep"}""" + "\n")

        val ubuntuTgz = buildSimpleTarGz(
            "bin/sh" to ("#!/bin/sh\n" to 0x1ED),
            "etc/resolv.conf" to ("" to 0x1A4)
        )
        val nodeTgz = buildSimpleTarGz(
            "node-v24.22.3-linux-arm64/bin/node" to ("NODE-ELF" to 0x1ED),
            "node-v24.22.3-linux-arm64/include/node/node_version.h" to (
                "#define NODE_MAJOR_VERSION 24\n#define NODE_MINOR_VERSION 22\n#define NODE_PATCH_VERSION 3\n" to 0x1A4
            )
        )
        val dshTgz = buildSimpleTarGz(
            "package.json" to ("""{"name":"@deepseek-ai/dsh","version":"0.2.3-alpha.3"}""" to 0x1A4),
            "lib/bin.js" to ("#!/usr/bin/env node\nconsole.log('ok');\n" to 0x1ED)
        )
        val caPem = "-----BEGIN CERTIFICATE-----\nTEST\n-----END CERTIFICATE-----\n".toByteArray()

        val manifestJson = """
            {
              "schemaVersion": 1,
              "bundleVersion": "0.3.2-test",
              "ubuntuVersion": "24.04.5",
              "nodeVersion": "v24.22.3",
              "dshVersion": "0.2.3-alpha.3",
              "minFreeSpaceMb": 1,
              "caCertAssetPath": "env/ca-certificates.crt",
              "archives": [
                {
                  "id": "ubuntu",
                  "labelZh": "Ubuntu",
                  "labelEn": "Ubuntu",
                  "assetPath": "env/ubuntu.tar.gz",
                  "targetSubdir": "",
                  "stripComponents": 0,
                  "sizeBytes": ${ubuntuTgz.size},
                  "sha256": "${sha256(ubuntuTgz)}"
                },
                {
                  "id": "node",
                  "labelZh": "Node",
                  "labelEn": "Node",
                  "assetPath": "env/node.tar.gz",
                  "targetSubdir": "opt/node24",
                  "stripComponents": 1,
                  "sizeBytes": ${nodeTgz.size},
                  "sha256": "${sha256(nodeTgz)}"
                },
                {
                  "id": "dsh",
                  "labelZh": "DSH",
                  "labelEn": "DSH",
                  "assetPath": "env/dsh.tar.gz",
                  "targetSubdir": "opt/node24/lib/node_modules/@deepseek-ai/dsh",
                  "stripComponents": 0,
                  "sizeBytes": ${dshTgz.size},
                  "sha256": "${sha256(dshTgz)}"
                }
              ],
              "symlinks": [
                {
                  "linkPath": "opt/node24/bin/dsh",
                  "target": "../lib/node_modules/@deepseek-ai/dsh/lib/bin.js"
                }
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val assets = mapOf(
            EnvManager.BUNDLED_ENV_MANIFEST_ASSET to manifestJson,
            "env/ubuntu.tar.gz" to ubuntuTgz,
            "env/node.tar.gz" to nodeTgz,
            "env/dsh.tar.gz" to dshTgz,
            "env/ca-certificates.crt" to caPem,
            "dshn/dshn-bridge.patch.yml" to "# patch\n".toByteArray(),
            "dshn/dshn-dns-preload.cjs" to "// dns\n".toByteArray(),
            "dshn/dshn-session-bridge.mjs" to "// bridge\n".toByteArray(),
            "dshn/dshn-mcp-relay.mjs" to "// relay\n".toByteArray(),
            "dshn/dshn-pty-runner.mjs" to "// pty\n".toByteArray()
        )
        val createdLinks = mutableListOf<Pair<String, String>>()
        val fakePosix = object : TarGzExtractor.PosixFsOps {
            override fun symlink(target: String, linkFile: File) {
                createdLinks += linkFile.name to target
                linkFile.parentFile?.mkdirs()
                linkFile.writeText("LINK:$target")
            }
            override fun chmod(file: File, mode: Int) {}
        }

        val env = EnvManager(
            filesDir = filesDir,
            assetOpener = { p -> assets[p] ?: error("missing $p") },
            posixOps = fakePosix
        )

        assertTrue(env.hasBundledEnvironment())
        val progressStages = mutableListOf<Int>()
        val result = env.installBundledEnvironment { p -> progressStages += p.stageIndex }
        assertTrue("Expected success but got: ${result.exceptionOrNull()}", result.isSuccess)

        val m = result.getOrThrow()
        assertTrue(m.rootfsReady)
        assertEquals("0.3.2-test", m.bundledEnvVersion)
        assertEquals("v24.22.3", m.nodeVersion)
        assertEquals("0.2.3-alpha.3", m.dshVersion)
        assertTrue(progressStages.contains(1) && progressStages.contains(4))
        assertTrue(createdLinks.any { it.first == "dsh" && it.second == "../lib/node_modules/@deepseek-ai/dsh/lib/bin.js" })
        assertTrue(File(env.rootfs, "etc/ssl/certs/ca-certificates.crt").exists())
        assertTrue(File(env.rootfs, "etc/resolv.conf").readText().contains("223.5.5.5"))
        assertTrue(File(env.rootfs, "root/.bashrc").readText().contains("/opt/node24/bin"))
        assertTrue(File(env.rootfs, "opt/dshn/dshn-session-bridge.mjs").exists())
        assertEquals("sk-preserve-on-reinstall", File(env.rootfs, "root/.dsh/api_key").readText())
        assertTrue(File(env.rootfs, "root/.dsh/sessions/existing.jsonl").exists())
    }

    @Test
    fun patchesDshBootProfileResolutionIdempotently() {
        val sample = """
            function prefixes(path) {
            	const configured = resolve(path) + sep;
            	const canonical = canonicalPath(path) + sep;
            	return canonical === configured ? [configured] : [configured, canonical];
            }
            function compileResolution(resolution) {
            	return {
            		entries: new Map(resolution.entries.map((entry) => [entry.name, {
            			...entry,
            			realDir: canonicalPath(entry.packageDir)
            		}])),
            		profilesDir: resolution.profilesDir,
            		profileDir: resolution.profileDir,
            		profilePaths: prefixes(resolution.profilesDir),
            		profile: resolution.profileDir === void 0 ? [] : prefixes(resolution.profileDir),
            		installationPaths: [...new Set(resolution.entries.filter((entry) => entry.scope === "installation").flatMap((entry) => prefixes(entry.packageDir)))],
            		linkedPaths: resolution.linkedRoots.flatMap((root) => prefixes(root.realPath))
            	};
            }
            function refresh() {
            		const current = [];
            		for (const entry of next.entries.values()) current.push(entry.realDir);
            		for (const root of successor.linkedRoots) current.push(root.realPath);
            		this.moved.forget(current);
            }
        """.trimIndent()
        val patched = EnvManager.patchDshBootResolutionSource(sample)
        assertTrue(patched != null)
        assertTrue(patched!!.contains("dshn-profile-resolution-opt-v1"))
        assertTrue(patched.contains("const linked = resolution.linkedRoots.length !== 0;"))
        assertTrue(patched.contains("if (this.moved.targets.size !== 0)"))
        // Second call must be a no-op (idempotent)
        assertEquals(null, EnvManager.patchDshBootResolutionSource(patched))

        // DSH 0.2.3-alpha.3+ layout includes `bundlePlugins` right after `entries`
        val sampleV023 = """
            function prefixes(path) {
            	const configured = resolve(path) + sep;
            	const canonical = canonicalPath(path) + sep;
            	return canonical === configured ? [configured] : [configured, canonical];
            }
            function compileResolution(resolution) {
            	return {
            		entries: new Map(resolution.entries.map((entry) => [entry.name, {
            			...entry,
            			realDir: canonicalPath(entry.packageDir)
            		}])),
            		bundlePlugins: new Map((resolution.bundlePlugins ?? []).map((plugin) => [plugin.name, plugin.bundleDir])),
            		profilesDir: resolution.profilesDir,
            		profileDir: resolution.profileDir,
            		profilePaths: prefixes(resolution.profilesDir),
            		profile: resolution.profileDir === void 0 ? [] : prefixes(resolution.profileDir),
            		installationPaths: [...new Set(resolution.entries.filter((entry) => entry.scope === "installation").flatMap((entry) => prefixes(entry.packageDir)))],
            		linkedPaths: resolution.linkedRoots.flatMap((root) => prefixes(root.realPath))
            	};
            }
            function refresh() {
            		const current = [];
            		for (const entry of next.entries.values()) current.push(entry.realDir);
            		for (const root of successor.linkedRoots) current.push(root.realPath);
            		this.moved.forget(current);
            }
        """.trimIndent()
        val patchedV023 = EnvManager.patchDshBootResolutionSource(sampleV023)
        assertTrue(patchedV023 != null)
        assertTrue(patchedV023!!.contains("dshn-profile-resolution-opt-v1"))
        assertTrue(patchedV023.contains("bundlePlugins: new Map((resolution.bundlePlugins ?? []).map((plugin) => [plugin.name, plugin.bundleDir])),"))
        assertTrue(patchedV023.contains("const linked = resolution.linkedRoots.length !== 0;"))
        assertTrue(patchedV023.contains("if (this.moved.targets.size !== 0)"))
        assertEquals(null, EnvManager.patchDshBootResolutionSource(patchedV023))
    }

    @Test
    fun migratesPreReleaseFlatCredentialsYamlIdempotently() {
        val legacy = "DEEPSEEK_API_KEY: sk-test-123\n"
        val migrated = EnvManager.migrateLegacyCredentialsYamlText(legacy)
        assertTrue(migrated != null)
        assertEquals("version: 1\nrefs:\n  DEEPSEEK_API_KEY: sk-test-123\n", migrated)
        assertEquals(null, EnvManager.migrateLegacyCredentialsYamlText(migrated!!))

        // YAML document marker + comment + nested version field inside an entry
        val withHeader = "---\n# old flat file\nmy_entry:\n  version: 2\n  value: abc\n"
        val migratedHeader = EnvManager.migrateLegacyCredentialsYamlText(withHeader)
        assertTrue(migratedHeader != null)
        assertTrue(migratedHeader!!.startsWith("version: 1\nrefs:\n  # old flat file\n  my_entry:\n    version: 2\n"))
        assertEquals(null, EnvManager.migrateLegacyCredentialsYamlText(migratedHeader))

        // Structured refs missing version: 1
        val refsOnly = "refs:\n  DEEPSEEK_API_KEY: sk-test\n"
        assertEquals("version: 1\nrefs:\n  DEEPSEEK_API_KEY: sk-test\n", EnvManager.migrateLegacyCredentialsYamlText(refsOnly))

        // Flow mapping + empty/comment no-ops
        assertEquals("version: 1\nrefs: {\"DEEPSEEK_API_KEY\":\"sk-1\"}\n", EnvManager.migrateLegacyCredentialsYamlText("{\"DEEPSEEK_API_KEY\":\"sk-1\"}\n"))
        assertEquals(null, EnvManager.migrateLegacyCredentialsYamlText("{}\n"))
        assertEquals(null, EnvManager.migrateLegacyCredentialsYamlText("# comment only\n"))
    }

    private val samplePatchYaml = """
        # Insert-only overlay for DSHN native Android integration.
        # Does not mutate any file inside @deepseek-ai/dsh.
        - insert:
            - id: speech-to-text
              name: /opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-experimental-speech-to-text/lib/index.js
              config:
                defaultProvider: auto
                autoOrder: [deepseek-asr]
            - id: speech-to-text-deepseek
              name: /opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-speech-to-text-deepseek/lib/index.js
            - id: text-to-speech
              name: /opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-text-to-speech/lib/index.js
              config:
                defaultProvider: deepseek-tts
            - id: text-to-speech-deepseek
              name: /opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-text-to-speech-deepseek/lib/index.js
            - id: dshn-session-bridge
              name: ./dshn-session-bridge.mjs

    """.trimIndent()

    @Test
    fun filterBridgePatchEntries_keepsEverything_whenAllAbsolutePathsExist() {
        val result = EnvManager.filterBridgePatchEntries(samplePatchYaml) { true }
        assertEquals(samplePatchYaml, result)
    }

    @Test
    fun filterBridgePatchEntries_dropsMissingVoiceModules_keepsRelativeBridgeEntry() {
        val result = EnvManager.filterBridgePatchEntries(samplePatchYaml) { false }
        assertFalse(result.contains("speech-to-text"))
        assertFalse(result.contains("text-to-speech"))
        assertTrue(result.contains("- id: dshn-session-bridge"))
        assertTrue(result.contains("name: ./dshn-session-bridge.mjs"))
        assertTrue(result.contains("- insert:"))
        // Still valid/parseable structure: header retained, exactly one entry left.
        assertEquals(1, Regex("""^\s*- id:""", RegexOption.MULTILINE).findAll(result).count())
    }

    @Test
    fun filterBridgePatchEntries_isIdempotent() {
        val existingPaths = setOf(
            "/opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-text-to-speech/lib/index.js"
        )
        val once = EnvManager.filterBridgePatchEntries(samplePatchYaml) { existingPaths.contains(it) }
        val twice = EnvManager.filterBridgePatchEntries(once) { existingPaths.contains(it) }
        assertEquals(once, twice)
        assertTrue(once.contains("- id: text-to-speech\n"))
        assertFalse(once.contains("- id: speech-to-text\n"))
        assertFalse(once.contains("- id: text-to-speech-deepseek"))
    }

    @Test
    fun ensureRuntimeAssets_stagesBridgePatchFilteredToWhatIsActuallyOnDiskRootfs() {
        val filesDir = tmp.newFolder("files-patch-filter")
        val rootfs = setupFakeRootfs(filesDir)
        // Only the text-to-speech voice module exists in this (older) DSH tree; the others + the
        // deepseek companion packages do not.
        File(
            rootfs,
            "opt/node24/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-text-to-speech/lib/index.js"
        ).apply { parentFile!!.mkdirs(); writeText("// present\n") }

        val env = EnvManager(
            filesDir = filesDir,
            assetOpener = { path ->
                if (path == "dshn/dshn-bridge.patch.yml") samplePatchYaml.toByteArray(Charsets.UTF_8)
                else "// asset:$path\n".toByteArray()
            },
            commandRunner = { _, _ -> ContainerLauncher.Result(0, "PTY_LOAD_OK\nv24.22.3", "") }
        )

        env.ensureRuntimeAssets()
        val staged = File(rootfs, "opt/dshn/dshn-bridge.patch.yml").readText(Charsets.UTF_8)
        assertTrue(staged.contains("- id: text-to-speech\n"))
        assertFalse(staged.contains("- id: speech-to-text"))
        assertFalse(staged.contains("- id: text-to-speech-deepseek"))
        assertTrue(staged.contains("- id: dshn-session-bridge"))
    }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun buildSimpleTarGz(vararg entries: Pair<String, Pair<String, Int>>): ByteArray {
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { gz ->
            for ((path, spec) in entries) {
                val data = spec.first.toByteArray(Charsets.UTF_8)
                val h = ByteArray(512)
                path.toByteArray(Charsets.UTF_8).copyInto(h, 0)
                spec.second.toString(8).padStart(7, '0').toByteArray(Charsets.US_ASCII).copyInto(h, 100)
                "0000000".toByteArray(Charsets.US_ASCII).copyInto(h, 108)
                "0000000".toByteArray(Charsets.US_ASCII).copyInto(h, 116)
                data.size.toString(8).padStart(11, '0').toByteArray(Charsets.US_ASCII).copyInto(h, 124)
                "14521000000".toByteArray(Charsets.US_ASCII).copyInto(h, 136)
                for (i in 148 until 156) h[i] = ' '.code.toByte()
                h[156] = '0'.code.toByte()
                "ustar\u000000".toByteArray(Charsets.US_ASCII).copyInto(h, 257)
                var sum = 0
                for (b in h) sum += (b.toInt() and 0xFF)
                sum.toString(8).padStart(6, '0').toByteArray(Charsets.US_ASCII).copyInto(h, 148)
                h[154] = 0
                h[155] = ' '.code.toByte()
                gz.write(h)
                gz.write(data)
                val rem = data.size % 512
                if (rem != 0) gz.write(ByteArray(512 - rem))
            }
            gz.write(ByteArray(1024))
        }
        return raw.toByteArray()
    }

    @Test
    fun ensureRuntimeAssetsSkipsRedundantReadsWhenApkFingerprintMatches() {
        val filesDir = File(System.getProperty("java.io.tmpdir"), "dshn-env-fast-${System.nanoTime()}").apply { mkdirs() }
        try {
            val rootfs = File(filesDir, "linux/ubuntu").apply { mkdirs() }
            File(rootfs, "bin/sh").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
            File(rootfs, "opt/node24/bin/node").apply { parentFile?.mkdirs(); writeText("node") }
            File(rootfs, "opt/node24/lib/node_modules/@deepseek-ai/dsh/package.json").apply {
                parentFile?.mkdirs()
                writeText("""{"version":"0.2.3-alpha.3"}""")
            }
            File(rootfs, "opt/node24/include/node/node_version.h").apply {
                parentFile?.mkdirs()
                writeText("#define NODE_MAJOR_VERSION 24\n#define NODE_MINOR_VERSION 22\n#define NODE_PATCH_VERSION 3\n")
            }

            val assets = mapOf(
                "dshn/dshn-bridge.patch.yml" to "# patch\n".toByteArray(),
                "dshn/dshn-dns-preload.cjs" to "// dns\n".toByteArray(),
                "dshn/dshn-session-bridge.mjs" to "// bridge\n".toByteArray(),
                "dshn/dshn-mcp-relay.mjs" to "// relay\n".toByteArray(),
                "dshn/dshn-pty-runner.mjs" to "// pty\n".toByteArray()
            )
            var openerCalls = 0
            var apkStamp = "133185162:1796128000000"
            val env = EnvManager(
                filesDir = filesDir,
                assetOpener = { p ->
                    openerCalls++
                    assets[p] ?: error("missing $p")
                },
                apkFingerprintProvider = { apkStamp }
            )

            // 1. Initial sync reads all bundled assets and records apkFingerprint
            val first = env.ensureRuntimeAssets()
            assertTrue(first.rootfsReady)
            assertEquals(apkStamp, first.apkFingerprint)
            assertTrue(openerCalls >= 5)

            // 2. Steady cold boot with unchanged APK skips APK reads completely
            val callsAfterFirst = openerCalls
            val second = env.ensureRuntimeAssets()
            assertEquals(first.assetBundleHash, second.assetBundleHash)
            assertEquals(callsAfterFirst, openerCalls)

            // 3. Explicit force=true re-verifies assets
            env.ensureRuntimeAssets(force = true)
            assertTrue(openerCalls > callsAfterFirst)

            // 4. Changing APK stamp invalidates fast path
            val callsAfterForce = openerCalls
            apkStamp = "133199999:1796129000000"
            val updated = env.ensureRuntimeAssets()
            assertEquals(apkStamp, updated.apkFingerprint)
            assertTrue(openerCalls > callsAfterForce)

            // 5. Missing staged file invalidates fast path even with identical APK stamp
            val callsAfterUpdate = openerCalls
            File(rootfs, "opt/dshn/dshn-session-bridge.mjs").delete()
            env.ensureRuntimeAssets()
            assertTrue(File(rootfs, "opt/dshn/dshn-session-bridge.mjs").isFile)
            assertTrue(openerCalls > callsAfterUpdate)
        } finally {
            filesDir.deleteRecursively()
        }
    }
}
