# 单机版安卓自动化开源项目：AutoJs6 二开 + OCR/YOLO + HID

> 状态：方案草案 v0.1（2026-12-20）
> 定位：手机端单机运行的脚本平台。脚本、截图、OCR、YOLO 推理都在目标手机上完成，输入可切换为 HID 物理外设。

## 1. 结论

- 基座：Fork AutoJs6 6.8.1（最终版本，上游已停止维护，Fork 后由本项目维护）。
- OCR：复用 AutoJs6 现有 OCR 插件体系（PaddleOCR / RapidOCR，ONNX Runtime）。
- YOLO：复用 AutoJs6 6.8 新增的 `yolo` 模块与 YOLO 插件；但必须先验证插件源码、模型格式、自定义模型支持与协议。
- HID：本项目核心增量。Android 侧新增 `hid` 模块，ESP32-S3 侧开源固件，中间定义版本化通讯协议。
- 已知缺口：AutoJs6 6.8.1 打包应用（inrt）中 `yolo` 等需要插件的模块不可用。若要支持“脚本打包成独立 APK 后仍可用 OCR/YOLO/HID”，必须改造打包链路，把插件合并进 APK 或把能力内置到宿主。

## 2. 总体架构

```text
┌──────────────────────── 目标 Android 手机 ────────────────────────┐
│ AutoJs6 Fork                                                     │
│  ├─ 脚本引擎（Rhino JS / Python 等运行时）                          │
│  ├─ 截图：无障碍截图 / MediaProjection                            │
│  ├─ 感知：OCR 插件、YOLO 插件、图色/控件节点                        │
│  ├─ 输入后端：无障碍 / Shizuku / Root / HID（可切换）               │
│  └─ hid 模块：BLE GATT / Wi-Fi WebSocket / USB CDC 通讯            │
└───────────────▲──────────────────────────────┬───────────────────┘
                │ HID 输入（触控/鼠标/键盘）      │ 控制指令（GATT/WS/CDC）
                │                              ▼
┌───────────────┴──────────────────────────────────────────────────┐
│ ESP32-S3 外设                                                     │
│  ├─ USB HID Digitizer：多点绝对坐标触控（有线，首选精度方案）        │
│  ├─ BLE HID Mouse/Keyboard：无线兼容方案（相对坐标，需校准）         │
│  ├─ Keyboard / Consumer Control：Home、Back、音量等系统键          │
│  └─ 手势执行器：接收完整轨迹后在固件侧按时间轴插值上报               │
└──────────────────────────────────────────────────────────────────┘
```

### 两种连接形态

| 形态 | 控制通道 | HID 通道 | 优点 | 缺点 |
|---|---|---|---|---|
| 无线单机 | 手机 App 通过 BLE GATT 向 ESP32 发指令 | ESP32 以 BLE HID 鼠标/键盘回控同一台手机 | 无线、单机 | Android 对 BLE Digitizer 绝对触控支持差；相对鼠标需校准；同一 BLE 连接同时承载自定义 GATT + HID 服务需真机验证 |
| 有线单机 | BLE 或 Wi-Fi 向 ESP32 发指令 | ESP32 通过 USB-C 以 HID Digitizer 接入同一台手机 | 绝对坐标、多点触控、精度高 | 占用 USB 口，充电与 OTG 供电需处理 |

建议：MVP 先验证无线形态（最接近 AScript 的使用体验），同时把有线 Digitizer 作为精度方案并行验证；协议层对两者保持一致。

## 3. 仓库组织

建议三个仓库，避免把固件和协议塞进庞大的 AutoJs6 Fork 历史里：

```text
your-org/
├─ autojs6-hid/          # AutoJs6 Fork：hid 模块、打包链路改造、示例脚本
├─ hid-firmware-esp32s3/ # ESP32-S3 固件：TinyUSB HID + NimBLE GATT + 手势执行器
└─ hid-protocol/         # 协议规范、UUID、错误码、golden 测试向量（两端共同引用版本号）
```

## 4. Android 侧设计

### 4.1 为什么 HID 先做内置模块，而不是插件

- AutoJs6 6.8 的插件是独立 APK，通过 Binder/AIDL 与宿主通讯，并受签名权限与插件中心授权约束；做成插件会增加安装、授权、签名一致性和打包应用不可用等问题。
- 上游已停止维护，不需要为了兼容上游而接受插件形态的约束。
- 内置模块可直接复用宿主的蓝牙权限声明（Android 12+ 的 `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`）、前台服务、悬浮窗和日志系统。
- 后续若形成生态，再把 HID 抽成插件接口。

