# feature-mcp — built-in MCP Server

The MCP Server (drawer switch “MCP Server”, HTTP endpoint on port 9637 by
default, path `/mcp`) built into the host app.

## Why built in

Upstream AutoJs6 ships the MCP Server as a separate plugin APK
(`AutoJs6-Plugin-MCP-Server`, package
`io.github.supermonster003.autojs6.plugin.mcp.server`). That plugin cannot
serve this fork:

- its service requires the signature-level permission
  `org.autojs.permission.PLUGIN`, which Android only grants to apps signed
  with the same certificate as the host that defines it;
- the plugin itself only accepts a same-signer AutoJs6 host
  (`HostCallerVerifier`).

This fork is re-signed, so the official plugin APK can never bind — the
drawer item stayed at “未安装插件” and installing the plugin would not
have fixed it. The server is therefore vendored here as an in-process
library module, declared in the host manifest with the same `:mcp_server`
process, and bound explicitly by component when no same-signer external
plugin is installed. A same-signer external plugin, when present, still
wins (the inspector only falls back to the built-in copy when the plugin is
absent or signed by another certificate).

## Source and license

Vendored from `AutoJs6-Plugin-MCP-Server` **v1.4.0** (source snapshot
`1cee182`), MPL-2.0 — see `LICENSE` in this module. Dependencies keep the
plugin's exact versions: Ktor 3.5.1 (BOM + server-cio + server-sse),
MCP Kotlin SDK server 0.15.0, ZXing core 3.5.4; coroutines 1.9.0 and
core-ktx follow the host. The host contracts
(`common-plugin-api` / `host-capability-api` / `mcp-server-api`) are
project dependencies instead of the plugin's locked AARs.

## What was taken, what was changed

Taken: all of `app/src/main/java` except the Compose UI, the settings /
pairing / release-history pages, prompts (`assets/prompts/{en,zh}`), the
English + Simplified Chinese changelogs, all string locales, the raw
plugin instruction (all locales) and the six drawables the code references.

Changed for the built-in form:

- **No Compose.** `ui/compose/*` is dropped; `ReleaseHistoryActivity` is
  rewritten with plain Views on `SettingsPageActivity` (one collapsible
  card per version). This also drops the Compose native libraries.
- **UI redesign** (low-saturation teal Material 3 tool style, same design
  language as the host cloud-control / settings / HID pages): fixed teal
  palette in `PageColors` (night mode + language still follow AutoJs6),
  status card first with a red / green / amber status dot and the endpoint
  always visible, settings categories as collapsible cards (collapsed by
  default), and a persistent bottom action bar — 保存并应用 / 复制配置 /
  停止 — reachable at phone width without scrolling. The pairing
  confirmation is a card dialog in the same style with a live expiry
  countdown. Settings still auto-save on every toggle; “保存并应用”
  re-applies them to the listener process.
- **Resource names** are prefixed `mcp_` (strings, drawables, raw, theme)
  so nothing collides with host resources; `app_name` became
  `mcp_app_name`. Launcher icons / mipmaps, `keep*.xml`, and the
  application-level XML (`network_security_config`, `locales_config`,
  `data_extraction_rules`) are dropped — the host's own apply. Note the
  host network security config permits cleartext (scripts choose their own
  endpoints); the listener socket itself was never governed by it.
- **Manifest**: same components and `:mcp_server` process as the plugin,
  minus `WakeActivity` (nothing to wake — the host is the package) and
  `McpServerPluginInfoService` (plugin-center INFO discovery for an
  installed package; `getInfo()` on the main service covers the built-in
  path). Application meta-data (`WAKE_ACTIVITY`, `SETTINGS_ACTION`,
  `SETTINGS_TRANSFER`, author) is not declared, so the host package does
  not identify itself as a plugin.
- **Settings transfer provider** keeps a private authority
  (`${applicationId}.mcp.settings`), not the plugin contract suffix
  (`.autojs6.settings`): the host's plugin settings export enumerates
  installed plugin packages and will not see the built-in server, so MCP
  settings are **not** included in a host settings export yet. Wiring that
  up is a host-side follow-up; the provider code is unchanged and ready.
- **`HostCallerVerifier`** gains an explicit built-in path: when the
  server runs in the host package, caller and plugin share uid and signer
  by construction; the uid and host-version (≥ 5298) checks still apply.
- **Version reporting** is hard-coded to the vendored release
  (`1.4.0 (built-in)`, versionCode 279 = the plugin's `VERSION_BUILD`)
  instead of reading the host package's version.
- The settings page hides “Open general settings” when built in (there is
  no separate plugin page), and the night-mode sync no longer writes the
  host package's recorded night mode.
- Data (config, token, paired clients, tool permissions) now lives in the
  host app's private storage under the same file names (`mcp_server/`
  directory, `mcp_server_token` keystore alias); a previously installed
  external plugin's data is not migrated.

## Packaging

Only the `app` flavor packages this module (`appImplementation` in
`app/build.gradle.kts`). Packaged `inrt` apps carry no MCP server, as
upstream intends, so the OCR/YOLO/HID tick templates are unchanged. The
MCP server is a host development tool, not a script feature, so it is
always built into the host rather than tick-selectable. Expect roughly
the plugin APK's 2.7 MB minus Compose, plus Ktor / MCP SDK / ZXing dex.
