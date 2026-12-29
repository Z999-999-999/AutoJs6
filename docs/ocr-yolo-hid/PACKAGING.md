# 功能勾选与单 APK 打包

> 状态：纯逻辑（`ProjectFeatures.kt` / `FeatureScanner.kt`）+ 模板条件依赖
> + 打包页预检/勾选控件 + 模板矩阵 CI 已落地（云控一期加入后为
> 16 组合，CI 矩阵待扩）；模型注入待收尾，
> 包体已有 8 模板矩阵 CI debug 实测（§7），release 数字仍待正式构建校准
> （见 [STATUS.md](STATUS.md) 真机调试清单）。
> 配置 schema：`schemas/project-features.schema.json`；
> 脚本 API：[SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md)。

## 1. 原则

- **单 APK 内置**：勾选的功能代码、native 库、模型直接合并进包体；
  不做「脚本 APK + 插件 APK」双包，独立 APK 离线可运行。
- **可勾选**：OCR / YOLO / HID / 云控四个开关，本体开发与打包独立 APK 共用
  同一份勾选（`project.json` 的 `features` 字段）。
- **不勾不打包**：未勾选功能无代码、无 native 库、无模型、无相关权限；
  脚本调用对应接口抛 `FEATURE_NOT_INCLUDED` 并提示勾选位置，
  而不是符号缺失崩溃（`feature-api` 桩永远包含）。
- **预勾选**：打包界面扫描脚本 `ocr.` / `yolov8Api.` / `hidEvent.` /
  `bleEvent.` 自动预勾选（`FeatureScanner`，忽略注释与字符串字面量）；
  扫描只能**打开**开关、不能关掉用户已勾选的功能，用户可手动改。
- **ABI**：NCNN 与语燕引擎 so 已补齐 `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64` 四 ABI；本体 ABI split 包内置模板只带本 ABI 的 native 库（§8），universal 本体带四 ABI。

## 2. 配置（project.json）

```json
{
  "features": {
    "ocr":  { "enabled": true,  "modelTier": "small", "embedModel": true },
    "yolo": { "enabled": true,  "family": "yolov8", "variant": "s",
              "embedModel": true, "modelDir": "models/yolo" },
    "hid":  { "enabled": true,  "transports": ["ble", "usb", "network"] },
    "cloud": { "enabled": true, "preset": {
      "serverUrl": "ws://172.16.100.211:8766", "token": "...",
      "deviceName": "荣耀-01", "group": "douyin-a",
      "autoStart": true, "bootStart": true,
      "foregroundService": true, "heartbeatMs": 15000 } }
  }
}
```

| 字段 | 取值 | 默认 | 说明 |
|---|---|---|---|
| `ocr.enabled` | bool | `false` | PP-OCRv6 NCNN |
| `ocr.modelTier` | `tiny`/`small`/`medium` | `small` | 精度/体积均衡档；运行时 FP16 默认关（真机定版） |
| `ocr.embedModel` | bool | `true` | 模型内嵌 assets / 外置目录 |
| `yolo.enabled` | bool | `false` | 首版兼容现有 YOLOv8s NCNN 权重 |
| `yolo.family` | `yolov8`/`yolo11`/`yolo26` | `yolov8` | `yolo11` 为预留 profile，`yolo26` 为后续可选升级 |
| `yolo.variant` | `n`/`s`/`m`/`l`/`x` | `s` | 与自备权重对应 |
| `yolo.embedModel` | bool | `true` | 同 OCR |
| `yolo.modelDir` | string | — | 项目内模型目录（`model.ncnn.param` + `model.ncnn.bin`） |
| `hid.enabled` | bool | `false` | HID 输入 |
| `hid.transports` | `ble`/`usb`/`network` 数组 | `["ble", "usb", "network"]` | 见 §6，可多选；2026-12-21 三档均已实现代码、默认全含 |
| `hid.preset` | object | — | HID 连接预设（模式/WS 地址/token/蓝牙名），APK 内可改、用户设置优先 |
| `cloud.enabled` | bool | `false` | 云控：长驻连接中控、接收下发任务串行执行（见 CLOUD-CONTROL-DESIGN.md） |
| `cloud.preset.serverUrl` | string | `""` | 中控 WS 地址，默认端口 8766；为空不自动连接 |
| `cloud.preset.token` | string | `""` | 握手 token（连接 URL `?token=`）；写进 APK 可被解包提取，仅局域网阶段可接受 |
| `cloud.preset.deviceName` / `group` | string | `""` | 注册上报的设备名（空=型号+后缀）/ 分组标签 |
| `cloud.preset.autoStart` / `bootStart` | bool | `true` | 应用启动 / 开机自动连接（手动断开后暂停，直到再次手动连接） |
| `cloud.preset.foregroundService` | bool | `true` | 前台服务保活（常驻通知）；关则普通后台、易被杀 |
| `cloud.preset.heartbeatMs` | number | `15000` | 应用层心跳间隔，钳制 5000–120000 |