### 4.2 JS API 草案

```javascript
// 连接（自动扫描并连接最近使用的设备）
hid.connect({ transport: "ble" });            // 或 { transport: "wifi", host: "192.168.1.10" }
hid.isConnected();
hid.deviceInfo();                              // 固件版本、协议版本、能力位

// 基础输入（坐标为屏幕像素，模块内部换算为归一化坐标）
hid.click(540, 1200);
hid.doubleClick(540, 1200);
hid.longPress(540, 1200, 800);
hid.swipe(540, 1800, 540, 600, 300);
hid.gesture([
  { x: 200, y: 1600, t: 0 },
  { x: 500, y: 1200, t: 150 },
  { x: 800, y: 900,  t: 320 }
]);

// 多点触控（仅 Digitizer 形态保证可用）
hid.multiTouch([
  [{ x: 300, y: 1200, t: 0 }, { x: 300, y: 800, t: 300 }],
  [{ x: 780, y: 1200, t: 0 }, { x: 780, y: 800, t: 300 }]
]);

// 按键与文本
hid.key("HOME");                               // HOME / BACK / RECENTS / VOLUME_UP ...
hid.inputText("hello");                        // HID 键码，仅保证 ASCII；中文走剪贴板/无障碍兜底

// 事件与安全
hid.on("disconnect", () => log("HID 已断开"));
hid.stopAll();                                 // 立即释放所有触点和按键
```

设计原则：

- 不改变现有 `click()` / `swipe()` 的语义，避免破坏存量脚本；HID 能力放在 `hid.*` 命名空间下。
- 后续可提供可选的后端切换：`automator.setInputBackend("hid" | "accessibility" | "shizuku")`，让同一脚本切换输入通道。
- 所有 HID 调用同步等待固件 ACK 并返回结构化错误（超时、未连接、坐标越界、固件忙），不静默失败。

### 4.3 模块内部结构（Kotlin）

```text
hid/
├─ HidModule.kt          # JS 绑定层（Rhino）
├─ HidManager.kt         # 连接状态机、重连、心跳、设备记忆
├─ transport/
│  ├─ BleTransport.kt    # BLE GATT 扫描/连接/分包/重组
│  ├─ WifiTransport.kt   # WebSocket
│  └─ UsbCdcTransport.kt # USB Host + CDC（有线形态可选）
├─ protocol/
│  ├─ HidProtocol.kt     # 编解码、CRC、序号、ACK
│  └─ Gesture.kt         # 轨迹归一化、坐标系/旋转换算
└─ calibration/
   └─ CalibrationActivity.kt # 相对鼠标模式的校准页
```

## 5. 通讯协议草案（v1）

### 5.1 BLE GATT 服务

| 特征 | 属性 | 用途 |
|---|---|---|
| `CMD` | Write Without Response | 手机 → ESP32 指令帧（分包） |
| `EVT` | Notify | ESP32 → 手机 ACK、错误、心跳、状态变化 |
| `INFO` | Read | 协议版本、固件版本、能力位（Digitizer/鼠标/键盘/多点数） |

UUID 自行生成并写入协议仓库；设备广播名建议 `AutoHID-XXXX`（XXXX 为 MAC 后四位）。

### 5.2 帧格式

```text
Magic(2B) | Version(1B) | Seq(2B) | Opcode(1B) | Length(2B) | Payload(N) | CRC16(2B)
```

- 坐标统一用归一化整数 `0..10000`（x、y 各 2 字节），与分辨率、刘海、导航栏解耦；旋转方向由手机侧在发送前换算。
- 手势以完整轨迹一次下发：`pointCount + [x, y, tMs] * n`，固件侧按 60–120Hz 插值上报，避免 BLE 抖动影响滑动轨迹。
- 每条指令带 `Seq`，固件回 ACK（成功/错误码）；手机侧超时重试一次，仍失败则向脚本抛错。
- `STOP_ALL` 为最高优先级指令，断连时固件自动释放所有触点与按键，防止“手指粘住”。

### 5.3 Opcode 清单（MVP）

`HELLO`、`PING`、`CLICK`、`LONG_PRESS`、`GESTURE`、`MULTI_TOUCH`、`KEY`、`TEXT_ASCII`、`STOP_ALL`、`SET_MODE`（Digitizer/鼠标切换）、`CALIBRATE`（相对鼠标校准参数下发）。

## 6. ESP32-S3 固件设计

