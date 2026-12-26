# 官方接口文档覆盖核查（OFFICIAL-API-COVERAGE）

> 核查日期：2026-12-23。官方文档备份：[Z999-999-999/AutoJs6-Documentation](https://github.com/Z999-999-999/AutoJs6-Documentation) `api/`（提交 `8845419e3890abcbd122c71a1eab115b5788da9d`）；实现基线：本仓库分支 `feature/ocr-yolo-hid` 提交 `a8b391326203bdda023bac15a4a8793dfacb6dd2`。
> 对照口径：脚本全局模块注册表 `ScriptModuleLayer.ORDER`（`app/src/main/java/org/autojs/autojs/runtime/api/modules/ScriptModuleLayer.kt`，共 113 项、顶层 89 项）与 `@ScriptModule` 注册注解；插件后端与打包占位另以 `docs/api-coverage/PLUGIN-APIS.md`、`ScriptModulePlaceholders.TABLE` 为据。成员级（函数/参数）覆盖不在本页重复，见 `docs/api-coverage/MATRIX.md`（4352 行运行时矩阵）。
> 本页只做索引与一致性标注：实现不存在的接口不虚构，明确标注「无宿主注册 / 需插件 / 占位」。

## 汇总

官方 `api/` 共 214 项：`.md` 文档 209 页，另有 `.gitignore`、`404.html`、`index.html`、`images/`、`static/` 5 项站点文件（非接口文档，不计入下表）。

| 类别 | 页数 | 说明 |
|---|---:|---|
| 指南/站点页 | 29 | |
| 宿主 Java 对象页 | 3 | |
| 类型/对象页 | 91 | |
| 主模块页 | 76 | |
| 插件/运行时自有页 | 8 | |
| 全局成员页 | 2 | |
| **合计** | **209** | |

一致性结论（按页计）：

- ✅ 主模块页中宿主已注册（含插件后端/占位，见下）：76 页全部有对应注册，无「官方有主模块文档但宿主完全缺失」的模块。
- 🔌 其中能力由插件提供或打包应用占位的：24 页（alarms/audio/files/plugins 为部分子模块，见差异清单 §3.2）。
- 🔌 官方有文档但无宿主同名注册、需插件自有入口的：8 页（语言运行时、3-Probe Debugger、3-Slate Studio、Compose 设计器）。
- 实现新增、官方无文档的顶层模块：5 个（`yolov8Api` / `hidEvent` / `bleEvent` / `features` / `ime`），另 `ocr.newOcr()` 为官方 `ocr` 模块上的新增成员。文档见 [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) 与 [IME.md](IME.md)，类型声明见 `types/autojs6-extensions.d.ts`。

## 1. 官方文档全索引（209 页）

链接指向官方文档备份仓库对应 `api/*.md` 文件（固定提交，避免上游漂移）。

| 官方文档页 | 官方标题（sidebar） | 类别 | 对应注册/入口 | 一致性标注 |
|---|---|---|---|---|
| [404.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/404.md) | — | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [activity.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/activity.md) | Activity - 活动 | 宿主 Java 对象页 | `全局 Java 对象` | ✅ 宿主对象（非模块注册） |
| [agentEventType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/agentEventType.md) | AgentEvent | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [agentResultType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/agentResultType.md) | AgentResult | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [agentRunOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/agentRunOptionsType.md) | AgentRunOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [agentRunType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/agentRunType.md) | AgentRun | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [agentScriptEntryType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/agentScriptEntryType.md) | AgentScriptEntry | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [ai.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ai.md) | AI - 人工智能 | 主模块页 | `ai` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md) | Alarms - 闹钟 | 主模块页 | `alarms` | ✅ 已实现；部分子模块/成员插件化或打包占位（见差异清单） |
| [androidBundleType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/androidBundleType.md) | AndroidBundle | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [androidRectType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/androidRectType.md) | AndroidRect | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [apiLevel.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/apiLevel.md) | Android API Level - 安卓 API 级别 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [app.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/app.md) | App - 通用应用 | 主模块页 | `app` | ✅ 已实现（宿主注册） |
| [appType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/appType.md) | App - 应用枚举类 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [arrayx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/arrayx.md) | Arrayx - Array 扩展 | 主模块页 | `Arrayx` | ✅ 已实现（宿主注册） |
| [asyncAwait.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/asyncAwait.md) | Async/Await - async/await 与 continuation | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [audio.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/audio.md) | Audio - 音频 | 主模块页 | `audio` | ✅ 已实现；部分子模块/成员插件化或打包占位（见差异清单） |
| [autojs.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/autojs.md) | AutoJs6 - 本体应用 | 主模块页 | `autojs` | ✅ 已实现（宿主注册） |
| [autojs4Runtime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/autojs4Runtime.md) | AutoJs4 Runtime - AutoJs4 运行时 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [automator.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/automator.md) | Automator - 自动化 | 主模块页 | `automator` | ✅ 已实现（宿主注册） |
| [barcode.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/barcode.md) | Barcode - 条码 | 主模块页 | `barcode` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [base64.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/base64.md) | Base64 | 主模块页 | `base64` | ✅ 已实现（宿主注册） |
| [bundledLibraries.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/bundledLibraries.md) | Bundled Libraries - 脚本库 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [camera.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/camera.md) | Camera - 相机 | 主模块页 | `camera` | 🔌 已注册，能力由插件提供；打包应用中为占位（PACKAGED_APP_UNAVAILABLE） |
| [canvas.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/canvas.md) | Canvas - 画布 | 主模块页 | `Canvas` | ✅ 已实现（宿主注册） |
| [changelog.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/changelog.md) | Changelog - 文档更新日志 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [classSyntax.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/classSyntax.md) | Class Syntax - 类语法 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [color.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/color.md) | Color - 颜色 | 主模块页 | `colors / Color` | ✅ 已实现（宿主注册） |
| [colorTable.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/colorTable.md) | Color Table - 颜色列表 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [colorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/colorType.md) | Color - 颜色类 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [companionPack.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/companionPack.md) | Companion Pack - 伴生包 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [compose.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/compose.md) | 3-Block Compose | 主模块页 | `compose` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [composeComponents.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeComponents.md) | Compose 组件目录 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeDesigner.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeDesigner.md) | 3-Block Compose Designer - 设计器 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [composeFloatyWindowType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeFloatyWindowType.md) | ComposeFloatyWindow - Compose 悬浮窗 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeModifierType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeModifierType.md) | ComposeModifier - Compose 修饰链 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeNodeType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeNodeType.md) | ComposeNode - Compose 节点 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeSessionType.md) | ComposeSession - Compose 会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeStateType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeStateType.md) | ComposeState - Compose 状态 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [composeThemeType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/composeThemeType.md) | ComposeTheme - Compose 主题 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [console.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/console.md) | Console - 控制台 | 主模块页 | `console` | ✅ 已实现（宿主注册） |
| [consoleBuildOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/consoleBuildOptionsType.md) | ConsoleBuildOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [context.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/context.md) | Context - 上下文 | 宿主 Java 对象页 | `全局 Java 对象` | ✅ 宿主对象（非模块注册） |
| [continuation.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/continuation.md) | Continuation - 续体 | 主模块页 | `continuation` | ✅ 已实现（宿主注册） |
| [coverpage.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/coverpage.md) | — | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [crypto.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/crypto.md) | Crypto - 密文 | 主模块页 | `crypto` | ✅ 已实现（宿主注册） |
| [cryptoCipherOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cryptoCipherOptionsType.md) | CryptoCipherOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [cryptoKeyPairType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cryptoKeyPairType.md) | CryptoKeyPair | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [cryptoKeyType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cryptoKeyType.md) | CryptoKey | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [cvt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cvt.md) | Converter - 单位转换 | 主模块页 | `cvt` | ✅ 已实现（宿主注册） |
| [dataTypes.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/dataTypes.md) | Data Types - 数据类型 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [debugScripts.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/debugScripts.md) | Debug Scripts - 调试脚本 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [debugging.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/debugging.md) | Debugging - 调试 | 主模块页 | `debugging` | ✅ 已实现（宿主注册） |
| [device.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/device.md) | Device - 设备 | 主模块页 | `device` | ✅ 已实现（宿主注册） |
| [dialogs.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/dialogs.md) | Dialogs - 对话框 | 主模块页 | `dialogs` | ✅ 已实现（宿主注册） |
| [documentation.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/documentation.md) | About - 关于文档 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [e4x.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/e4x.md) | E4X | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [engines.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/engines.md) | Engines - 引擎 | 主模块页 | `engines` | ✅ 已实现（宿主注册） |
| [epub.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/epub.md) | EPUB - 电子书 | 主模块页 | `epub` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [epubBookType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/epubBookType.md) | EpubBook - 电子书对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [epubLocatorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/epubLocatorType.md) | EpubLocator | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [epubReaderSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/epubReaderSessionType.md) | EpubReaderSession - 阅读器会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [eventEmitterType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/eventEmitterType.md) | EventEmitter - 事件发射器 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [events.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/events.md) | Events - 事件监听 | 主模块页 | `events` | ✅ 已实现（宿主注册） |
| [exceptions.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/exceptions.md) | Exceptions - 异常 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [files.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/files.md) | Files - 文件 | 主模块页 | `files` | ✅ 已实现；部分子模块/成员插件化或打包占位（见差异清单） |
| [floaty.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/floaty.md) | Floaty - 悬浮窗 | 主模块页 | `floaty` | ✅ 已实现（宿主注册） |
| [flow.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/flow.md) | Flow - 流程 | 主模块页 | `flow` | ✅ 已实现（宿主注册） |
| [flowErrorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/flowErrorType.md) | FlowError - 流程错误 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [flowType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/flowType.md) | Flow - 流程对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [fmt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/fmt.md) | Formatter - 格式化 | 主模块页 | `fmt` | ✅ 已实现（宿主注册） |
| [gallery.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/gallery.md) | Gallery - 相册 | 主模块页 | `gallery` | 🔌 已注册，能力由插件提供；打包应用中为占位（PACKAGED_APP_UNAVAILABLE） |
| [galleryViewSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/galleryViewSessionType.md) | GalleryViewSession - 查看器会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [global.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/global.md) | Global - 全局对象 | 主模块页 | `global` | ✅ 已实现（宿主注册） |
| [glossaries.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/glossaries.md) | Glossaries - 术语 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [http.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/http.md) | HTTP | 主模块页 | `http` | ✅ 已实现（宿主注册） |
| [httpHeaderGlossary.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpHeaderGlossary.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpRequestBuilderOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpRequestBuilderOptionsType.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpRequestHeadersType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpRequestHeadersType.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpRequestMethodsGlossary.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpRequestMethodsGlossary.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpResponseBodyType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpResponseBodyType.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpResponseHeadersType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpResponseHeadersType.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [httpResponseType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/httpResponseType.md) | — | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [i18n.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/i18n.md) | Internationalization - 国际化 | 全局成员页 | `global.i18n（getter）` | ✅ 已实现（全局 getter，无 ORDER 条目） |
| [image.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/image.md) | Images - 图像 | 主模块页 | `images` | ✅ 已实现（宿主注册） |
| [imageWrapperType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imageWrapperType.md) | ImageWrapper - 包装图像类 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imgui.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imgui.md) | ImGui | 主模块页 | `imgui` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [imguiComponentType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiComponentType.md) | ImguiComponent - ImGui 高层组件 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiDataTableType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiDataTableType.md) | ImguiDataTable - ImGui 数据表格 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiDialogPromiseType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiDialogPromiseType.md) | ImguiDialogPromise - ImGui 对话框 Promise | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiDialogType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiDialogType.md) | ImguiDialog - ImGui 对话框 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiDrawListType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiDrawListType.md) | ImguiDrawList - ImGui 绘制列表 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiFloatingButtonType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiFloatingButtonType.md) | ImguiFloatingButton - ImGui 悬浮按钮 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiLogWindowType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiLogWindowType.md) | ImguiLogWindow - ImGui 日志窗口 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiMultiSelectIOType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiMultiSelectIOType.md) | ImguiMultiSelectIO - ImGui 多选结果 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiSelectionStorageType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiSelectionStorageType.md) | ImguiSelectionStorage - ImGui 选择存储 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiSessionType.md) | ImguiSession - ImGui 会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiStatsOverlayType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiStatsOverlayType.md) | ImguiStatsOverlay - ImGui 帧率覆盖层 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiTextureType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiTextureType.md) | ImguiTexture - ImGui 纹理 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [imguiToastType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imguiToastType.md) | ImguiToast - ImGui 短消息 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [injectableWebClientType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/injectableWebClientType.md) | InjectableWebClient | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [injectableWebViewType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/injectableWebViewType.md) | InjectableWebView | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [installer.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/installer.md) | Installer - 安装器 | 主模块页 | `installer` | 🔌 已注册，能力由插件提供；打包应用中为占位（PACKAGED_APP_UNAVAILABLE） |
| [intentType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/intentType.md) | Intent - 意图 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [javaRuntime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/javaRuntime.md) | Java Runtime - Java 运行时 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [jsox.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/jsox.md) | Jsox - JavaScript 对象扩展 | 主模块页 | `jsox` | ✅ 已实现（宿主注册） |
| [keys.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/keys.md) | Keys - 按键 | 主模块页 | `keys` | ✅ 已实现（宿主注册） |
| [kotlinRuntime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/kotlinRuntime.md) | Kotlin Runtime - Kotlin 运行时 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [luaRuntime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/luaRuntime.md) | Lua Runtime - Lua 运行时 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [mail.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mail.md) | Mail - 邮件 | 主模块页 | `mail` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [mailAccountOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mailAccountOptionsType.md) | MailAccountOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [mailClientType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mailClientType.md) | MailClient - 邮件客户端 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [mailMessageType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mailMessageType.md) | MailMessage - 邮件消息 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [mailSearchQueryType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mailSearchQueryType.md) | MailSearchQuery | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [manual.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/manual.md) | — | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [mathx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mathx.md) | Mathx - Math 扩展 | 主模块页 | `Mathx` | ✅ 已实现（宿主注册） |
| [media.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/media.md) | Media - 多媒体 | 主模块页 | `media` | ✅ 已实现（宿主注册） |
| [mediainfo.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mediainfo.md) | MediaInfo - 媒体信息 | 主模块页 | `mediainfo` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [memory.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/memory.md) | Memory - 内存 | 主模块页 | `memory` | ✅ 已实现（宿主注册） |
| [mime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mime.md) | MIME - 媒体类型 | 主模块页 | `mime` | ✅ 已实现（宿主注册） |
| [mimeTypeGlossary.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mimeTypeGlossary.md) | MimeType - MIME 类型 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [modules.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/modules.md) | Module - 模块 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [nanoid.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/nanoid.md) | Nano ID - 随机 ID | 主模块页 | `nanoid` | ✅ 已实现（宿主注册） |
| [notice.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/notice.md) | Notice - 消息通知 | 主模块页 | `notice` | ✅ 已实现（宿主注册） |
| [noticeBuilderType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/noticeBuilderType.md) | NoticeBuilder | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [noticeChannelOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/noticeChannelOptionsType.md) | NoticeChannelOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [noticeOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/noticeOptionsType.md) | NoticeOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [noticePresetConfigurationType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/noticePresetConfigurationType.md) | NoticePresetConfiguration | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [notificationChannelGlossary.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/notificationChannelGlossary.md) | NotificationChannel - 通知渠道 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [numberx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/numberx.md) | Numberx - Number 扩展 | 主模块页 | `Numberx` | ✅ 已实现（宿主注册） |
| [ocr.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ocr.md) | OCR - 光学字符识别 | 主模块页 | `ocr（+ ocr.mlkit/paddle/rapid）` | ✅ 已实现；官方引擎子模块为插件后端，fork 新增 ocr.newOcr() 内置 PP-OCRv6（勾选 OCR） |
| [ocrOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ocrOptionsType.md) | OcrOptions | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [okhttp3HttpUrlType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/okhttp3HttpUrlType.md) | Okhttp3HttpUrl | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [okhttp3RequestType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/okhttp3RequestType.md) | Okhttp3Request | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [omniTypes.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/omniTypes.md) | Omnipotent Types - 全能类型 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [openCCConversionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/openCCConversionType.md) | OpenCCConversion | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [opencc.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/opencc.md) | OpenCC - 中文转换 | 主模块页 | `opencc` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [opencvPointType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/opencvPointType.md) | OpenCVPoint | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [opencvRectType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/opencvRectType.md) | OpenCVRect | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [opencvSizeType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/opencvSizeType.md) | OpenCVSize | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [overview.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/overview.md) | Overview - 综述 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [pangu.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pangu.md) | Pangu - 文本间距 | 全局成员页 | `global.pangu（getter）` | ✅ 已实现（全局 getter，无 ORDER 条目） |
| [pdf.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pdf.md) | PDF - PDF 文档 | 主模块页 | `pdf` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [pdfDocumentType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pdfDocumentType.md) | PdfDocument - PDF 文档对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [pdfViewSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pdfViewSessionType.md) | PdfViewSession - PDF 查看器会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [pinyin.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pinyin.md) | Pinyin - 拼音 | 主模块页 | `pinyin` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [pinyin4j.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pinyin4j.md) | Pinyin4j | 主模块页 | `pinyin4j` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [plugins.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/plugins.md) | Plugins - 插件 | 主模块页 | `plugins` | ✅ 已实现；部分子模块/成员插件化或打包占位（见差异清单） |
| [polyfill.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/polyfill.md) | Polyfill - 代码填泥 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [powerManager.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/powerManager.md) | PowerManager - 电源管理 | 主模块页 | `powerManager` | ✅ 已实现（宿主注册） |
| [progress.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/progress.md) | Progress - 文档部署进度 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [projectConfig.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/projectConfig.md) | Project Config - 项目配置 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [pythonRuntime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pythonRuntime.md) | Python Runtime - Python 运行时 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [qa.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/qa.md) | Q & A - 疑难解答 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [qrcode.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/qrcode.md) | QR Code - 二维码 | 主模块页 | `qrcode` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [recorder.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/recorder.md) | Recorder - 记录器 | 主模块页 | `recorder` | ✅ 已实现（宿主注册） |
| [runtime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/runtime.md) | Runtime - 运行时 | 宿主 Java 对象页 | `全局 Java 对象` | ✅ 宿主对象（非模块注册） |
| [runtimeApis.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/runtimeApis.md) | Runtime APIs - 运行时 API | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [s13n.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/s13n.md) | Standardization - 标准化 | 主模块页 | `s13n` | ✅ 已实现（宿主注册） |
| [scriptingJava.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/scriptingJava.md) | Scripting Java - 脚本化 Java | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [sensors.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sensors.md) | Sensors - 传感器 | 主模块页 | `sensors` | ✅ 已实现（宿主注册） |
| [settings.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/settings.md) | Settings - 应用设置 | 主模块页 | `settings` | ✅ 已实现（宿主注册） |
| [shell.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/shell.md) | Shell | 主模块页 | `shell` | ✅ 已实现（宿主注册） |
| [shellProcessType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/shellProcessType.md) | ShellProcess - Shell 进程 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [shizuku.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/shizuku.md) | Shizuku | 主模块页 | `shizuku` | ✅ 已实现（宿主注册） |
| [sidebar.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sidebar.md) | — | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [speech.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speech.md) | Speech - 语音 | 主模块页 | `speech` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [speechModelInfoType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speechModelInfoType.md) | SpeechModelInfo | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [speechRecognitionResultType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speechRecognitionResultType.md) | SpeechRecognitionResult | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [speechSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speechSessionType.md) | SpeechSession - 听写会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [speechWakeSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speechWakeSessionType.md) | SpeechWakeSession - 唤醒会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [sqlite.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sqlite.md) | SQLite - 数据库 | 主模块页 | `sqlite` | ✅ 已实现（宿主注册） |
| [storageType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/storageType.md) | Storage - 存储类 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [storages.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/storages.md) | Storages - 存储 | 主模块页 | `storages` | ✅ 已实现（宿主注册） |
| [suspicious.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/suspicious.md) | Suspicious - 存疑内容 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [sysprops.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sysprops.md) | Sysprops - 系统属性 | 主模块页 | `sysprops` | ✅ 已实现（宿主注册） |
| [tasks.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/tasks.md) | Tasks - 任务 | 主模块页 | `tasks` | ✅ 已实现（宿主注册） |
| [terminal.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/terminal.md) | Terminal - 终端 | 主模块页 | `terminal` | 🔌 已注册，能力由插件提供；打包应用中为占位（PACKAGED_APP_UNAVAILABLE） |
| [terminalErrorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/terminalErrorType.md) | TerminalError - 终端错误 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [terminalOpenOptionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/terminalOpenOptionsType.md) | TerminalOpenOptions - 终端选项 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [terminalSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/terminalSessionType.md) | TerminalSession - 终端会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [threads.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/threads.md) | Threads - 线程 | 主模块页 | `threads` | ✅ 已实现（宿主注册） |
| [threeProbeDebugger.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/threeProbeDebugger.md) | 3-Probe Debugger - 远程调试 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [threeSlateStudio.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/threeSlateStudio.md) | 3-Slate Studio - 视频与音频加工 | 插件/运行时自有页 | `—（无宿主注册）` | 🔌 需对应插件，宿主不注册同名模块 |
| [timers.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/timers.md) | Timers - 定时器 | 主模块页 | `timers` | ✅ 已实现（宿主注册） |
| [toast.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/toast.md) | Toast - 消息浮动框 | 主模块页 | `toast` | ✅ 已实现（宿主注册） |
| [toc.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/toc.md) | — | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [tts.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/tts.md) | TTS - 文本转语音 | 主模块页 | `tts` | ✅ 已实现（宿主注册） |
| [ui.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ui.md) | UI - 用户界面 | 主模块页 | `ui` | ✅ 已实现（宿主注册） |
| [uiAndroidAttributes.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiAndroidAttributes.md) | UI Android Attributes - Android XML 属性 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [uiAttributes.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiAttributes.md) | UI Attributes - UI 布局属性 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [uiObjectActionsType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiObjectActionsType.md) | UiObjectActions - 控件节点行为 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [uiObjectCollectionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiObjectCollectionType.md) | UiObjectCollection - 控件集合 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [uiObjectType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiObjectType.md) | UiObject - 控件节点 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [uiSelectorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiSelectorType.md) | UiSelector - 选择器 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [upgradeTo68.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/upgradeTo68.md) | Upgrade to 6.8 - 从 6.7 升级到 6.8 | 指南/站点页 | `—` | 📄 非模块页，无独立注册 |
| [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md) | Util - 工具 | 主模块页 | `util` | ✅ 已实现（宿主注册） |
| [versionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/versionType.md) | Version - 版本工具类 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [video.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/video.md) | Video - 视频 | 主模块页 | `video` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [web.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/web.md) | Web - 万维网 | 主模块页 | `web` | ✅ 已实现（宿主注册） |
| [webSocketType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/webSocketType.md) | WebSocket | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [workManager.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/workManager.md) | WorkManager - 计划任务兼容接口 | 主模块页 | `workManager` | ✅ 已实现（宿主注册） |
| [xlsx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsx.md) | Xlsx - 表格 | 主模块页 | `xlsx` | 🔌 已注册，能力（部分）由插件提供，未装插件时不可用/降级 |
| [xlsxSheetType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsxSheetType.md) | Sheet - 工作表对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [xlsxViewSessionType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsxViewSessionType.md) | SheetViewSession - 表格查看器会话 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [xlsxWorkbookType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsxWorkbookType.md) | Workbook - 工作簿对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [xlsxWriterType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsxWriterType.md) | Writer - 写出器对象 | 类型/对象页 | `类型/返回对象（随父模块）` | ✅ 类型页，无独立注册 |
| [yolo.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/yolo.md) | YOLO - 目标检测 | 主模块页 | `yolo` | 🔌 已注册，能力由插件提供；打包应用中为占位（PACKAGED_APP_UNAVAILABLE） |
| [zip.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/zip.md) | Zip - 压缩文件 | 主模块页 | `zip` | ✅ 已实现（宿主注册） |

