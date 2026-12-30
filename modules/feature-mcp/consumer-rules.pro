# Built-in MCP Server (modules/feature-mcp), from the plugin's
# proguard-rules.pro. Manifest components are kept by the manifest rules;
# these keep the Binder entry points explicit for the obfuscated build.
-keep class io.github.supermonster003.autojs6.plugin.mcp.server.McpServerPluginService { *; }
-keep class io.github.supermonster003.autojs6.plugin.mcp.server.McpServerService { *; }
-keep class io.github.supermonster003.autojs6.plugin.mcp.server.ui.PairingConfirmActivity { *; }
-keep class io.github.supermonster003.autojs6.plugin.mcp.server.ui.PairingDecisionReceiver { *; }
-keep class io.github.supermonster003.autojs6.plugin.mcp.server.ui.McpServerSettingsActivity { *; }

-keep class org.autojs.plugin.common.api.** { *; }
-keep class org.autojs.plugin.mcp.server.api.** { *; }
-keep class org.autojs.plugin.host.capability.api.** { *; }

# Ktor reports JVM start-up time through java.lang.management when it exists;
# Android has no such API and the call sites are guarded.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
-dontwarn kotlinx.parcelize.Parcelize