- 芯片：ESP32-S3（原生 USB + BLE 5.0），开发板优先选双 USB-C 口型号（一个口刷机/日志，一个口接手机做 HID）。
- USB HID：TinyUSB 复合设备 = Digitizer 多点触控（Usage Page 0x0D）+ Keyboard + Consumer Control。
- BLE：NimBLE 同时提供自定义 GATT 服务（控制通道）与 HID over GATT（鼠标/键盘，无线形态）。
- 手势执行器：独立任务消费轨迹队列，按时间轴生成 HID Report；与 BLE 接收任务解耦。
- 安全：BLE 绑定加密；首次配对需物理按键确认或在手机端输入配对码；固件不接受未绑定设备的控制指令。
- 参考实现：BlueHIDFlow（BLE HID + 网络指令，Apache-2.0）、esp32-iphone-agent 的 hid_bridge（BLE GATT 指令 + USB HID，MIT）、PocketHID（TinyUSB + NimBLE，Apache-2.0）。只借鉴架构与描述符写法，注意各自协议。

## 7. 里程碑

### Phase 0：可行性验证（先做，不要跳过）

1. 本地编译 AutoJs6 6.8.1 并安装到目标机，跑通截图 + OCR 示例。
2. 找到 YOLO 插件源码仓库，确认：模型格式（ONNX/NCNN）、是否支持自定义模型与类别文件、推理耗时、许可证。
3. 验证打包应用中 OCR/YOLO 的可用性，评估插件合并进 APK 的改造成本。
4. ESP32-S3 原型：同一台手机同时连接自定义 GATT 服务与 BLE HID，验证点击落点与校准精度。
5. ESP32-S3 USB Digitizer 原型：验证目标机绝对坐标、多点触控、横竖屏旋转行为。
6. 许可证审计：AutoJs6 本体、OCR/YOLO 插件、模型权重（尤其 Ultralytics 系 AGPL）、固件参考代码。

### Phase 1：MVP

- 固件：BLE 控制通道 + BLE HID 鼠标/键盘 + 手势执行器 + STOP_ALL。
- Android：`hid` 内置模块（connect/click/swipe/key/inputText/on disconnect）。
- 示例脚本：OCR 找到文字 → HID 点击；YOLO 找到目标 → HID 点击。
- 校准页：相对鼠标模式的归零 + 像素/HID 单位换算，参数按设备保存。

### Phase 2：可用性

- USB Digitizer 多点触控、Wi-Fi 传输、断线自动重连、心跳与状态悬浮窗。
- 输入后端统一抽象（无障碍/Shizuku/HID 一键切换）。
- 打包链路改造：OCR/YOLO/HID 随脚本 APK 一起分发。
- 文档站、示例库、设备兼容矩阵（品牌/Android 版本/形态）。

### Phase 3：开源发布

- CI 构建（Android + 固件）、Release 流程、固件网页刷机或一键刷机工具。
- 协议版本化与兼容策略、安全说明（仅用于自有设备与授权测试）。

## 8. 主要风险

| 风险 | 影响 | 对策 |
|---|---|---|
| AutoJs6 上游停更 | Android 新版本兼容、无障碍/截图政策变化都要自己跟 | Fork 后建立自己的发版节奏；核心模块与上游代码尽量隔离 |
| 打包应用插件不可用 | 脚本打包分发时 OCR/YOLO 失效 | Phase 0 先评估，必要时把插件合并或能力内置 |
| BLE 相对鼠标漂移 | 点击不准、滑动轨迹变形 | 归零校准 + 慢速线性移动；精度场景推荐 USB Digitizer |
| 同一手机双角色 BLE | 自定义 GATT 与 HID 服务可能互相干扰 | Phase 0 真机验证；不通过则无线形态改为 Wi-Fi 控制 + BLE HID |
| 截图受限 | FLAG_SECURE 页面截不到，HID 也救不了感知 | 文档明示边界；控件节点/无障碍作为补充感知 |
| 许可证 | 模型权重与插件协议可能限制分发/商用 | Phase 0 审计；YOLO 模型考虑 YOLOX 等宽松协议替代 |
| 中文输入 | HID 键码无法直接输入中文 | 剪贴板粘贴 / 无障碍 setText 兜底，API 层明示 |

## 9. 待确认问题

1. 目标设备：Android 版本、品牌机型、是否已 Root/Shizuku？
2. 无线优先还是精度优先（BLE 鼠标 vs USB Digitizer）？
3. YOLO 是用现成 COCO 模型，还是已有自训练模型？模型格式与类别数？
4. 脚本是否需要打包成独立 APK 分发？
5. 项目协议倾向：跟随上游 MPL-2.0，还是选其他开源协议（需与上游条款兼容）？

