# feature-debug — built-in 3-Probe Debugger

The debug service (drawer switch “调试服务”, DAP listener on port 8347 and
Node.js Inspector relay on 8348) built into the host app.

## Why built in

Upstream AutoJs6 ships the debugger as a separate plugin APK
(`AutoJs6-Plugin-Three-Probe-Debugger`, package
`io.github.supermonster003.autojs6.plugin.three.probe.debugger`). That
plugin cannot serve this fork:

- its service requires the signature-level permission
  `org.autojs.permission.PLUGIN`, which Android only grants to apps signed
  with the same certificate as the host that defines it;
- the plugin itself only accepts a same-signer AutoJs6 host
  (`HostCallerVerifier`).

This fork is re-signed, so the official plugin APK can never bind — the
drawer item stayed at “未安装插件” and installing the plugin would not
have fixed it. The DAP core is therefore extracted here as an in-process
library module, declared in the host manifest with the same
`:debug_adapter` process, and bound explicitly by component when no
same-signer external plugin is installed.

## What was taken, what was left out

Taken from the plugin (MPL-2.0, see `LICENSE`): `dap/`, `server/`,
`service/ThreeProbeDebuggerService`, `service/ListenerForegroundService`,
`service/PluginRuntimeInfo`, `ui/notify/PauseNotifications`,
`ui/pairing/PairingPrompts`, the contract constants, and the strings and
icons those files reference (English + Chinese).

Left out: the plugin's Compose standalone UI (home/settings/paired
screens, QR code, update check). `ui/pairing/PairingActivity` is rewritten
with plain Views, keeping the same intent contract and answer flow.
Notification taps open the host app instead of the plugin home screen.
There is no separate plugin settings page; listener settings keep their
saved defaults (loopback bind, pairing token flow unchanged).

## Packaging

Only the `app` flavor packages this module (`appImplementation` in
`app/build.gradle.kts`). Packaged `inrt` apps carry no debug adapter, as
upstream intends, so the OCR/YOLO/HID tick templates are unchanged. The
debugger is a host development tool, not a script feature, so it is
always built into the host rather than tick-selectable.