解析由 `ProjectFeaturesParser` 完成（纯 JVM、手写最小 JSON 解析，
不依赖 org.json，可单测）；未知键/非法枚举不抛异常，收集为
`FeatureConfigIssue` 在打包界面提示并回退默认值。无 `features` 字段的
旧项目 = 四个都不勾。

## 3. 16 种模板矩阵

CI 预构建 inrt 模板（`templateId` 固定顺序 ocr→yolo→hid→cloud；
云控加入前为 8 种，原 8 个 id 不变，新增 8 个带 `-cloud` 后缀），
手机端打包时按勾选选模板 → 注入脚本与模型 → 改包名/应用名/图标 → 签名。
模板只含代码与运行时，**模型在注入阶段按 `embedModel` 决定是否写入**，
因此同一模板可服务内嵌/外置两种选择。

| # | templateId | OCR | YOLO | HID | 含 NCNN 运行时 | 含模块 |
|---|---|---|---|---|---|---|
| 0 | `none` | – | – | – | – | feature-api（桩） |
| 1 | `ocr` | ✓ | – | – | ✓ | + feature-ncnn, feature-ocr |
| 2 | `yolo` | – | ✓ | – | ✓ | + feature-ncnn, feature-yolo |
| 3 | `hid` | – | – | ✓ | – | + feature-hid |
| 4 | `ocr-yolo` | ✓ | ✓ | – | ✓（共用一份） | + feature-ncnn, feature-ocr, feature-yolo |
| 5 | `ocr-hid` | ✓ | – | ✓ | ✓ | + feature-ncnn, feature-ocr, feature-hid |
| 6 | `yolo-hid` | – | ✓ | ✓ | ✓ | + feature-ncnn, feature-yolo, feature-hid |
| 7 | `ocr-yolo-hid` | ✓ | ✓ | ✓ | ✓（共用一份） | 全部（无云控） |
| 8–15 | 上表 id + `-cloud`（`cloud`、`ocr-cloud`、…、`ocr-yolo-hid-cloud`） | 同左 | 同左 | 同左 | 同左 | 同左 + feature-cloud（纯 Kotlin，增量目标 < 0.5 MiB） |

要点：

- NCNN 运行时 OCR/YOLO **共用一份**，`ocr-yolo` 不是两个单功能包体之和。
- HID 为纯 Kotlin 为主（BLE/USB/WS 通讯），增量最小；其体积主要来自
  transport 实现而非 native 库。
- 本体开发版等价于 `ocr-yolo-hid-cloud` 全勾（或按开发者设置裁剪的精简版）。

CI 见 `.github/workflows/feature-templates.yml`：PR 与手动触发时
8 个模板并行构建 inrt debug 包，逐模板校验 NCNN 库 / OCR 模型 assets /
蓝牙权限与勾选一致（勾选才有、未勾不得泄漏），包体写入 job summary。
debug 包体用于模板间相对比较，release 包体仍以正式构建实测为准。

