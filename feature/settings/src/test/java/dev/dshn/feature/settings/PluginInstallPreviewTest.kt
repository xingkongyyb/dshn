package dev.dshn.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginInstallPreviewTest {

    @Test
    fun parsesNpmGithubAndContainerPathSpecsForConfirmationDialog() {
        val npm = PluginInstallPreview.parseSpec("dsh-cost-meter@1.2.0")
        assertEquals("dsh-cost-meter", npm.packageName)
        assertTrue(npm.sourceZh.contains("npm"))

        val scoped = PluginInstallPreview.parseSpec("@deepseek-ai/dsh-foo@^0.2.0")
        assertEquals("@deepseek-ai/dsh-foo", scoped.packageName)
        assertTrue(scoped.sourceEn.contains("npm"))

        val gh = PluginInstallPreview.parseSpec("xingkongyyb/dsh-demo-plugin#main")
        assertEquals("dsh-demo-plugin", gh.packageName)
        assertTrue(gh.sourceZh.contains("GitHub"))

        val local = PluginInstallPreview.parseSpec("/root/my-plugin-1.0.0.tgz")
        assertEquals("my-plugin-1.0.0.tgz", local.packageName)
        assertTrue(local.sourceZh.contains("容器本地路径"))
    }
}