## 10. 功能模块可勾选设计（OCR / YOLOv8 / HID）

需求：本体开发与打包独立 APK 两种场景下，OCR、YOLOv8、HID 都可按项目勾选；
不勾选不进包以减小体积，勾选后打包的独立 APP 能正常运行。

### 10.1 核心思路：Feature Pack，而不是把一切编译进宿主

```text
feature-api/        # 永远包含，体积很小：接口、注册表、能力查询、未包含时的明确报错
feature-onnx/       # 共享推理运行时：ONNX Runtime + OpenCV（OCR 与 YOLO 共用，只进一份）
feature-ocr/        # 依赖 feature-onnx + OCR 模型（可按语言/精度分档）
feature-yolo/       # 依赖 feature-onnx + YOLOv8 后处理；默认模型可选，自带模型走项目 assets
feature-hid/        # 纯 Kotlin BLE/Wi-Fi 通讯，无 native 库、无模型，体积可忽略
```

- 依赖关系：勾 OCR 或 YOLO 任意一个都会带入 `feature-onnx` 一份；两个都勾也只带一份；
  两个都不勾则推理运行时整体不进包，这是体积收益的大头。
- HID 的主要代价不是体积而是权限：勾选后才在 Manifest 中加入
  `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` 等蓝牙权限。
- 模型与代码分离：YOLOv8 默认权重做成独立可选项；用户自训练模型放项目目录，
  打包时作为 assets 带入，避免每个 YOLO 应用都塞一份用不上的 COCO 模型。
  OCR 模型按 tiny/small/medium 分档勾选。
- ABI 是另一个体积杠杆：默认只打 arm64-v8a，universal 包作为高级选项。

### 10.2 项目级配置：一次勾选，两处生效

在 `project.json` 中保存功能选择，本体运行与打包共用同一份配置：

```json
{
  "features": {
    "ocr":  { "enabled": true,  "model": "small" },
    "yolo": { "enabled": true,  "model": "custom:models/best.onnx" },
    "hid":  { "enabled": false }
  }
}
```

- 打包界面提供勾选框，并可扫描脚本中 `ocr.` / `yolo.` / `hid.` 的使用情况自动预勾选，
  用户可手动增减（动态调用、字符串拼接调用时以手动勾选为准）。
- 本体开发时：勾选但功能包未安装/未启用，提示一键安装对应功能包；
  未勾选却调用相关 API，抛出 `FEATURE_NOT_INCLUDED` 并说明去哪里勾选，
  而不是崩溃或静默失败。
- 脚本侧可查询：`features.isAvailable("yolo")`、`features.version("ocr")`。

### 10.3 打包实现：预构建模板优先，设备端合并为辅

AutoJs6 的打包本质是拿 inrt 模板 APK 注入脚本再签名；
6.8 起模板已插件化（APK Builder Template），且打包时勾选 OpenCV 插件的机制已经存在，
应在此基础上扩展，而不是另起炉灶。

推荐路线（可靠性优先）：

1. CI 用 Gradle 功能开关预构建模板矩阵：OCR/YOLO/HID 三个开关共 8 种组合的
   `template-<组合>.apk`，每个模板在构建期完成 dex、`.so`、assets、Manifest 权限合并。
2. 本体打包时按勾选下载（或从本地缓存取）对应模板，注入脚本/项目资源、改包名与应用名、签名。
   设备端不做 dex 合并和二进制 Manifest 合并，避免打包成功率和兼容性问题。
3. 离线打包需求：允许把常用模板随本体分发，或通过伴生包预置到设备；
   模板体积只占本体存储，不影响最终打包 APK 的体积。
4. 进阶路线（后期）：把功能包做成 zip（dex + .so + assets + Manifest 片段），
   打包时在设备端合并进基础模板。灵活但要自己实现 AXML 合并与多 dex 管理，
   只在模板矩阵不够用时再做。

### 10.4 本体侧的两种形态

- 开发者版本体：内置全部功能，开箱即用，体积大但省事。
- 精简版本体 + 功能包：本体只含 feature-api，OCR/YOLO/HID 以功能包形式按需安装
  （复用现有插件中心的安装/授权机制），开发时勾选即安装。
