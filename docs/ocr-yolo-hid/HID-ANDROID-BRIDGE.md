# HID 安卓端 + 脚本桥接（staging 说明）

> 状态：network(WS) 与 usb(AOA accessory 数据通道) 两条 transport 代码
> 已写并有单测；WS 已真机 dry-run 通，USB AOA 激活与蓝牙配对**未真机验证**（等 biao 在场）。
> 形态：Ubuntu 主机 USB 直连手机做 AOA HID。手机脚本二选一发同一套
> JSON 命令（id/ACK）：`hidEvent.init({transport:"network", centerUrl:"ws(s)://..."})`
> 外连主机 WebSocket，或 `hidEvent.init({transport:"usb"})` 经同一根
> USB 线的 accessory 数据通道直连（NDJSON 分帧）。`bleEvent` 为别名层，
> 未实现。
>
> **安全红线**：切 accessory 模式只能由主机 `serve-usb --usb-vid/--usb-pid`
> 触发，可能丢 ADB；手机/服务器不在身边时禁止激活，真机验证须 biao
> 在场或明确指令。安卓端只打开已有 accessory 流，绝不主动切换。

## 文件与职责

| 文件 | 职责 |
|---|---|
| `modules/feature-hid/.../HidJson.kt` | 纯逻辑：命令构建（hello/screen/click/doubleClick/press/swipe/multiTouch/touchDown/Move/Up/key/stopAll/ping）+ 响应解析（id/ok/error/type），无第三方 JSON |
| `modules/feature-hid/.../NetworkHidTransport.kt` | 无第三方依赖的最小 RFC6455 WS 客户端：`Socket`/`SSLSocket`、手写握手（含 Sec-WebSocket-Accept 校验）、掩码帧、分片重组、ping/pong 心跳、token header、id/ACK 超时、断线重连（退避 1/2/5/10/30s，重连后重发 hello + stopAll）、全 `HidTransport` 方法映射、屏幕宽高/方向上报（hello + `updateScreenSize`） |
| `modules/feature-hid/.../UsbHidTransport.kt` | USB 直连 transport 纯逻辑：NDJSON 分帧（拆包/粘包/CRLF/64KiB 上限）、与 WS 完全相同的 HidJson 命令/id/ACK、hello 强要求、断线失败全部 pending ACK、close 先 stopAll；字节通道注入，JVM 单测覆盖 |
| `modules/feature-hid/.../UsbAccessoryChannel.kt` | 安卓胶水：按 manufacturer=`hid-host`/model=`aoa-hid` 找 accessory、权限弹窗等待（超时/拒绝有错误码）、openAccessory 流；不切 accessory 模式、不做 attach 自启 |
| `hid-host/usb_channel.py` + `cli.py serve-usb` | 主机侧 USB 直连：bulk 端点 NDJSON 收命令、与 WS 共用同一 `CommandExecutor`、EOF/出错自动 stopAll；`--dry-run` 走 stdin/stdout |
| `modules/feature-hid/.../BleHidTransport.kt` + `BleGattChannel.kt` | BLE 实现：手机作 GATT 客户端连 HID 盒/主控 serve-ble（NUS 服务 6e400001…，NDJSON 按 MTU 分片，同一 HidJson 协议）；扫描/权限/配对错误码 HID_BLE_*；stub 保留作 fallback |
| `modules/feature-hid/src/main/AndroidManifest.xml` | INTERNET / ACCESS_NETWORK_STATE，仅勾选 HID 时合并 |
| `modules/feature-bridge/.../FeatureBridge.kt` | 与脚本引擎解耦的桥接：`ocr`/`yolov8Api`/`hidEvent`/`bleEvent`/`features` 对象、未勾选抛 `FEATURE_NOT_INCLUDED`、provider 接口注入 |
| `modules/feature-bridge/build.gradle.kts` | 只依赖 feature-api（见下） |

