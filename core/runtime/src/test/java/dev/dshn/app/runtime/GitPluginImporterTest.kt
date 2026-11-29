package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitPluginImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsesGitHubGitLabGiteeAndShorthandSpecs() {
        assertTrue(GitPluginImporter.looksLikeGitUrl("https://github.com/acme/dsh-plugin"))
        assertTrue(GitPluginImporter.looksLikeGitUrl("github:acme/dsh-plugin#v1.2"))
        assertTrue(GitPluginImporter.looksLikeGitUrl("acme/dsh-plugin"))
        assertFalse(GitPluginImporter.looksLikeGitUrl("@deepseek-ai/dsh-cost-meter"))
        assertFalse(GitPluginImporter.looksLikeGitUrl("/root/local.tgz"))

        val gh = GitPluginImporter.parseGitSpec("https://github.com/acme/my-plugin/tree/dev/packages/bundle").getOrThrow()
        assertEquals(GitHostKind.GITHUB, gh.hostKind)
        assertEquals("acme", gh.owner)
        assertEquals("my-plugin", gh.repo)
        assertEquals("dev", gh.ref)
        assertEquals("packages/bundle", gh.subdir)
        assertEquals(
            listOf("https://codeload.github.com/acme/my-plugin/tar.gz/dev" to "tgz"),
            GitPluginImporter.buildCandidateArchiveUrls(gh)
        )

        val gl = GitPluginImporter.parseGitSpec("https://gitlab.com/team/ext.git#release-1").getOrThrow()
        assertEquals(GitHostKind.GITLAB, gl.hostKind)
        assertEquals("ext", gl.repo)
        assertEquals("release-1", gl.ref)

        val gitee = GitPluginImporter.parseGitSpec("https://gitee.com/cn/dsh-ext").getOrThrow()
        assertEquals(GitHostKind.GITEE, gitee.hostKind)
        assertTrue(GitPluginImporter.buildCandidateArchiveUrls(gitee).first().first.endsWith(".zip"))

        val badTraversal = GitPluginImporter.parseGitSpec("acme/repo", explicitSubdir = "../../etc")
        assertTrue(badTraversal.isFailure)
    }

    @Test
    fun resolvesRootSingleMonorepoAndRejectsAmbiguousMonorepo() {
        val repo1 = tmp.newFolder("repo-single-mono")
        File(repo1, "package.json").writeText("""{"name":"monorepo-root","private":true}""")
        val bundleDir = File(repo1, "packages/dsh-sample").apply { mkdirs() }
        File(bundleDir, "package.json").writeText("""{"name":"dsh-sample","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}""")

        val resolved = GitPluginImporter.resolvePluginPackageDir(repo1, "")
        assertEquals(bundleDir.canonicalFile, resolved.canonicalFile)

        // Adding a second DSH bundle makes auto-resolution ask for explicit subdir
        val bundle2 = File(repo1, "packages/dsh-second").apply { mkdirs() }
        File(bundle2, "package.json").writeText("""{"name":"dsh-second","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}""")
        val ambiguous = runCatching { GitPluginImporter.resolvePluginPackageDir(repo1, "") }
        assertTrue(ambiguous.isFailure)
        assertTrue(ambiguous.exceptionOrNull()?.message?.contains("packages/dsh-") == true)

        // Explicit subdir resolves cleanly
        assertEquals(bundle2.canonicalFile, GitPluginImporter.resolvePluginPackageDir(repo1, "packages/dsh-second").canonicalFile)
    }
}
