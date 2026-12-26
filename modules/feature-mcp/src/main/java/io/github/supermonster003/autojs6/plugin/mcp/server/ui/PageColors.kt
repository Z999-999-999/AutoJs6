package io.github.supermonster003.autojs6.plugin.mcp.server.ui

import android.graphics.Color

/**
 * The colors of the built-in MCP pages: a low-saturation teal Material 3
 * tool palette (the same design language as the host's cloud-control /
 * settings / HID pages), fixed instead of following the host theme color so
 * the page reads as one tool surface in either night mode. Only the night
 * mode and language still follow AutoJs6 ([HostAppearance]).
 * zh-CN: 内置 MCP 页面的配色: 低饱和青绿 Material 3 工具风 (与本体云控 /
 * 设置 / HID 页同一设计语言), 固定配色而不跟随宿主主题色, 两种夜间模式下
 * 都是一张完整的工具界面. 只有夜间模式与语言仍跟随 AutoJs6
 * ([HostAppearance]).
 */
internal class PageColors(private val appearance: HostAppearance) {
    val dark: Boolean get() = appearance.dark

    /** App bar / status bar: deep muted teal (light) or raised teal-grey (dark). */
    val primary: Int get() = if (dark) 0xff1d2b28.toInt() else 0xff2f6f66.toInt()
    val onPrimary: Int get() = if (dark) 0xffd7e8e3.toInt() else Color.WHITE
    val lightPrimary: Boolean get() = false

    val text: Int get() = if (dark) 0xffe3ece9.toInt() else 0xff1e2a28.toInt()
    val secondary: Int get() = if (dark) 0xffa7b8b3.toInt() else 0xff5c6b68.toInt()
    val surface: Int get() = if (dark) 0xff1c2422.toInt() else Color.WHITE
    val pageBackground: Int get() = if (dark) 0xff121816.toInt() else 0xffeef3f1.toInt()

    /** Accent for switches, links and the primary button. */
    val control: Int get() = if (dark) 0xff7fb5ac.toInt() else 0xff2e6e64.toInt()
    val onControl: Int get() = if (dark) 0xff10201c.toInt() else Color.WHITE
    val controlContainer: Int get() = if (dark) 0xff273a36.toInt() else 0xffdce9e5.toInt()

    val outline: Int get() = if (dark) 0xff33423e.toInt() else 0xffcfdcd8.toInt()
    val divider: Int get() = outline

    /** Status dot: running green, stopped / failed muted red, transient amber. */
    val statusRunning: Int get() = if (dark) 0xff6fbf8a.toInt() else 0xff2e7d4f.toInt()
    val statusStopped: Int get() = if (dark) 0xffd98a80.toInt() else 0xffa63d36.toInt()
    val statusTransient: Int get() = if (dark) 0xffd9b36c.toInt() else 0xff9a6b1f.toInt()
    val danger: Int get() = statusStopped
    val warningContainer: Int get() = if (dark) 0xff3a3220.toInt() else 0xfff6ecd4.toInt()
    val warningText: Int get() = if (dark) 0xffe8d9ae.toInt() else 0xff6b5410.toInt()

    val legacyNavigationBar: Int get() = 0xff141414.toInt()

    companion object {
        fun blend(background: Int, foreground: Int, amount: Float): Int = Color.rgb(
            (Color.red(background) * (1 - amount) + Color.red(foreground) * amount).toInt(),
            (Color.green(background) * (1 - amount) + Color.green(foreground) * amount).toInt(),
            (Color.blue(background) * (1 - amount) + Color.blue(foreground) * amount).toInt(),
        )

        fun contrast(first: Int, second: Int): Double {
            val a = Color.luminance(first) + .05
            val b = Color.luminance(second) + .05
            return maxOf(a, b) / minOf(a, b)
        }
    }
}