错误码（`getErrorMsg()` 前缀，稳定可判断）：
`FEATURE_NOT_INCLUDED`、`FEATURE_PROVIDER_MISSING`、`HID_NOT_CONNECTED`、
`HID_INVALID_URL`、`HID_INVALID_TRANSPORT`、`HID_TRANSPORT_CONFLICT`、
`HID_HANDSHAKE_FAILED`（含 401/403 提示查 token）、`HID_TLS_FAILED`、
`HID_CONNECT_REFUSED/TIMEOUT`、`HID_HOST_NOT_FOUND`、`HID_ACK_TIMEOUT`
（命令可能已在主机执行，不确定时脚本应 `stopAll()`）、`HID_SERVER_ERROR`
（主机 `ok:false` 的 error 原样带出）、`HID_CONNECTION_LOST`、
`HID_HEARTBEAT_TIMEOUT`、`HID_RECONNECTING/RECONNECT_FAILED`、
`HID_BLE_NOT_IMPLEMENTED`、`HID_INVALID_ARGUMENT`；USB 专属：
`HID_USB_NOT_FOUND`（无 accessory/身份不符）、`HID_USB_UNSUPPORTED`、
`HID_USB_PERMISSION_DENIED/TIMEOUT`、`HID_USB_OPEN_FAILED`、
`HID_USB_HELLO_FAILED`（流开了但主机没 ACK hello）、`HID_USB_SEND_FAILED`。

安全约束：断线期间命令直接失败、绝不排队重放；`close()` 先尽力
`stopAll` 再关 socket；主机侧必须在 WS 断开时自己 stopAll（双保险）。

## 打包勾选如何落到依赖上

- `feature-bridge` 永远打包（全局对象永远存在），所以它**不能**依赖
  feature-ocr/yolo/hid，否则未勾选也进包。实现经 provider 接口由 app 层注入，
  app 层按勾选结果决定注册与否：
  `FeatureRegistry.register(Feature.HID)` + 传 factory = 已勾选；
  都不做 = 调用抛 `FEATURE_NOT_INCLUDED`。
- `feature-hid` 只在勾选 HID 时被 app 依赖，其 Manifest 权限随之合并。
- 建议后续把 `HidTransport/HidConfig/HidTouchPoint` 从 feature-hid 挪到
  feature-api（纯接口、体积可忽略），则 bridge 的 `HidTransportHandle`
  适配层可删。此次未动已有文件。

## 上游注册点调研结论（只读核查，未改上游文件）

上游已不是旧版 augment 写法：脚本全局由 KSP 生成的模块注册表 +
`ScriptModuleMounter` 懒挂载。

1. 挂载入口：`app/src/main/java/org/autojs/autojs/runtime/ScriptRuntime.kt`
   `initPrologue()` 中锚点 `augment(topLevelScope.globalThis)`（其后
   `applyInternalModules(topLevelScope.globalThis)`）；`augment()` 本体锚点：
   ```kotlin
   scriptModules = ScriptModuleLayer.mounter(this, target)
   ScriptModuleLayer.mountInOrder(scriptModules)
   ```
2. 模块顺序表：`app/src/main/java/org/autojs/autojs/runtime/api/modules/ScriptModuleLayer.kt`
   锚点 `val ORDER: List<String> = listOf(`，已有 `"ocr", "ocr.mlkit", ...,
   "yolo", ...`。`mountInOrder` 对 ORDER 中每个顶层名 `check(mounter.install(name))`，
   注册表与占位表都没有就直接抛错——新增全局名必须同时进 ORDER 与注册表/占位表。
3. 模块声明方式：`@ScriptModule(name = "ocr")` 类 +
   `@ScriptFunction/@ScriptGetter/@ScriptInvoke` 方法（见
   `.../runtime/api/modules/ocr/OcrModule.kt`），KSP 处理器生成
   `generated.ScriptModules` 注册表（app/build.gradle.kts 中
   `ksp(libs.ksp.script.modules.processor)`、
   `compileOnly(libs.ksp.script.modules.annotations)`）。
   打包版缺模块时有占位机制 `ScriptModulePlaceholders.TABLE`（成员抛带 code 的错误），
   与我们的 `FEATURE_NOT_INCLUDED` 思路一致，可复用或并存。
4. **命名冲突**：上游已有全局 `ocr`（及 `yolo`）。我们的 `ocr.newOcr()`
   不能直接再注册一个 `ocr`。三选一（需拍板）：
   a) 给上游 `OcrModule` 加 `newOcr()` 方法，内部走 FeatureBridge（推荐，
      脚本面只有一个 ocr）；
   b) 桥接 OCR 改名（如 `ocrExt`，`FeatureBridgeConfig.ocrGlobalName`）；
   c) 打包/本体构建时整体替换上游 ocr 模块。
   `yolov8Api`/`hidEvent`/`bleEvent`/`features` 上游无同名，可直接新增。
5. 脚本退出清理：`ScriptRuntime.ownExitSteps()` 经
   `resourceScope.own(Stage.XXX, "name") { ... }` 登记释放动作
   （`runtime/resource/RuntimeResourceScope.kt` 的 `Stage` 枚举有
   `WEBSOCKETS` 等阶段）。HID 的 stopAll+close 应登记在此（或新增 Stage），
   不要只靠脚本显式 `close()`。

