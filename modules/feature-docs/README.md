# feature-docs: built-in Offline Documentation

The static HTML content of the official `AutoJs6-Plugin-Offline-Docs`
plugin (MPL-2.0, see `LICENSE` in this module), packaged into the host
instead of a separate plugin APK. The external plugin cannot serve a
re-signed host: its service requires the signature-level
`org.autojs.permission.PLUGIN` and the host only trusts a same-signer
content provider, so the official APK never loads in this fork.

- Only the app flavor packages this module (`appImplementation`);
  packaged inrt apps carry no documentation, as before.
- The host prefers an eligible external plugin when one is installed and
  falls back to this built-in content
  (`OfflineDocsPluginHost.loadBuiltIn` in the app source set).
- Documentation content is not vendored in git. `build.gradle.kts`
  fetches the pinned plugin release (v6.8.42) from the fork
  `Z999-999-999/AutoJs6-Plugin-Offline-Docs` at build time into the
  Gradle user home, SHA256-verifies it, unpacks `assets/docs` +
  `assets/licenses/docs`, merges this fork's own OCR/YOLO/HID/IME pages
  from `src/main/assets-src/ocr-yolo-hid/`, links them from the official
  index navigation, and regenerates `offline-docs-inventory-v1.txt` in
  the plugin contract format.
- Fork pages are generated from `docs/ocr-yolo-hid/*.md`; after editing
  the markdown, re-run `python3 tools/docs/generate_builtin_docs.py`.
- To update the official content: bump `docsVersion` / `docsApkName` /
  `docsSha256` in `build.gradle.kts` to a newer fork release.
- `-Pautojs.docs.fetch=false` builds an explicit offline stub
  (placeholder page only); the default CI/release path requires the
  fetch and fails instead of silently shipping without documentation.

zh-CN: 内置离线文档模块. 官方 Offline Documentation 插件的静态内容
打进本体 (app 风味专属, 打包 inrt 不带), 外置插件优先、内置兜底.
内容不入仓, 构建时拉取钉住的 fork Release 并校验 SHA256, 合并本
fork 的 OCR/YOLO/HID/IME 页面 (由 docs/ocr-yolo-hid/*.md 生成) 后
重生成 inventory. 更新官方内容时改 build.gradle.kts 的钉住版本.