- 关键约束：同一份功能实现要同时支持两种运行方式——
  本体中通过 Binder/AIDL 跨进程调用（插件形态），打包应用中同进程直接调用。
  因此功能接口先按 AIDL 边界设计，打包时用本地实现替换远程代理，脚本 API 不变。

### 10.5 YOLOv8 内置要点

- 推理：YOLOv8 导出 ONNX（固定 opset、动态或固定 640 输入），与 OCR 共用 ONNX Runtime；
  前处理 letterbox、后处理 NMS 放在 feature-yolo 内，支持自定义类别文件。
- 模型规格：默认提供 yolov8n 级别小模型作为可选项；s/m 或自训练模型由用户放入项目。
- 协议：Ultralytics 代码与官方权重为 AGPL-3.0，分发前必须确认与本项目协议的兼容性；
  如需宽松协议，评估 YOLOX 等替代并保持同一 `yolo.*` API。

## 11. 已确认决策（2026-12-20）

- 单机版，基于 AutoJs6 二开。
- OCR、YOLOv8、HID 做成可勾选功能模块，本体开发与打包共用 `project.json` 配置。
- 打包形态：**单个 APK 内置**。勾选的功能（代码、native 库、模型、权限）直接合并进
  打包出的独立 APP 包体；不采用“脚本 APK + 插件 APK”双包形态。
  外部插件模式仅作为后期高级选项考虑。
- 下一步：按 PHASE0-CHECKLIST.md 做可行性验证，先验证基座构建、YOLO 插件现状、
  单 APK 模板矩阵原型与 HID 硬件形态，再写正式功能代码。

## 12. OCR/YOLO 最新模型与体积配置（2026-12-20，已确认）

用户取向：OCR/YOLO 尽量使用最新模型，性能要强，但安装包不要特别大；
YOLO 等模型文件倾向由用户按场景自定义训练/提供。
用户已接受本节其他建议，但 YOLO 首版改用已有参数与现成权重的 YOLOv8s，
YOLO26 作为后续可选升级，不作为首版默认。现成 YOLOv8s 权重已经是 NCNN 的
`model.ncnn.param` + `model.ncnn.bin`，可直接导入。现有脚本参数已确认：
`yolov8s-640`、`imgsz=640`、置信度阈值 `0.25`、IoU/NMS 阈值 `0.35`、
CPU 绑定 `ALL`、Vulkan 关闭、类别 `["aixin", "pinglun"]`；权重精度待确认。
脚本 API 草案见 YOLO-API-DRAFT.md。OCR/YOLO/HID 三模块统一脚本 API 规范
（参考 EasyClick 写法：模块前缀、脚本端传参、初始化/调用/释放/错误查询）
见 SCRIPT-API-SPEC.md，类型声明见 types/autojs6-extensions.d.ts。

### 12.1 推荐结论：统一 NCNN，而不是 OCR ONNX + YOLO NCNN 双运行时

```text
feature-api/        # 永远包含
feature-ncnn/       # OCR 与 YOLO 共用：NCNN CPU + Vulkan，只进一份 native 运行时
feature-ocr/        # PP-OCRv6 det/rec 前后处理；模型按 tiny/small/medium/custom 选择
feature-yolo/       # YOLOv8s raw 输出解码 + NMS；兼容用户现有权重，预留 YOLO11/YOLO26 profile
feature-hid/        # 纯 Kotlin BLE/Wi-Fi 通讯
```

- 本节若被采纳，替代 10.1/10.5 中“OCR/YOLO 共用 ONNX Runtime”的早期设想。
- 原因：AutoJs6 现有 PP-OCRv6 插件走 ONNX Runtime + OpenCV，YOLO 插件走 NCNN；
  原样合并会带双运行时。统一 NCNN 可显著减小包体，并共用 CPU/Vulkan 后端选择逻辑。
- 前提：PP-OCRv6 small 转 NCNN FP16 后，必须与官方 ONNX 版做精度、耗时、稳定性对照；
  若转换精度或性能不达标，保留 OCR ONNX 作为高精度/兼容 profile，而不是默认双运行时。

### 12.2 默认档位：性能均衡