本体内置模板（已落地，见 §8）：本体 APK 的 `assets/runtime-kit/` 内置
**单个全功能 `ocr-yolo-hid` 模板**（ABI split 本体只带本 ABI 的
native 库、universal 本体带四 ABI；含 dex-compiler 附加件与
默认 keystore，与外置插件的 Runtime Kit 同布局），打包在本体进程内完成，
不依赖外置插件。单模板覆盖全部 8 种勾选：勾选子集时打包器按勾选
**裁剪**全功能模板（§9，删未勾选的 native 库、模型 assets 与 HID
权限/组件），产出包只带勾选功能的大体积与权限部分，成功提示明示
产出模板 id；勾选超出模板（仅自定义部分模板构建会出现）时明确报错
停打包，不产出缺功能包。外置模板插件收到同一勾选时同样裁剪其
超集模板。内置多模板按 templateId 精确选择为后续优化（8 模板合计
体积过大，暂不内置；裁剪后与精确模板的体积差只剩未勾选功能的
dex 代码，约 0.3 MiB 量级）。

## 4. 权限差异清单

基线权限（无障碍、悬浮窗、截图等）由上游模板决定，三功能在此之上
**只增不减**；下表为勾选带来的差异，由
`ProjectFeatures.additionalPermissions()` / `additionalUsesFeatures()`
纯逻辑导出，打包与 CI 校验共用同一份定义，避免文档与代码漂移。

