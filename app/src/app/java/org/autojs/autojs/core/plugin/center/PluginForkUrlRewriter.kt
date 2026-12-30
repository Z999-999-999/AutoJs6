package org.autojs.autojs.core.plugin.center

/**
 * Points plugin downloads at the Z999-999-999 forks of the official plugin repositories.
 *
 * The plugin indexes are fetched from the forks, but the generated index documents still carry
 * download, icon, instruction and changelog addresses under the upstream owner
 * (SuperMonster003). Every repository listed here has been forked to Z999-999-999 with its
 * latest release assets backed up under the same tag and asset names, so only the owner segment
 * of an address changes and the rest of the path stays identical. Addresses of repositories that
 * were not forked (for example AutoJs6 itself or AutoJs6-Shared-Assets), author names, package
 * names and other upstream references are left untouched.
 *
 * zh-CN: 把插件下载地址指向 Z999-999-999 名下官方插件仓库的 fork. 插件索引从 fork 获取, 但生成的
 * 索引文档中下载、图标、说明与更新日志地址仍在上游所有者 (SuperMonster003) 名下. 此处列出的每个
 * 仓库都已 fork 到 Z999-999-999, 且最新发行版资产已按相同标签与资产名备份, 因此只替换地址中的
 * 所有者一段, 其余路径保持一致. 未 fork 的仓库 (如 AutoJs6 本体、AutoJs6-Shared-Assets) 的地址、
 * 作者名、包名及其他上游引用保持原样.
 */
internal object PluginForkUrlRewriter {

    const val UPSTREAM_OWNER = "SuperMonster003"
    const val FORK_OWNER = "Z999-999-999"

    // The forked repositories (lowercase), including the two index hosts and the JetBrains plugin.
    // zh-CN: 已 fork 的仓库 (小写), 包括两个索引宿主仓库与 JetBrains 插件.
    private val FORKED_REPOSITORIES = setOf(
        "auto.js-sdk-plugins-garage",
        "autojs6-jetbrains-plugin",
        "autojs6-official-plugins-index",
        "autojs6-plugin-ace-editor",
        "autojs6-plugin-apk-builder-template",
        "autojs6-plugin-apk-inspector",
        "autojs6-plugin-autojs4-runtime",
        "autojs6-plugin-batch-rename",
        "autojs6-plugin-bun-runtime",
        "autojs6-plugin-bundled-libraries",
        "autojs6-plugin-dex-compiler",
        "autojs6-plugin-file-inspector",
        "autojs6-plugin-html-previewer",
        "autojs6-plugin-image-quantization",
        "autojs6-plugin-imgui",
        "autojs6-plugin-java-libraries",
        "autojs6-plugin-java-runtime",
        "autojs6-plugin-kotlin-runtime",
        "autojs6-plugin-lua-runtime",
        "autojs6-plugin-markdown-previewer",
        "autojs6-plugin-mcp-server",
        "autojs6-plugin-mediainfo",
        "autojs6-plugin-mlkit-barcode",
        "autojs6-plugin-mlkit-ocr",
        "autojs6-plugin-nodejs-runtime",
        "autojs6-plugin-offline-docs",
        "autojs6-plugin-opencv",
        "autojs6-plugin-paddle-ocr-pp-ocrv3",
        "autojs6-plugin-paddle-ocr-pp-ocrv3-paddle-lite",
        "autojs6-plugin-paddle-ocr-pp-ocrv4",
        "autojs6-plugin-paddle-ocr-pp-ocrv5",
        "autojs6-plugin-paddle-ocr-pp-ocrv6",
        "autojs6-plugin-pinyin",
        "autojs6-plugin-pinyin4j",
        "autojs6-plugin-python-runtime",
        "autojs6-plugin-quickjs-runtime",
        "autojs6-plugin-r8-compiler",
        "autojs6-plugin-rapid-ocr-pp-ocrv3",
        "autojs6-plugin-rapid-ocr-pp-ocrv6",
        "autojs6-plugin-three-adapt-a11y",
        "autojs6-plugin-three-amber-player",
        "autojs6-plugin-three-block-compose",
        "autojs6-plugin-three-chime-alarm",
        "autojs6-plugin-three-color-picker",
        "autojs6-plugin-three-folio-epub",
        "autojs6-plugin-three-hanzi-cc",
        "autojs6-plugin-three-macaw-speech",
        "autojs6-plugin-three-maple-image",
        "autojs6-plugin-three-paper-pdf",
        "autojs6-plugin-three-prism-camera",
        "autojs6-plugin-three-probe-debugger",
        "autojs6-plugin-three-setup-installer",
        "autojs6-plugin-three-shell-terminal",
        "autojs6-plugin-three-slate-studio",
        "autojs6-plugin-three-stack-archive",
        "autojs6-plugin-three-stamp-mail",
        "autojs6-plugin-three-stone-ai",
        "autojs6-plugin-three-stove-agent",
        "autojs6-plugin-three-tally-sheet",
        "autojs6-plugin-three-terra-player",
        "autojs6-plugin-typescript-engine",
        "autojs6-plugin-yolo-ncnn",
    )

    // github.com / raw.githubusercontent.com addresses, and the jsDelivr GitHub mirrors of them.
    // zh-CN: github.com / raw.githubusercontent.com 地址, 以及其 jsDelivr GitHub 镜像地址.
    private val GITHUB_URL = Regex(
        """^(https?://(?:www\.)?(?:github\.com|raw\.githubusercontent\.com)/)""" +
            """$UPSTREAM_OWNER/([^/?#@]+)(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val JSDELIVR_URL = Regex(
        """^(https?://(?:cdn|fastly)\.jsdelivr\.net/gh/)$UPSTREAM_OWNER/([^/?#@]+)(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** [url] with its owner replaced by the fork owner, or [url] itself when it is not a forked plugin address. */
    fun rewrite(url: String?): String? {
        val text = url ?: return null
        val match = GITHUB_URL.matchEntire(text) ?: JSDELIVR_URL.matchEntire(text) ?: return text
        val repository = match.groupValues[2]
        if (repository.lowercase() !in FORKED_REPOSITORIES) return text
        return "${match.groupValues[1]}$FORK_OWNER/$repository${match.groupValues[3]}"
    }

    /** [repository] under the fork owner, or [repository] itself when it was not forked. */
    fun rewriteRepository(repository: PluginGitHubRepository?): PluginGitHubRepository? {
        repository ?: return null
        if (!repository.owner.equals(UPSTREAM_OWNER, ignoreCase = true)) return repository
        if (repository.name.lowercase() !in FORKED_REPOSITORIES) return repository
        return repository.copy(owner = FORK_OWNER)
    }
}