| 项目 | 默认设置 | 说明 |
|---|---|---|
| OCR | PP-OCRv6 small（det + rec），NCNN FP16 | 官方 FP32 模型约 30.0 MB；已有 NCNN FP16 转换文件约 15.5 MB，需自验精度 |
| YOLO | 用户现有 YOLOv8s 权重，NCNN FP16；默认沿用其已写好的 `imgsz` 与阈值参数 | FP16 模型约 22 MB；类别数变化会小幅影响体积 |
| 后端 | NCNN Auto：优先 Vulkan，失败或更慢时回退 CPU | 按设备/模型做首次基准并缓存选择；OCR rec 的大量小图裁剪可能更适合 CPU 并行 |
| ABI | 默认仅 `arm64-v8a` | `armeabi-v7a` 作为兼容选项，x86_64 仅开发/模拟器 |
| 模型入包 | 打包独立 APK 时默认内嵌所选模型 | 本体开发可外置模型目录；也提供首次运行下载，但离线可靠性较差 |
| OpenCV | 不带完整 OpenCV | 前处理优先用 Bitmap/NCNN Mat/轻量图像代码；确需 OpenCV 时只静态链接必要模块 |

估算的 AI 功能增量（不含 AutoJs6/inrt 基础包、脚本与资源）：

| 预设 | OCR | YOLO | 估算增量 |
|---|---|---|---:|
| 极速小包 | PP-OCRv6 tiny FP16，约 3.2 MB | YOLOv8n/YOLO11n FP16，约 5–6.5 MB | 约 10–13 MB |
| 性能均衡（推荐默认） | PP-OCRv6 small FP16，约 15.5 MB | 用户现有 YOLOv8s FP16，约 22 MB | 约 40–41 MB |
| 高精度 | PP-OCRv6 medium FP16，约 66 MB | YOLOv8m/YOLO11m FP16，约 40–52 MB | 约 109–121 MB，不作默认 |

若 YOLO 模型外置，性能均衡档增量约 18–20 MB；若 OCR/YOLO 模型都外置或按需下载，
只剩 NCNN 运行时与功能代码，增量约数 MB。以上均为 Phase 0 实测前的估算。

### 12.3 模型选择原则

- OCR：默认 small；tiny 只用于低端机/极速场景，medium 只用于精度优先且能接受大包和更高延迟的场景。
  一般不要求用户从零训练 OCR；特殊字体/符号优先微调 PP-OCRv6 small rec，det 通常沿用官方模型。
- YOLO：首版直接兼容用户已有 YOLOv8s 参数与现成权重，不要求为 YOLO26 重训。
  模型 manifest 必须记录 `family: "yolov8"`、`variant: "s"`、`imgsz`、类别、置信度与 NMS 阈值；
  640 输入下为 raw `(4 + nc, 8400)` 输出，使用 letterbox、解码与 NMS，并用用户权重做 golden 对照。
  模型包格式保留 `yolo11` profile 扩展位，但不作为首版默认。
- 用户现有 YOLOv8s 已是 `model.ncnn.param` + `model.ncnn.bin`，首版直接导入，不做格式转换。
  导入校验至少包括：param 输入/输出 blob 名与形状、bin 文件大小与 SHA-256、
  labels 数量与输出通道 `4 + nc` 是否一致、权重精度（FP16/FP32）、golden 图片检测结果。
  通用模型导入仍可支持 `.pt`/`.onnx` 在电脑端转换，但不要在手机端做模型格式转换。
- YOLO26 只预留 profile 扩展位：后续用户重训或确认收益足够时再加入，
  不改变首版脚本 API 与模型包格式。
- 不默认内置 Ultralytics 官方权重。用户自训练模型仍需注意 Ultralytics 对代码与模型权重的
  AGPL-3.0/企业授权口径；模型包 manifest 应记录来源与许可证。

### 12.4 用户模型包格式

```text
models/
├─ ocr/<name>/
│  ├─ model.json
│  ├─ det.ncnn.param / det.ncnn.bin
│  ├─ rec.ncnn.param / rec.ncnn.bin
│  └─ dict.txt
└─ yolo/<name>/
   ├─ model.json
   ├─ model.ncnn.param / model.ncnn.bin
   └─ labels.txt
```

`model.json` 至少记录：任务、架构、输入尺寸、类别/字典、精度、最低运行时版本、
文件 SHA-256、来源与许可证。打包界面据此校验模型与所选功能是否匹配，并显示预计包体增量。

### 12.5 打包界面预设

- 极速小包：OCR tiny + YOLOv8n/YOLO11n + arm64 + FP16。
- 性能均衡：OCR small + 用户现有 YOLOv8s 权重 + arm64 + FP16 + Auto 后端（默认）。
- 高精度：OCR medium + YOLOv8m/YOLO11m + arm64 + FP16 + Auto 后端。
- 自定义：分别选择 OCR 档位/模型、YOLO 模型、后端、ABI、模型内嵌/外置/下载。