| 勾选 | 新增权限 | 新增 uses-feature | 说明 |
|---|---|---|---|
| OCR | 无 | 无 | 截图复用宿主无障碍/MediaProjection |
| YOLO | 无 | 无 | 同上 |
| HID + `ble` | `BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`（Android 12+）；Android ≤11 需 `BLUETOOTH`、`BLUETOOTH_ADMIN` + 扫描用 `ACCESS_FINE_LOCATION` | `android.hardware.bluetooth_le`（`required=false`） | **蓝牙权限仅在勾选 HID 且含 ble transport 时出现** |
| HID + `usb` | 无新增运行时权限（USB accessory/host 走系统授权弹窗） | `android.hardware.usb.host`（`required=false`） | Ubuntu 主控 USB OTG/AOA 直连形态 |
| HID + `network` | `INTERNET`、`ACCESS_NETWORK_STATE` | 无 | WebSocket 连远程主控；若基线模板已声明 INTERNET 则无增量 |
| 未勾 HID | — | — | 包内**不得**出现任何蓝牙权限（CI 校验项） |
| 云控 | `INTERNET`、`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`RECEIVE_BOOT_COMPLETED`、`WAKE_LOCK`、`POST_NOTIFICATIONS` | 无 | WS 长连接 + 前台服务 + 开机自启 + 任务期唤醒锁；这些权限基线模板已声明（与其他运行时功能共享），勾选无增量，未勾裁剪删云控组件不删共享权限（§9） |

注意：

- `uses-feature` 一律 `required=false`，避免应用商店/安装过滤误伤
  无蓝牙或无 USB Host 的设备；运行时再做能力检测与报错。
- 外置模型（§5）若放在公共存储目录，可能需要存储权限或 SAF 授权；
  内嵌模型无此问题，这也是默认内嵌的原因之一。

## 5. 模型内嵌 / 外置

| | 内嵌（`embedModel: true`，默认） | 外置（`embedModel: false`） |
|---|---|---|
| 位置 | APK `assets/models/...`，首次运行解压/直读 | 设备目录，如 `/sdcard/...` 或项目 `modelDir` 指向路径 |
| 离线运行 | ✓ 装完即用 | 需预先把模型放到设备上 |
| 包体 | 含模型体积 | 最小 |
| 更新模型 | 重新打包 | 替换文件即可，适合开发期调参/换权重 |
| 校验 | 打包时校验 param/bin 配对与哈希，写入清单 | 运行时校验，缺失/不匹配给明确错误码 |
| 适用 | 正式分发 | 开发调试、超大模型、多脚本共享同一权重 |

- YOLO 现有权重已是 NCNN `model.ncnn.param` + `model.ncnn.bin`，
  脚本端传绝对路径（如 `/sdcard/model.ncnn.param`）属外置用法；
  随包分发时把同一对文件放进项目目录（如 `models/`，与
  `project.json`、`main.js` 同级），打包时整个项目目录树写入 APK
  `assets/project/`（`excludedDirs` 除外），首次运行解压到应用
  `files/project/` 且脚本工作目录即该目录；脚本用相对路径
  `models/model.ncnn.param` 加载，本体调试与独立 APK 同一写法
  （2026-12-23 真机验证：只勾 YOLO、权重 42.55 MiB 随包产出
  64.6 MB，安装启动 init 成功并检出）。单脚本文件打包只带脚本
  本身，权重随包必须用项目（文件夹）打包。`modelDir`/`embedModel`
  字段目前仅解析记录，不做单独注入，实际随包靠项目文件树。
- OCR 模型按 `modelTier` 选择 det/rec/keys 一组文件，整组内嵌或整组外置，
  不允许混搭档位。
- OCR small 内嵌已落地：本体 app 风味恒含、inrt 模板仅
  `-Pfeature.ocr=true` 时含（未勾选模板不带模型）。权重不入仓：
  构建时从钉住 revision 的社区 NCNN 转换版
  `qefro/pp-OCRv5-6-ncnn`（apache-2.0；PP-OCRv6 small 无官方
  NCNN 版）下载到 Gradle user home、逐文件 SHA256 校验，适配
  blob 名（`in0/out0`）、rec 输出语义（去末层 Softmax，logits）
  与 keys 约定后写入 `assets/models/ocr/small/`，并附
  `model.json` 记录来源与哈希。`-Pautojs.ocr.fetch=false` 关下载，
  离线无缓存时构建明确报错。
- 模型校验（打包与运行时共用）：文件存在、param 与 bin 配对、
  输入尺寸/类别数与脚本 `labels` 一致、哈希与清单一致（内嵌时）。

## 6. HID transport 与勾选

| transport | 形态 | 典型场景 |
|---|---|---|
| `usb` | Ubuntu 主机 USB 直连手机，OTG/AOA 模拟键鼠/Digitizer，主控程序在主机侧 | 当前主形态，落点精度优先 |
| `network` | 手机脚本经 WebSocket 连主控（主控再驱动 USB HID） | 手机与服务器不在同一局域网、远程控制 |
| `ble` | 手机作 GATT 客户端连 BLE HID 盒 / 主控 `serve-ble`（NUS 服务，NDJSON 按 MTU 分片） | 无线近场、无 USB 线；配对真机验证待 biao 在场 |

transport 是勾选的子选项：只勾 `usb` 的包不含蓝牙权限与 BLE 代码路径
（代码裁剪粒度到 transport 为优化项，首版至少保证权限裁剪）。
脚本 API（`hidEvent` / `bleEvent`）不随 transport 变化。

构建落地（已实现）：模板构建把勾选传给 Gradle 属性
`-Pfeature.hid=true -Pfeature.hid.transports=ble,usb,network`（逗号分隔、
未知值/未勾 HID 时传 transports 均在配置期报错；不传 = ble+usb+network
三档默认全含；本体 app 风味恒含三档）。同一份选择驱动三处：
`app/src/featureTransports/AndroidManifest-{ble,usb,network}.xml` 片段
按 variant 注入（uses-feature + transport 权限）、未勾 ble 的 inrt
模板额外注入 `AndroidManifest-no-ble.xml` 用 `tools:node="remove"`
删掉基线 manifest 的全部蓝牙权限、`BuildConfig.FEATURE_HID_TRANSPORTS`
供运行时门禁——脚本 `hidEvent.init` 用未打包 transport 时返回
`HID_TRANSPORT_NOT_INCLUDED`，`features.hidTransports()` 可预检。
`INTERNET` 是基线权限（上游 http API 在用）不裁剪；`ACCESS_FINE_LOCATION`
同理保留。注意：未勾 ble 的模板同时失去上游蓝牙脚本 API 的权限，
需要蓝牙的脚本必须勾 ble。

## 7. 包体（8 模板矩阵实测 + 估算）

以下为量级估算，**不是实测值**；8 模板矩阵 CI
（`.github/workflows/feature-templates.yml`）每次运行把各模板 debug
APK 实测大小写入 job summary，回填本表时注明 debug/release 口径，
增量门禁待实测基线稳定后设置（见 STATUS.md）。估算口径：arm64-v8a、release、R8、
模型 FP16（YOLO 现有权重精度未确认，若为 FP32 则 bin 约翻倍）。

已实测（本体 app 风味、全勾、arm64-v8a，2026-12-21 CI 产物）：
OCR small 模型内嵌时 APK 54.57 MiB，未内嵌 OCR 模型时 42.88 MiB，
差值 11.69 MiB 即 OCR small assets 的压缩体积（det+rec+keys+model.json，
未压缩 14.87 MiB），落在下表 8–16 MB 估算内；
`libautojs_ncnn.so` 未压缩 10.79 MiB、APK 内压缩约 3.95 MiB
（下表 NCNN 估算按未压缩口径略低估，模板增量以矩阵 CI 的
debug APK 总大小为准）。YOLO 权重未内嵌（外置 42.55 MiB bin，
精度未确认），不在上述数字内。

已实测（8 模板矩阵 CI run 50950274109，提交 `3d57491`，2026-12-22，
inrt debug 包 `app-<模板>-debug.apk`，8/8 成功；含 OCR 模板内嵌
OCR small 模型，YOLO 权重外置不在内）：

| 模板 | debug 包体 | 相对 `none` 增量 |
|---|---|---|
| `none` | 30.17 MiB | — |
| `ocr` | 46.46 MiB | +16.29 MiB |
| `yolo` | 34.53 MiB | +4.36 MiB |
| `hid` | 30.22 MiB | +0.05 MiB |
| `ocr-yolo` | 46.48 MiB | +16.31 MiB |
| `ocr-hid` | 46.51 MiB | +16.34 MiB |
| `yolo-hid` | 34.58 MiB | +4.41 MiB |
| `ocr-yolo-hid` | 46.53 MiB | +16.36 MiB |

读数：HID 增量约 0.05 MiB（纯 Kotlin）；YOLO 增量约 4.36 MiB
（NCNN 运行时压缩后 + feature-yolo 代码，权重外置）；OCR 增量约
16.29 MiB（NCNN + OCR small 模型 assets 11.69 MiB + 代码）；
OCR+YOLO 共用一份 NCNN，全勾仅比只勾 OCR 多约 0.07 MiB。
debug 口径用于模板间相对比较，release 包体以正式构建实测为准。

| 增量项 | 估算增量 | 备注 |
|---|---|---|
| feature-api（桩，永远包含） | < 0.1 MB | 纯 Kotlin 接口/注册表 |
| NCNN 运行时（arm64，含 Vulkan） | 约 4–10 MB | OCR/YOLO 共用一份；裁剪算子/Vulkan 可再降 |
| feature-ocr 代码 | < 0.5 MB | 不含模型 |
| OCR 模型 tiny / small / medium | 约 3–6 / 8–16 / 20–40 MB | det+rec+keys，FP16 |
| feature-yolo 代码 | < 0.5 MB | 解码/NMS 纯 Kotlin |
| YOLOv8s 模型（FP16） | 约 22 MB | FP32 约 44 MB；n 档约 6 MB（FP16） |
| feature-hid（全部 transport） | < 1 MB | 纯 Kotlin，无模型 |
| 脚本与资源 | 按项目 | — |

示例组合（相对 `none` 模板的增量，模型内嵌）：

| 组合 | 估算增量 |
|---|---|
| 只勾 HID（usb） | < 1 MB |
| 只勾 YOLO（v8s FP16 内嵌） | 约 27–33 MB |
| 只勾 OCR（small 内嵌） | 约 13–27 MB |
| 全勾（OCR small + YOLO v8s + HID，模型内嵌） | 约 35–50 MB |
| 全勾但模型外置 | 约 5–12 MB |

减小包体的杠杆（按收益排序）：模型外置 > OCR 降档（small→tiny）>
YOLO 降档/量化 > NCNN 算子裁剪与关 Vulkan > 代码裁剪。
默认配置（OCR small、FP16 默认关、后端默认 cpu + YOLOv8s）即按
「性能较强、包体可控」取的均衡点。

## 8. 打包流程（目标形态）

1. 读 `project.json` → `ProjectFeaturesParser` 解析勾选与问题清单。
2. `FeatureScanner` 扫描全部脚本 → 预勾选建议与证据（文件:行号）；
   与用户勾选合并（只开不开关，`mergedWithSuggestion`）。
   若脚本用到未勾选功能，打包前强提示（可一键补勾或确认继续）。
   已落地：打包页常驻「功能勾选 (OCR / YOLO / HID)」区（支持的
   ABI/库下方），从 `project.json` 同步勾选、打包前写回，简单脚本
   不触发任何弹窗也能看到并调整勾选。打包前
   `FeaturePackagingPrecheck` 再做对照，缺勾选（含证据文件:行号）
   与配置问题弹提示、显示勾选模板与建议模板，弹窗内带勾选控件
   （按合并建议预勾、可手动调整，含取消勾选）；主按钮「应用勾选
   并继续」把明确勾选手术式写回 `project.json`（只替换 `features`
   值域、其余字节不变，非法 JSON 不写；写失败不阻塞打包），
   「按现状打包」保留常驻区/已配置勾选不变。扫描建议只作弹窗
   预勾，不再静默合并进最终勾选，用户明确取消勾选会被尊重。
3. 选模板：本体构建（`assemble` / `assembleApp*` / `packageApp*` /
   `assembleApkBuilderTemplateDistribution`，即 CI 的本体产物）默认
   `-Pfeature.*` 全开，`generateRuntimeKit` 产出的全功能 Runtime Kit
   经 generated-assets 任务在同一次构建内嵌进本体
   `assets/runtime-kit/`（依赖方向 app mergeAssets ← 内置任务 ←
   generateRuntimeKit ← assembleInrtRelease，无循环）；打包页
   `TemplateApkResolver` 优先内置模板，`BuiltInApkBuilder` 复用插件
   builder 实现同进程打包（含产物签名/身份校验），keystore 创建/校验
   同样同进程。仅当本体以
   `-Pautojs.apkBuilder.includeBuiltInTemplate=false` 精简构建时才回退
   外置插件。勾选与模板的覆盖关系由 `BuiltInTemplatePolicy` 判定
   （已配置勾选 ⊆ 模板才打包；超集按勾选裁剪并明示产出
   模板 id，见 §9，缺失明确报错）。
   CI 的 distribution 任务依赖 `verifyAppReleaseBuiltInTemplate`
   断言本体 APK 内含 `assets/runtime-kit/template.apk` 且
   `featureTemplateId` 与构建选择一致（默认 `ocr-yolo-hid`，并校验
   NCNN 库与 OCR 模型在模板内）。纯模板构建（`assembleInrt*`、单独
   `generateRuntimeKit`、8 模板矩阵显式传参）默认仍为 `none` 模板，
   inrt-slim 包体预算只量 `none` 模板：全功能模板被 size gate 显式
   SKIP 并打印原因，`--update` 拒绝用全功能模板改写基线。
   模板按 ABI 分包瘦身：AGP ABI split 共用同一份 assets，构建用
   APK artifact transform（`SlimBuiltInTemplateAbiTask`）把每个 split
   本体内嵌的普通/混淆模板裁到本 ABI 的 native 库（NCNN、语燕等），
   同步 runtime-kit 元数据（模板哈希/体积、supportedAbis、native
   清单哈希），zipalign 后按原签名配置重签；universal 本体保留四
   ABI 模板。split 本体打包出的独立 APK 只带宿主 ABI，`project.json`
   选了模板没有的目标 ABI 时 builder 明确报错（改用 universal 本体
   或对应 ABI 本体），不静默产出缺 native 库的包。AAB bundle 内仍是
   universal 模板（单 base module 无法按 ABI 分 assets）。
4. 注入脚本；`embedModel` 时注入模型并写校验清单；改包名/应用名/图标；
   按 §4 校验最终 Manifest 权限与勾选一致（多权限即失败）。
5. 签名输出单个 APK；记录模板 id、勾选、模型哈希到打包日志，
   便于复现与排障。

## 9. 全功能模板按勾选裁剪（打包时）

本体只内置全功能模板（§3），外置插件的模板也可能含多于勾选的
功能，因此裁剪发生在**打包时**、由 builder
（`RemoteApkLightweightBuilder`，本体同进程与外置插件共用同一份
实现）对解包后的模板执行，之后走既有重打包（对齐）+ 签名流程，
不改签名/对齐方式。勾选来源是打包页常驻勾选区/预检弹窗写回的
已配置选择（`project.json` 的 `features`，即
`FeaturePackagingPrecheck.configured`；脚本扫描建议只作弹窗预勾），
经请求 extras 的 `featureSelectionJson`（`features` 对象 JSON）
传给 builder；旧版外置插件忽略未知 extras、按原模板打包，不破坏
远程打包协议。builder 同时把同一勾选写回产出包的
`assets/project/project.json`（请求配置的序列化不带 `features`
对象，不写回则运行时无从门控、HID preset 也会丢）。

裁剪清单（模块 → 文件/声明映射，纯逻辑
`FeatureTemplatePruning.plan`，16 组合单测覆盖）：

| 未勾选 | 删除 |
|---|---|
| OCR 且 YOLO（两者都未勾） | `lib/<abi>/libautojs_ncnn.so`（所有 ABI，OCR/YOLO 共用一份） |
| OCR（只勾 YOLO 也删） | `assets/models/ocr/` 整目录（det/rec/keys/model.json） |
| 只勾 OCR | 保留 NCNN + OCR 模型；YOLO 无内置资产（权重外置/项目自带），体积与全勾接近 |
| HID | 蓝牙权限 `BLUETOOTH_SCAN/CONNECT/ADVERTISE` + 旧 `BLUETOOTH/BLUETOOTH_ADMIN`、`uses-feature android.hardware.bluetooth_le`、组件 `HidConnectionActivity` 与 USB accessory receiver `HidAccessoryReceiver` |
| HID 勾了但不含 `ble` transport | 同上删蓝牙权限与 uses-feature（与模板矩阵「无 ble 无蓝牙权限」一致），保留 HID 组件 |
| 云控 | 组件 `CloudService`（前台服务）、`CloudBootReceiver`（开机广播）、`CloudSettingsActivity`；前台服务/开机/唤醒锁等权限与基线共享不删（同 `INTERNET` 规则），删组件后包不可被远程控制、不会自启连接 |

例外与边界：

- 项目在 `project.json` 的 `permissions` 里**自己声明**的蓝牙权限
  不删（脚本可能用上游蓝牙 API 而不勾 HID）；`INTERNET` 等通用
  权限从不在删除清单里。
- 未勾选功能的 dex 代码保留（HID 约 0.05 MiB、OCR 约 0.26 MiB、
  YOLO 约 0.02 MiB，见 §7 增量拆解），这是裁剪包与精确模板的
  全部体积差；代码裁剪到模块粒度不在本节范围。
- 裁剪在注入项目文件之前执行，项目自带文件（含放在
  `assets/project/` 下的自带模型）永不被裁。
- `embedModel: false` 时 OCR 模型仍随模板内嵌（裁剪只按勾选，
  不按内嵌开关），与 §5 的内嵌/外置选择正交，后续再细化。

运行时门控（只删文件不够：模板 dex 里
`BuildConfig.FEATURE_OCR/YOLO/HID/CLOUD` 全开）：打包应用运行时读
`assets/project/project.json` 的 `features` 勾选，与 BuildConfig
取交集注册（`FeatureGate` + `FeatureAppWiring`），HID transport
同样取交集。未勾选功能不注册 provider，`features.isAvailable`
为 false，调用抛 `FEATURE_NOT_INCLUDED`，不会因缺 so/模型崩溃。
本体开发模式没有打包 `project.json`、不记录勾选，门控不生效、
全开；旧 builder 用精确模板打的包（无 `features` 键）同理只看
BuildConfig。`features` 键存在但全关 = 都不勾，四功能全关。

8 组合预期体积（debug 口径估算：全功能模板 46.53 MiB 减去被裁
部分的 APK 内压缩体积——OCR 模型约 11.69 MiB、NCNN 约 4.34 MiB，
见 §7；未计项目脚本与签名差异，真机/CI 实测后回填）：

| 勾选（产出模板 id） | 裁掉 | 预期包体 | 精确模板实测（§7） |
|---|---|---|---|
| `none` | NCNN + OCR 模型 + 蓝牙/HID 组件 | 约 30.50 MiB | 30.17 MiB |
| `ocr` | 蓝牙/HID 组件 | 约 46.53 MiB | 46.46 MiB |
| `yolo` | OCR 模型 + 蓝牙/HID 组件 | 约 34.84 MiB | 34.53 MiB |
| `hid` | NCNN + OCR 模型 | 约 30.50 MiB | 30.22 MiB |
| `ocr-yolo` | 蓝牙/HID 组件 | 约 46.53 MiB | 46.48 MiB |
| `ocr-hid` | 无（蓝牙保留） | 约 46.53 MiB | 46.51 MiB |
| `yolo-hid` | OCR 模型 | 约 34.84 MiB | 34.58 MiB |
| `ocr-yolo-hid` | 无 | 46.53 MiB | 46.53 MiB |

成功提示：勾选子集时成功弹窗明示「已按勾选裁剪 + 产出模板
id」，不再是超集警告；全勾（或与模板恰好一致）无提示。

## 10. 验收（打包相关）

- 只勾 YOLO：含 YOLO 代码与模型，不含 OCR 模型与蓝牙权限，
  独立安装可检出示例类别。
- 全勾：OCR/YOLO/HID 示例离线可运行。
- 都不勾：调用三接口抛 `FEATURE_NOT_INCLUDED`，包体最小，无蓝牙权限。
- 只勾 HID（usb/network）：无蓝牙权限；含 ble 时有蓝牙权限，蓝牙配对/注入真机验收待 biao 在场。
- 16 模板 CI 构建全绿（云控加入后待扩矩阵），包体增量与权限清单自动校验并回填 §7。
- 本体不装外置插件即可打包：真机装本体（CI 本体产物）→ 打包页选项目
  点打包不再报模板不可用 → 产出 APK 安装运行；全勾项目 OCR/YOLO/HID
  可用，只勾子集时成功弹窗明示已按勾选裁剪与产出模板 id，产出包
  体积接近 §9 预期、未勾选调用抛 `FEATURE_NOT_INCLUDED`、未勾 HID
  的包无蓝牙权限。

## 11. 减少特征：R8 混淆模板（antifingerprint）

打包页「功能勾选」下方常驻「减少特征」区，勾选「混淆类名
(R8 模板)」后，打包改用 R8 混淆过的 inrt 模板
（`template-obfuscated.apk`，与明文 `template.apk` 并列内置于
Runtime Kit universal 包），activity/service 等类名不再是可读的
AutoJs6 名字。默认关；配置写入 project.json（手写同样生效）：

```json
"antifingerprint": { "obfuscatedTemplate": true }
```

- 包名、签名、版本号是使用者手动设置的身份字段，永不随机、
  不改动；混淆只动内部类名。资源名、assets 路径、native 库名
  不变（设计稿 PACKAGING-ANTIFINGERPRINT-DESIGN.md）。
- 本体（app 风味）不混淆；只有 inrt 模板的
  `releaseObfuscated` buildType 开 R8（minify + 混淆，资源不
  收缩），keep 规则在 `app/proguard-rules-obfuscated.pro`。
- 功能勾选裁剪对混淆模板同样生效；builder 按类名匹配删除的
  少数组件（HID 两个组件、外部入口、Tile、输入法服务、Node
  服务）在 keep 规则中保留原名，否则裁剪/改名会静默失效。
- 脚本按类名引用 AutoJs6 类（`importClass` 等）在混淆包中
  无法解析；脚本 API（ocr/yolov8Api/hidEvent/ime 等全局对象与
  方法名）由 keep 规则保住。
- 开关开启但 Runtime Kit 无混淆模板（旧本体/旧插件）时打包
  直接报错，不静默回退明文模板。产出包的 project.json 不保留
  `antifingerprint` 字段（不自曝）；源 project.json 保留。
- 所有混淆包共用同一套混淆名（构建期 R8），不是每次打包
  随机；这是特征收敛，不是反逆向/加固，脚本源码仍在包内。
