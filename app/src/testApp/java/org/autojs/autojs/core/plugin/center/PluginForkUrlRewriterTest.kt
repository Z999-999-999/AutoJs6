package org.autojs.autojs.core.plugin.center

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginForkUrlRewriterTest {

    @Test
    fun rewritesReleaseDownloadToFork() {
        assertEquals(
            "https://github.com/Z999-999-999/AutoJs6-Plugin-Ace-Editor/releases/download/v2.51.0/autojs6-plugin-ace-editor-v2.51.0-arm64-v8a-a994d481.apk",
            PluginForkUrlRewriter.rewrite(
                "https://github.com/SuperMonster003/AutoJs6-Plugin-Ace-Editor/releases/download/v2.51.0/autojs6-plugin-ace-editor-v2.51.0-arm64-v8a-a994d481.apk",
            ),
        )
    }

    @Test
    fun rewritesRawIconAndGarageAddressesToFork() {
        assertEquals(
            "https://raw.githubusercontent.com/Z999-999-999/AutoJs6-Official-Plugins-Index/main/icons/example/icon.png",
            PluginForkUrlRewriter.rewrite(
                "https://raw.githubusercontent.com/SuperMonster003/AutoJs6-Official-Plugins-Index/main/icons/example/icon.png",
            ),
        )
        assertEquals(
            "https://github.com/Z999-999-999/Auto.js-SDK-Plugins-Garage/raw/refs/heads/main/com.tony.websocket/websocket-plugin-1.0-buid-1.apk",
            PluginForkUrlRewriter.rewrite(
                "https://github.com/SuperMonster003/Auto.js-SDK-Plugins-Garage/raw/refs/heads/main/com.tony.websocket/websocket-plugin-1.0-buid-1.apk",
            ),
        )
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Z999-999-999/AutoJs6-Official-Plugins-Index@main/plugins.official.generated.json",
            PluginForkUrlRewriter.rewrite(
                "https://cdn.jsdelivr.net/gh/SuperMonster003/AutoJs6-Official-Plugins-Index@main/plugins.official.generated.json",
            ),
        )
    }

    @Test
    fun leavesNonForkedAndForeignAddressesUntouched() {
        val untouched = listOf(
            "https://github.com/SuperMonster003/AutoJs6/releases/download/v6.8.1/autojs6.apk",
            "https://github.com/SuperMonster003/AutoJs6-Shared-Assets/releases/download/ace-fonts-v1/font.woff2",
            "https://github.com/SuperMonster003/AutoJs6-VSCode-Extension",
            "https://github.com/example/AutoJs6-Plugin-Ace-Editor/releases/download/v1/plugin.apk",
            "https://github.com/Z999-999-999/AutoJs6-Plugin-Ace-Editor/releases/download/v2.51.0/plugin.apk",
            "https://example.test/SuperMonster003/AutoJs6-Plugin-Ace-Editor/plugin.apk",
        )
        untouched.forEach { assertEquals(it, PluginForkUrlRewriter.rewrite(it)) }
        assertNull(PluginForkUrlRewriter.rewrite(null))
    }

    @Test
    fun rewritesRepositoryOwnerOnlyForForkedPlugins() {
        assertEquals(
            PluginGitHubRepository("Z999-999-999", "AutoJs6-Plugin-Three-Maple-Image"),
            PluginForkUrlRewriter.rewriteRepository(
                PluginGitHubRepository("SuperMonster003", "AutoJs6-Plugin-Three-Maple-Image"),
            ),
        )
        assertEquals(
            PluginGitHubRepository("SuperMonster003", "AutoJs6"),
            PluginForkUrlRewriter.rewriteRepository(PluginGitHubRepository("SuperMonster003", "AutoJs6")),
        )
        assertNull(PluginForkUrlRewriter.rewriteRepository(null))
    }
}