## 2. 实现注册表对照（ORDER 113 项）

| ORDER 注册名 | 官方文档页 | 标注 |
|---|---|---|
| `global` | [global.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/global.md) | ✅ 官方有文档 |
| `legacy` | [global.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/global.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `isNullish` | [global.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/global.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `util` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md) | ✅ 官方有文档 |
| `util.java` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md)（父模块页） | 子模块，随父模块 |
| `util.version` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md)（父模块页） | 子模块，随父模块 |
| `util.versionCodes` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md)（父模块页） | 子模块，随父模块 |
| `util.inspect` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md)（父模块页） | 子模块，随父模块 |
| `util.morseCode` | [util.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/util.md)（父模块页） | 子模块，随父模块 |
| `species` | [global.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/global.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `app` | [app.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/app.md) | ✅ 官方有文档 |
| `autojs` | [autojs.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/autojs.md) | ✅ 官方有文档 |
| `autojs.version` | [autojs.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/autojs.md)（父模块页） | 子模块，随父模块 |
| `shell` | [shell.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/shell.md) | ✅ 官方有文档 |
| `timers` | [timers.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/timers.md) | ✅ 官方有文档 |
| `auto` | [automator.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/automator.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `automator` | [automator.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/automator.md) | ✅ 官方有文档 |
| `flow` | [flow.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/flow.md) | ✅ 官方有文档 |
| `selector` | [uiSelectorType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/uiSelectorType.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `events` | [events.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/events.md) | ✅ 官方有文档 |
| `keys` | [keys.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/keys.md) | ✅ 官方有文档 |
| `Canvas` | [canvas.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/canvas.md) | ✅ 官方有文档 |
| `images` | [image.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/image.md) | ✅ 官方有文档 |
| `ocr` | — | 无官方文档页 |
| `ocr.mlkit` | — | 🔌 官方 OCR 引擎子模块，插件后端 |
| `ocr.paddle` | — | 🔌 官方 OCR 引擎子模块，插件后端 |
| `ocr.rapid` | — | 🔌 官方 OCR 引擎子模块，插件后端 |
| `barcode` | [barcode.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/barcode.md) | ✅ 官方有文档 |
| `qrcode` | [qrcode.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/qrcode.md) | ✅ 官方有文档 |
| `yolo` | [yolo.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/yolo.md) | ✅ 官方有文档 |
| `threads` | [threads.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/threads.md) | ✅ 官方有文档 |
| `ui` | [ui.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ui.md) | ✅ 官方有文档 |
| `colors` | [color.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/color.md) | ✅ 官方有文档 |
| `colors.theme` | [color.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/color.md)（父模块页） | 子模块，随父模块 |
| `Color` | [color.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/color.md) | ✅ 官方有文档 |
| `tasks` | [tasks.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/tasks.md) | ✅ 官方有文档 |
| `workManager` | [workManager.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/workManager.md) | ✅ 官方有文档 |
| `dialogs` | [dialogs.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/dialogs.md) | ✅ 官方有文档 |
| `continuation` | [continuation.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/continuation.md) | ✅ 官方有文档 |
| `ai` | [ai.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/ai.md) | ✅ 官方有文档 |
| `tts` | [tts.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/tts.md) | ✅ 官方有文档 |
| `http` | [http.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/http.md) | ✅ 官方有文档 |
| `web` | [web.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/web.md) | ✅ 官方有文档 |
| `WebSocket` | [webSocketType.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/webSocketType.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `s13n` | [s13n.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/s13n.md) | ✅ 官方有文档 |
| `cvt` | [cvt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cvt.md) | ✅ 官方有文档 |
| `cvt.bytes` | [cvt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/cvt.md)（父模块页） | 子模块，随父模块 |
| `fmt` | [fmt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/fmt.md) | ✅ 官方有文档 |
| `fmt.bytes` | [fmt.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/fmt.md)（父模块页） | 子模块，随父模块 |
| `console` | [console.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/console.md) | ✅ 官方有文档 |
| `plugins` | [plugins.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/plugins.md) | ✅ 官方有文档 |
| `plugins.tools` | [plugins.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/plugins.md)（父模块页） | 🔌 插件工具入口；打包应用占位 |
| `Arrayx` | [arrayx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/arrayx.md) | ✅ 官方有文档 |
| `Numberx` | [numberx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/numberx.md) | ✅ 官方有文档 |
| `Mathx` | [mathx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mathx.md) | ✅ 官方有文档 |
| `jsox` | [jsox.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/jsox.md) | ✅ 官方有文档 |
| `files` | [files.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/files.md) | ✅ 官方有文档 |
| `files.batchRename` | [files.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/files.md)（父模块页） | 🔌 Batch Rename 插件后端 |
| `crypto` | [crypto.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/crypto.md) | ✅ 官方有文档 |
| `RootAutomator` | [automator.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/automator.md) | ✅ 官方有文档（合并/异名页，见 §3.3） |
| `engines` | [engines.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/engines.md) | ✅ 官方有文档 |
| `floaty` | [floaty.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/floaty.md) | ✅ 官方有文档 |
| `storages` | [storages.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/storages.md) | ✅ 官方有文档 |
| `device` | [device.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/device.md) | ✅ 官方有文档 |
| `powerManager` | [powerManager.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/powerManager.md) | ✅ 官方有文档 |
| `settings` | [settings.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/settings.md) | ✅ 官方有文档 |
| `recorder` | [recorder.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/recorder.md) | ✅ 官方有文档 |
| `toast` | [toast.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/toast.md) | ✅ 官方有文档 |
| `media` | [media.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/media.md) | ✅ 官方有文档 |
| `sensors` | [sensors.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sensors.md) | ✅ 官方有文档 |
| `base64` | [base64.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/base64.md) | ✅ 官方有文档 |
| `notice` | [notice.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/notice.md) | ✅ 官方有文档 |
| `notice.channel` | [notice.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/notice.md)（父模块页） | 子模块，随父模块 |
| `shizuku` | [shizuku.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/shizuku.md) | ✅ 官方有文档 |
| `opencc` | [opencc.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/opencc.md) | ✅ 官方有文档 |
| `mime` | [mime.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mime.md) | ✅ 官方有文档 |
| `sysprops` | [sysprops.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sysprops.md) | ✅ 官方有文档 |
| `sqlite` | [sqlite.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/sqlite.md) | ✅ 官方有文档 |
| `zip` | [zip.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/zip.md) | ✅ 官方有文档 |
| `nanoid` | [nanoid.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/nanoid.md) | ✅ 官方有文档 |
| `pinyin` | [pinyin.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pinyin.md) | ✅ 官方有文档 |
| `pinyin4j` | [pinyin4j.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pinyin4j.md) | ✅ 官方有文档 |
| `mediainfo` | [mediainfo.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mediainfo.md) | ✅ 官方有文档 |
| `mail` | [mail.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/mail.md) | ✅ 官方有文档 |
| `installer` | [installer.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/installer.md) | ✅ 官方有文档 |
| `epub` | [epub.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/epub.md) | ✅ 官方有文档 |
| `gallery` | [gallery.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/gallery.md) | ✅ 官方有文档 |
| `terminal` | [terminal.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/terminal.md) | ✅ 官方有文档 |
| `speech` | [speech.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speech.md) | ✅ 官方有文档 |
| `speech.models` | [speech.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speech.md)（父模块页） | 子模块，随父模块 |
| `speech.speaker` | [speech.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speech.md)（父模块页） | 子模块，随父模块 |
| `speech.resident` | [speech.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/speech.md)（父模块页） | 子模块，随父模块 |
| `compose` | [compose.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/compose.md) | ✅ 官方有文档 |
| `memory` | [memory.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/memory.md) | ✅ 官方有文档 |
| `imgui` | [imgui.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/imgui.md) | ✅ 官方有文档 |
| `alarms` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md) | ✅ 官方有文档 |
| `alarms.ringtones` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md)（父模块页） | 打包应用占位（alarms.system 除外） |
| `alarms.system` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md)（父模块页） | 子模块，随父模块 |
| `alarms.timers` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md)（父模块页） | 打包应用占位（alarms.system 除外） |
| `alarms.stopwatch` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md)（父模块页） | 打包应用占位（alarms.system 除外） |
| `alarms.holidays` | [alarms.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/alarms.md)（父模块页） | 打包应用占位（alarms.system 除外） |
| `camera` | [camera.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/camera.md) | ✅ 官方有文档 |
| `video` | [video.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/video.md) | ✅ 官方有文档 |
| `video.subtitles` | [video.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/video.md)（父模块页） | 打包应用占位 |
| `audio` | [audio.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/audio.md) | ✅ 官方有文档 |
| `pdf` | [pdf.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/pdf.md) | ✅ 官方有文档 |
| `xlsx` | [xlsx.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/xlsx.md) | ✅ 官方有文档 |
| `debugging` | [debugging.md](https://github.com/Z999-999-999/AutoJs6-Documentation/blob/8845419e3890abcbd122c71a1eab115b5788da9d/api/debugging.md) | ✅ 官方有文档 |
| `yolov8Api` | — | 🆕 fork 新增，官方无文档；见 SCRIPT-API-SPEC.md / IME.md |
| `hidEvent` | — | 🆕 fork 新增，官方无文档；见 SCRIPT-API-SPEC.md / IME.md |
| `bleEvent` | — | 🆕 fork 新增，官方无文档；见 SCRIPT-API-SPEC.md / IME.md |
| `features` | — | 🆕 fork 新增，官方无文档；见 SCRIPT-API-SPEC.md / IME.md |
| `ime` | — | 🆕 fork 新增，官方无文档；见 SCRIPT-API-SPEC.md / IME.md |

## 3. 差异清单

### 3.1 官方有文档、实现无同名注册（需插件或非模块）

| 文档页 | 实际情况 |
|---|---|
| autojs4Runtime / javaRuntime / kotlinRuntime / luaRuntime / pythonRuntime | 语言运行时插件自有 API，宿主不注册同名 JS 模块；入口与条目数见 `docs/api-coverage/PLUGIN-APIS.md` §2.4。未装对应运行时插件时不可用，不要按宿主模块调用。 |
| threeProbeDebugger | 3-Probe Debugger 插件页；fork 已源码内置调试服务（见 STATUS.md），但不注册同名脚本模块。 |
| threeSlateStudio | 3-Slate Studio 插件页；宿主对应的是 `video` / `audio` 模块，无 `threeSlateStudio` 注册名。 |
| composeDesigner | Compose 设计器界面页；脚本入口是 `compose` 模块，无同名注册。 |
| i18n / pangu | 不是独立模块：`global` 模块的 getter 成员（`GlobalModule.i18n` / `pangu`），脚本直接读全局名。 |
| activity / context / runtime / intentType | 宿主 Java 对象/类型页，无模块注册；经全局 Java 类与 `runtime` 对象访问。 |
| e4x / classSyntax / asyncAwait / scriptingJava / polyfill | Rhino 引擎语言特性页，非模块接口。 |

### 3.2 已注册但插件化 / 打包占位（调用前需确认插件或打包形态）

- 插件后端（宿主模块在、能力由插件提供，未装/未启用时不可用或降级）：`ai`（agent 部分）、`barcode` / `qrcode`、`camera`、`compose`、`epub`、`gallery`、`imgui`、`installer`、`mail`、`mediainfo`、`ocr.mlkit` / `ocr.paddle` / `ocr.rapid`、`opencc`、`pdf`、`pinyin` / `pinyin4j`、`speech`、`terminal`、`video`、`xlsx`、`yolo`、`files.batchRename`。依据：`docs/api-coverage/PLUGIN-APIS.md` §3.1 与各模块的插件契约（`plugin-api/*-api`）。
- 打包应用占位（`ScriptModulePlaceholders.TABLE`，仅 AutoJs6 本体可用，打包应用中状态查询返回不可用、其余调用抛 `PACKAGED_APP_UNAVAILABLE`）：`yolo`、`plugins.tools`、`installer`、`gallery`、`terminal`、`camera`、`alarms.ringtones` / `alarms.timers` / `alarms.stopwatch` / `alarms.holidays`、`video.subtitles`。`alarms.system` 不占位。
- fork 内置功能与勾选的关系：未勾选对应功能时 `ocr.newOcr()` / `yolov8Api` / `hidEvent` 等抛 `FEATURE_NOT_INCLUDED`，可用 `features.isAvailable("ocr"|"yolo"|"hid")` 预检（见 [PACKAGING.md](PACKAGING.md)）。

### 3.3 实现有、官方文档异名/合并（不是缺失）

| 注册名 | 官方文档页 | 说明 |
|---|---|---|
| `images` | image.md | 文件名用单数，标题为 Images |
| `colors` / `Color` | color.md（+ colorType.md / colorTable.md） | 颜色模块与颜色类合并一页 |
| `Canvas` / `Arrayx` / `Numberx` / `Mathx` | canvas.md / arrayx.md / numberx.md / mathx.md | 文件名全小写 |
| `auto` / `RootAutomator` | automator.md | 无障碍自动化入口合并页 |
| `selector` | uiSelectorType.md（+ uiObjectType.md 等） | 选择器以类型页形式文档化 |
| `WebSocket` | webSocketType.md | 以类型页形式文档化 |
| `legacy` / `isNullish` / `species` | global.md | 全局成员，无独立页 |
| `powerManager` / `workManager` | powerManager.md / workManager.md | 另有别名 `power_manager` / `work_manager` |

### 3.4 实现新增、官方无文档（fork 扩展）

| 注册名 | 用途 | 本仓库文档 |
|---|---|---|
| `ocr.newOcr()`（`ocr` 新增成员） | 内置 PP-OCRv6 NCNN 多实例 OCR，勾选 OCR | [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) §2 |
| `yolov8Api` | 内置 YOLOv8 NCNN 目标检测，勾选 YOLO；与官方插件版 `yolo` 并存、互不替代 | [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) §3 |
| `hidEvent` | HID 注入（usb/network/ble 三通道），勾选 HID | [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) §4 |
| `bleEvent` | 蓝牙 HID 入口（hidEvent 的 BLE 形态） | [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) §4 |
| `features` | 功能勾选查询（`features.isAvailable(...)`） | [PACKAGING.md](PACKAGING.md) |
| `ime` | 内置双模式输入法脚本接口 | [IME.md](IME.md) |

## 4. 维护说明

- 官方文档备份或 ORDER 变更后重跑本核查：先取 `AutoJs6-Documentation` 的 `api/` 清单与 sidebar 标题，再与 `ScriptModuleLayer.ORDER` 及 `@ScriptModule` 注解对照，更新本页的基线提交与计数；不要凭记忆增删行。
- 成员级一致性（函数是否存在、签名、Node/Bun 运行时状态）以 `docs/api-coverage/MATRIX.md` 为准，本页不逐成员判定；发现成员缺失时登记到 MATRIX 的 policy/pending 流程，不要在本页虚构接口。
- 新增 fork 模块时同步补 §3.4 与 `types/autojs6-extensions.d.ts`。

