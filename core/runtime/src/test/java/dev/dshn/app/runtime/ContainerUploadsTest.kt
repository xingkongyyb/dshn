package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ContainerUploadsTest {

    @Test
    fun sanitizeFileNameStripsSeparatorsAndControlChars() {
        val traversal = ContainerUploads.sanitizeFileName("../../etc/passwd")
        assertTrue("must not contain a path separator: $traversal", !traversal.contains('/') && !traversal.contains('\\'))
        assertEquals("a_b.txt", ContainerUploads.sanitizeFileName("a\u0000b.txt"))
        assertEquals("report.pdf", ContainerUploads.sanitizeFileName("report.pdf"))
        assertEquals("file", ContainerUploads.sanitizeFileName("   "))
        assertEquals("file", ContainerUploads.sanitizeFileName("."))
        assertEquals("file", ContainerUploads.sanitizeFileName(".."))
        assertEquals("file", ContainerUploads.sanitizeFileName("/../"))
        assertEquals("file", ContainerUploads.sanitizeFileName("..."))
    }

    @Test
    fun sanitizeFileNameKeepsExtensionWhenTruncating() {
        val long = "x".repeat(300) + ".pdf"
        val result = ContainerUploads.sanitizeFileName(long, maxLength = 20)
        assertTrue(result.endsWith(".pdf"))
        assertTrue(result.length <= 20)
    }

    @Test
    fun sanitizeFileNameTreatsOverlongSuffixAsNotAnExtension() {
        // "suffix" here is 13 chars, past the 12-char extension cutoff, so it's not treated as one.
        val result = ContainerUploads.sanitizeFileName("name.not-an-extension")
        assertEquals("name.not-an-extension", result)
    }

    @Test
    fun dedupeNameAddsNumberedSuffixes() {
        assertEquals("a.txt", ContainerUploads.dedupeName("a.txt", emptySet()))
        assertEquals("a (2).txt", ContainerUploads.dedupeName("a.txt", setOf("a.txt")))
        assertEquals("a (3).txt", ContainerUploads.dedupeName("a.txt", setOf("a.txt", "a (2).txt")))
        assertEquals("noext (2)", ContainerUploads.dedupeName("noext", setOf("noext")))
    }

    @Test
    fun containerPathMapsRootPathsUnderRootfs() {
        val rootfs = File("/data/data/pkg/linux/ubuntu")
        val host = ContainerUploads.containerPathToHost("/root/uploads/x.pdf", rootfs, workspaceBindHostDir = null)
        assertEquals(File(rootfs, "root/uploads/x.pdf"), host)
    }

    @Test
    fun containerPathMapsWorkspacePathsUnderTheHostBindDir() {
        val rootfs = File("/data/data/pkg/linux/ubuntu")
        val bind = File("/storage/emulated/0/Documents/proj")
        val host = ContainerUploads.containerPathToHost("/mnt/workspace/uploads/x.pdf", rootfs, bind)
        assertEquals(File(bind, "uploads/x.pdf"), host)
    }

    @Test
    fun containerPathFallsBackToRootfsWhenNoWorkspaceBindConfigured() {
        val rootfs = File("/data/data/pkg/linux/ubuntu")
        val host = ContainerUploads.containerPathToHost("/mnt/workspace/x.pdf", rootfs, workspaceBindHostDir = null)
        assertEquals(File(rootfs, "mnt/workspace/x.pdf"), host)
    }

    @Test
    fun formatSizeUsesTheRightUnit() {
        assertEquals("96 B", ContainerUploads.formatSize(96))
        assertEquals("1.0 KB", ContainerUploads.formatSize(1024))
        assertEquals("1.2 MB", ContainerUploads.formatSize((1.2 * 1024 * 1024).toLong()))
    }

    @Test
    fun promptBlockListsEachUploadWithItsContainerPathAndSize() {
        assertEquals("", ContainerUploads.promptBlock(emptyList()))
        val uploads = listOf(
            UiPendingUpload("1", "x.pdf", (1.2 * 1024 * 1024).toLong(), "/root/uploads/x.pdf"),
            UiPendingUpload("2", "y.txt", 512, "/root/uploads/y.txt")
        )
        val block = ContainerUploads.promptBlock(uploads)
        assertEquals(
            "附件（已复制到容器）：\n" +
                "- /root/uploads/x.pdf（1.2 MB）\n" +
                "- /root/uploads/y.txt（512 B）",
            block
        )
        val enBlock = ContainerUploads.promptBlock(uploads, isZh = false)
        assertEquals(
            "Attachments (copied to container):\n" +
                "- /root/uploads/x.pdf (1.2 MB)\n" +
                "- /root/uploads/y.txt (512 B)",
            enBlock
        )
    }
}