### 推荐注册方式（下一步改上游文件时照此做）

在 app 层新增 `runtime/api/modules/feature/` 下的
`@ScriptModule(name = "hidEvent", dollarPrefix = false)` 等四个模块类
（yolov8Api/hidEvent/bleEvent/features），方法体只做 JS 值转换后转发
`FeatureBridge.Globals` 对应对象；`ScriptModuleLayer.ORDER` 末尾追加
`"yolov8Api", "hidEvent", "bleEvent", "features"`（放末尾不扰动既有
`Object.keys(global)` 顺序基线，但需同步更新 ScriptModuleOrderTest 期望）。
注意先核实 KSP 生成绑定支持的参数类型：bridge 方法收
`Map<String,Any?>/List<Map<...>>`，JS 对象/数组大概率需在模块类里以
`Any?` 接收后手工转换（NativeObject/NativeArray -> Map/List），
不要假设自动转换。

备选（不走 KSP）：在 `augment()` 的 `mountInOrder` 之后用
`target.defineProperty(name, RhinoContext.javaToJS(obj, topLevelScope),
ScriptableObject.PERMANENT)` 直接定义全局（`RhinoContext` 别名在
ScriptRuntime.kt 已导入；`defineProperty` 用法见
`runtime/api/modules/bootstrap/InternalGlobals.kt` 的 `install()`）。
缺点：绕过模块层的懒挂载/错误映射/顺序测试，且 Java 方法重载与
Map 参数的 Rhino 桥接仍需包装函数转换。仅作快速验证用。

### 构建接线片段（改上游时）

`settings.gradle.kts` 的 `modules` 列表锚点 `"feature-hid",` 后加
`"feature-bridge",`（feature-api/yolo/hid 已在列表中）。

app 依赖（按勾选条件化是打包系统的事，这里只示意本体开发全开）：
```kotlin
implementation(project(":modules:feature-api"))
implementation(project(":modules:feature-bridge"))
implementation(project(":modules:feature-hid")) // 仅勾选 HID 时
```

app 层 factory 适配示意（feature-hid -> bridge 接口）：
```kotlin
val hidFactory = HidTransportFactory { transport ->
    when (transport) {
        "network" -> NetworkHandle() // 内部持有 NetworkHidTransport(options)
        "ble" -> BleHandle()         // BleHidTransport(BleGattChannelOpener)
        "usb" -> UsbHandle()         // UsbHidTransport(UsbAccessoryChannelOpener)
        else -> null
    }
}
```
其中 handle 的 `connect(HidInitConfig)` 把 token/屏幕宽高/autoReconnect
填进 `NetworkHidOptions`，其余方法逐一转发同名 `HidTransport` 方法，
`multiTouch` 把 `HidTouchPointInput` 映射为 `HidTouchPoint`。

## 遗留真机/联调项

- 未编译：需在 fork 分支合入后跑模块编译 + 现有 ScriptModuleOrderTest 等。
- WS 客户端未对真实主机验证：握手、掩码帧、分片、ping/pong、wss 证书
  （自签证书会被系统信任库拒绝，远程请用正规证书或后续加 pinning 配置）。
- 明文 `ws://` 在 targetSdk>=28 时需 app manifest 的
  `usesCleartextTraffic`/networkSecurityConfig 放行局域网地址。
- hello ACK 是强要求：主机端必须回 `{"id":<hello id>,"ok":true}`，
  否则连接被判 `HID_HELLO_FAILED`。主机协议需同步确认
  doubleClick/press/touchDown/Move/Up/key{key|keyCode|char}/screen 命令名。
- 屏幕宽高来源（真实分辨率 vs 显示分辨率、横竖屏、刘海/导航栏）与
  Digitizer 坐标换算需真机落点校准；旋转时调用 `updateScreenSize`。
- ACK 超时与长手势（press/swipe/multiTouch 已按 duration 延长等待）的
  实际耗时、重连期间脚本调用的失败语义，需联调确认。
- BLE 代码+单测已完成（GATT 客户端路线，手机作 HID 外设无法注入自身故不用）；配对真机验证待 biao 在场。USB transport 代码+单测已完成但
  **未真机激活验证**（accessory 授权弹窗、bulk 端点、hello/落点、
  拔线恢复、2d01 下 ADB 共存均待 biao 在场实测）；`keyPress` 的 keyCode 约定
  （HID usage id）与 modifier 字符串格式需与主机端定版。
