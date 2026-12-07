package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalPluginImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildValidPluginTgz(
        pkgJson: String = """{"name":"my-custom-plugin","version":"1.0.0","dsh":{"bundle":{"patch":"./patch.yml"}}}""",
        prefix: String = "package"
    ): ByteArray {
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { gz ->
            val entries = listOf(
                "$prefix/package.json" to pkgJson.toByteArray(Charsets.UTF_8),
                "$prefix/index.js" to "export function apply() {}\n".toByteArray(Charsets.UTF_8)
            )
            for ((path, data) in entries) {
                val h = ByteArray(512)
                path.toByteArray(Charsets.UTF_8).copyInto(h, 0)
                "0000644".toByteArray(Charsets.US_ASCII).copyInto(h, 100)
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
    fun stagesTgzTarballIntoContainerLocalPluginsDir() {
        val rootfs = tmp.newFolder("ubuntu")
        val gzBytes = buildValidPluginTgz()
        val res = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "my-custom-plugin-1.0.0.tgz",
            input = ByteArrayInputStream(gzBytes)
        )
        assertTrue(res.isSuccess)
        val staged = res.getOrThrow()
        assertEquals("tarball", staged.kind)
        assertTrue(staged.containerPath.startsWith("/root/.dsh/local-plugins/my-custom-plugin-1.0.0-"))
        assertTrue(staged.containerPath.endsWith(".tgz"))
        assertTrue(staged.hostFile.isFile)
        assertNotNull(staged.packageMeta)
        assertEquals("my-custom-plugin", staged.packageMeta!!.name)
        assertTrue(staged.packageMeta!!.hasDshBundle)
    }

    @Test
    fun rejectsTgzMissingDshBundleManifestBeforeCallingPnpm() {
        val rootfs = tmp.newFolder("ubuntu-nonbundle")
        val gzBytes = buildValidPluginTgz(pkgJson = """{"name":"plain-npm-lib","version":"1.0.0"}""")
        val res = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "plain-npm-lib.tgz",
            input = ByteArrayInputStream(gzBytes)
        )
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("dsh.bundle"))
    }

    @Test
    fun stagesZipAndUnwrapsSingleTopLevelPackageFolder() {
        val rootfs = tmp.newFolder("ubuntu")
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                // Intentionally omit explicit directory entry to verify intermediate dir creation & perms
                zos.putNextEntry(ZipEntry("dsh-plugin-demo-main/package.json"))
                zos.write("""{"name":"dsh-plugin-demo","version":"1.0.0","dsh":{"bundle":{}}}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("dsh-plugin-demo-main/bin/run.sh"))
                zos.write("#!/bin/sh\necho ok\n".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val res = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "dsh-plugin-demo-main.zip",
            input = ByteArrayInputStream(zipBytes)
        )
        assertTrue(res.isSuccess)
        val staged = res.getOrThrow()
        assertEquals("directory", staged.kind)
        assertTrue(staged.containerPath.endsWith("/dsh-plugin-demo-main"))
        assertTrue(File(staged.hostFile, "package.json").isFile)
        assertEquals("dsh-plugin-demo", staged.packageMeta?.name)
    }

    @Test
    fun rejectsZipSlipPathTraversal() {
        val rootfs = tmp.newFolder("ubuntu")
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../escape.txt"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val res = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "evil.zip",
            input = ByteArrayInputStream(zipBytes)
        )
        assertTrue(res.isFailure)
    }

    @Test
    fun rejectsUnsupportedOrNonPackageFiles() {
        val rootfs = tmp.newFolder("ubuntu")
        val plainRes = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "notes.txt",
            input = ByteArrayInputStream("hello world".toByteArray())
        )
        assertTrue(plainRes.isFailure)

        val zipWithoutPkg = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("readme.md"))
                zos.write("# no package".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val zipRes = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "nopkg.zip",
            input = ByteArrayInputStream(zipWithoutPkg)
        )
        assertTrue(zipRes.isFailure)
    }

    @Test
    fun enforcesTotalStagingQuotaProtectsReferencedAndSupportsCleanup() {
        val rootfs = tmp.newFolder("ubuntu")
        val gzPayload = buildValidPluginTgz()
        val first = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "plugin-old.tgz",
            input = ByteArrayInputStream(gzPayload),
            maxTotalStagingBytes = 10_000L
        ).getOrThrow()
        first.stagingEntry.setLastModified(System.currentTimeMillis() - 60_000L)

        // Second import with tiny cap evicts unreferenced older tarball while keeping the new one
        val second = LocalPluginImporter.stageLocalPluginStream(
            rootfs = rootfs,
            displayName = "plugin-new.tgz",
            input = ByteArrayInputStream(gzPayload),
            maxTotalStagingBytes = gzPayload.size.toLong() + 10L
        ).getOrThrow()

        assertFalse("Old staged tarball should have been evicted by quota", first.stagingEntry.exists())
        assertTrue("Newly staged tarball must remain preserved", second.stagingEntry.exists())
        assertEquals(second.stagingEntry.length(), LocalPluginImporter.stagingUsageBytes(rootfs))

        // Mark `second` as actively referenced by acp/package.json; default clear must preserve it
        val acpPkg = File(rootfs, "root/.dsh/profiles/acp/package.json")
        acpPkg.parentFile!!.mkdirs()
        acpPkg.writeText("""{"dependencies":{"my-custom-plugin":"file:../../local-plugins/${second.stagingEntry.name}"}}""")

        val (removedProtected, _) = LocalPluginImporter.clearStagingDir(rootfs)
        assertEquals(0, removedProtected)
        assertTrue(second.stagingEntry.exists())

        // Explicit full clear removes even referenced entries when requested
        val (removedAll, freedBytes) = LocalPluginImporter.clearStagingDir(rootfs, includeReferenced = true)
        assertEquals(1, removedAll)
        assertEquals(gzPayload.size.toLong(), freedBytes)
        assertEquals(0L, LocalPluginImporter.stagingUsageBytes(rootfs))
    }
}
