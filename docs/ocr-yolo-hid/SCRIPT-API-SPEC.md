# 脚本 API 规范（OCR / YOLO / HID / IME / 云控 / features）

> 状态：正式版。2026-12-23 按分支 `feature/ocr-yolo-hid` 的实现逐方法核对
> （参数名/类型/默认值/返回值/错误码），与实现不一致处在文末「已知不一致」
> 列明，不以文档掩盖实现现状。
> 示例见 `examples/ocr-yolo-hid/`，类型声明见 `types/autojs6-extensions.d.ts`，
> 输入法专题见 [IME.md](IME.md)，打包勾选见 [PACKAGING.md](PACKAGING.md)。
> 验证状态：OCR、YOLO、HID `network`/`usb`、IME 已真机验证；
> HID `ble` 代码+单测完成，真机配对/注入待人在场验证。
> 云控一期（§6）为新增实现，代码+单测完成，真机/中控联调待验证。

## 1. 总体规范

### 1.1 模块对象

| 功能 | 全局对象 | 形态 | 打包勾选 |
|---|---|---|---|
| OCR（新增） | `ocr.newOcr()` | 多实例 | OCR |
| OCR（上游既有） | `ocr(...)` / `ocr.recognizeText` 等 | 见 §2.4 | 无（插件引擎另行） |
| YOLO | `yolov8Api` | `newYolov8()` 多实例 | YOLO |
| HID（统一） | `hidEvent` | 单例连接（与设置页共享会话） | HID |
| 蓝牙 HID（兼容别名） | `bleEvent` | 单例，强制 BLE transport | HID |
| 功能预检 | `features` | `isAvailable()` / `hidTransports()` | 无 |
| 输入法 | `ime` | 单例，脚本模式不弹键盘直输 | 无（默认内置） |
| 云控 | `cloud` | 任务上下文（仅云控任务内可用） | 云控 |

- 全局对象永远存在。未勾选对应功能时，**入口调用**抛
  `FEATURE_NOT_INCLUDED`（`ocr.newOcr()`、`yolov8Api.newYolov8()` /
  `yolov8Api.getDefaultConfig()`、`hidEvent.init(...)` 及
  `initUsbDevice*`、`bleEvent.startConnect(...)`）；已连接后的动作方法
  不抛此错，未连接时返回 `false` + `HID_NOT_CONNECTED`。
- 本体开发与打包独立 APK 使用同一套 API；区别只在功能是否被打进包体
  （含超集模板按勾选裁剪，见 PACKAGING.md §9）。
- 所有配置都在脚本端传参；`model.json` 只作打包校验与默认值，不替代脚本参数。
- 坐标均为屏幕/图片像素坐标（原图坐标系，region 偏移已计入）。

### 1.2 生命周期与返回约定

```javascript
let instance = ocr.newOcr();          // 1. 创建实例（HID 为单例连接）
let ok = instance.initOcr(config);    // 2. 初始化，返回 boolean
if (!ok) { log(instance.getErrorMsg()); }
let result = instance.ocrImage(img);  // 3. 调用
instance.releaseAll();                // 4. 释放；脚本退出时自动兜底
```

| 场景 | 返回 |
|---|---|
| 初始化 / 动作执行 | `boolean`，失败原因用 `getErrorMsg()` 查询 |
| OCR / YOLO 识别 | 结构化数组 `Array<Object>`，失败/无结果均返回 `[]`（靠 `getErrorMsg()` 区分） |
| 错误查询 | `string \| null`，`null` 表示最近一次调用无错误（个别保留情形见文末清单） |

- 初始化只在脚本开头做一次；重复 `initOcr` / `initYoloModel` 会先释放旧模型，
  新初始化失败时实例处于未初始化状态（不会半加载）。
- 脚本停止时运行时自动释放 OCR/YOLO 实例、HID `stopAll` 并关闭脚本自有连接
  （设置页发起的连接保留）、恢复 IME 正常模式；文档仍要求显式释放。
- 错误信息以稳定前缀开头（如 `OCR_MODEL_NOT_FOUND: ...`），脚本可按前缀判断，
  不要匹配完整文案。

### 1.3 功能预检：`features`

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `features.isAvailable(feature)` | `feature: string`，`"ocr" \| "yolo" \| "hid" \| "cloud"`（小写，大小写敏感） | `boolean` | 未知字符串返回 `false`，不抛错。打包未勾选或被裁剪时为 `false` |
| `features.hidTransports()` | 无 | `string[]` | 本包实际打包的 HID 通道，固定顺序 `["ble","usb","network"]` 的子集；HID 未打包时 `[]`。`init` 用未打包通道返回 `false` + `HID_TRANSPORT_NOT_INCLUDED` |

## 2. OCR：`ocr.newOcr()`

默认引擎 PP-OCRv6 small + NCNN（与 YOLO 共用一份 NCNN 运行时），模型已打包进
assets，脚本不用传模型路径；自备模型用 `modelsDir` 覆盖。

### 2.1 实例方法

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `ocr.newOcr()` | 无 | 实例 | 未勾选 OCR 抛 `FEATURE_NOT_INCLUDED` |
| `initOcr()` / `initOcr(config)` | `config?: object`，见 §2.2；不传/`null` 用默认配置 | `boolean` | 配置类型不对返回 `false` + `OCR_INVALID_CONFIG` |
| `ocrBitmap(image, timeout?, extra?)` | `image`：Bitmap 或 `images.captureScreen()`/`images.read()` 结果；`timeout?: number` 毫秒，默认 `20000`，`<=0` 不限时；`extra?: object` 见 §2.3 | 结果数组 | 超时返回已识别的部分结果 + `OCR_TIMEOUT` |
| `ocrImage(image, timeout?, extra?)` | 同上 | 结果数组 | `ocrBitmap` 别名，两者入参完全一致 |
| `isInitialized()` | 无 | `boolean` | det+rec 均已加载为 `true` |
| `getErrorMsg()` | 无 | `string \| null` | 最近一次错误 |
| `releaseAll()` | 无 | `boolean`（恒 `true`） | 释放 det+rec，可重复调用 |
| `release()` | 无 | `boolean`（恒 `true`） | `releaseAll` 别名（与 YOLO 拼写对称） |

结果项：`{ label: string, confidence: number, x, y, width, height, center: {x, y} }`，
`x/y` 为左上角（原图像素），`center` 可直接用于点击。低于 `dropScore`
（或 `extra.minConfidence`）的结果被丢弃，空文本不返回。

### 2.2 `initOcr` 配置字段

未知字段忽略；snake_case 别名（如 `num_thread`、`models_dir`）亦可。

| 字段 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `type` | string | `"paddleOcrNcnnV6"` | 仅支持此值，其余 `OCR_INVALID_CONFIG` |
| `modelTier` | `"tiny"\|"small"\|"medium"` | `"small"` | 内置模型档位（`assets/models/ocr/<tier>/`）；非法值静默回退 `small` |
| `numThread` | number | `2` | NCNN CPU 线程数，须 1..16 |
| `padding` | number | `32` | 图像外接白框像素，须 0..256；结果坐标已还原 |
| `maxSideLen` | number | `768` | 长边缩放上限，`0` 不缩放，非 0 须 ≥32 |
| `backend` | `"auto"\|"cpu"\|"vulkan"` | 见注 | 真机定版口径为 `"cpu"`（Vulkan opt-in） |
| `useFp16` | boolean | `false` | FP16 默认关（部分设备乱码/NaN），真机验证后再开 |
| `modelsDir` | string | 无 | 外部模型目录，内含 `<detName>.ncnn.param/.bin`、`<recName>.ncnn.param/.bin`、keys 文件；给了就不用内置模型 |
| `detName` / `recName` / `keysName` | string | `"det"` / `"rec"` / `"keys.txt"` | 模型基名/字典文件名；keys 缺失时回退找 `keys.txt`、`dict.txt` |
| `detThreshold` | number | `0.2` | DBNet 二值化阈值，0..1 |
| `boxThreshold` | number | `0.45` | 框内平均概率下限，0..1 |
| `unclipRatio` | number | `1.4` | 扩框比，1..3 |
| `dropScore` | number | `0.5` | 结果置信度下限，0..1，可被 `extra.minConfidence` 覆盖 |
| `recHeight` / `recMaxWidth` | number | `48` / `1600` | 识别输入高/宽上限 |
| `recOutputIsProbability` | boolean | `false` | rec 模型末层已带 softmax 时设 `true`（只影响置信度） |
| `detInputName`/`detOutputName`/`recInputName`/`recOutputName` | string | `"in0"`/`"out0"` | NCNN blob 名，自备转换模型不同时覆盖 |

> 注（backend 默认值）：`OcrConfig` 的字段默认是 `"cpu"`，但脚本传参解析时
> 未传/非法 `backend` 实际回退 `"auto"`。即 `initOcr()`、`initOcr({})`
> 当前走 auto，与真机定版口径不一致（文末清单第 1 条）；脚本应显式传
> `"backend": "cpu"`，示例均已显式传。

### 2.3 `extra` 字段

| 字段 | 类型 | 说明 |
|---|---|---|
| `region` | `{x, y, width, height}` | 只识别该区域（原图像素，自动裁剪到图内）；结果坐标已加回偏移。区域完全在图外返回 `[]` + `OCR_INVALID_REGION`；形状不对（如缺字段）当前静默忽略、按全图识别 |
| `minConfidence` | number | 本次调用的置信度下限，覆盖 `dropScore` |

`extra` 本身不是对象时返回 `[]` + `OCR_INVALID_EXTRA`。

### 2.4 上游既有 `ocr` 表面（与新增功能无关，勿混淆）

`ocr` 全局同时承载上游 OCR 插件体系（ML Kit / Paddle / Rapid 插件引擎），
与 §2.1 的 NCNN 实例互不影响，也不要求勾选 OCR 功能：

| 方法 | 签名 | 返回 |
|---|---|---|
| `ocr(input?, optionsOrRegion?)` | 模块调用，等同 `recognizeText` | `string[]` |
| `ocr.recognizeText(input?, optionsOrRegion?)` | `input`：图片对象/路径，缺省截当前屏；第二参 options 对象或 region | `string[]`（纯文本行） |
| `ocr.detect(input?, optionsOrRegion?)` | 同上 | 上游 `OcrResult[]`（含 bounds 等，字段与 §2.1 不同） |
| `ocr.summary()` | 无参 | `string`（当前/可选引擎摘要） |
| `ocr.tap(mode)` / `ocr.mode` | `mode`：`"mlkit"\|"paddle"\|"rapid"\|"auto"\|""`（不区分大小写）或引擎模块对象；`""`/nullish 为自动 | 无/`string` |

新脚本优先用 `ocr.newOcr()`（单机内置、打包可勾选）；上游表面细节以
AutoJs6 上游文档为准。

### 2.5 OCR 错误码

`FEATURE_NOT_INCLUDED`（抛错）、`OCR_INVALID_CONFIG`、`OCR_INVALID_IMAGE`、
`OCR_INVALID_EXTRA`、`OCR_INVALID_REGION`、`OCR_NOT_INITIALIZED`、
`OCR_MODEL_DIR_NOT_FOUND`、`OCR_MODEL_DIR_REQUIRED`、`OCR_MODEL_NOT_INCLUDED`
（内置模型未打包且未给 `modelsDir`）、`OCR_MODEL_NOT_FOUND`、`OCR_MODEL_EMPTY`、
`OCR_MODEL_INVALID`（param 非 NCNN 文本格式）、`OCR_MODEL_UNREADABLE`、
`OCR_MODEL_EXTRACT_FAILED`、`OCR_KEYS_NOT_FOUND`、`OCR_KEYS_INVALID`、
`OCR_DET_LOAD_FAILED`、`OCR_REC_LOAD_FAILED`、`OCR_MODEL_LOAD_FAILED`、
`OCR_DET_FAILED`、`OCR_REC_FAILED`、`OCR_REC_OUTPUT_SHAPE`、
`OCR_INFERENCE_FAILED`、`OCR_TIMEOUT`（返回部分结果）。

### 2.6 完整示例

见 `examples/ocr-yolo-hid/ocr.js`（预检 → 初始化 → 截屏 → 识别 → 释放）。

## 3. YOLO：`yolov8Api`

首版兼容自备 YOLOv8s/YOLO11 NCNN 权重（`param`+`bin`，权重不内置）；
类别、阈值全部脚本端传参，`labels` 顺序与个数必须与训练一致
（个数不符时首次检测返回 `[]` 并在错误信息中写明期望通道数 `4 + labels.length`）。

### 3.1 全局与实例方法

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `yolov8Api.newYolov8()` | 无 | 实例 | 未勾选 YOLO 抛 `FEATURE_NOT_INCLUDED` |
| `yolov8Api.getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold, bindCpu, useVulkan, labels)` | 见 §3.2；`useVulkan` 此入口仅收整数 `0/1` | 配置对象（7 个字段） | 未勾选抛 `FEATURE_NOT_INCLUDED`；不含 `num_thread`/`preprocess`/`channelOrder`，需要时手动加字段 |
| `yolov8Api.getLastRawStats()` | 无 | `string` | 最近创建实例的原始输出诊断；无实例/未检测过为 `""` |
| 实例 `getDefaultConfig(...)` | 同上，但 `useVulkan` 另收 `"auto"`/`true`/`false`/`"cpu"`/`"vulkan"` | 配置对象（另含 `num_thread: 4`、`preprocess: "letterbox"`、`channelOrder: "rgb"`） | 推荐用实例版；参数缺失/类型不对时逐项回退默认值（`yolov8s-640`/640/0.25/0.35/`"ALL"`/关） |
| 实例 `initYoloModel(config, paramPath, binPath)` | `config`：上面返回的对象（可改字段，见 §3.2）；路径为 NCNN param/bin 文件路径，空缺时回退 `config.paramPath`/`config.binPath`；相对路径按脚本工作目录（项目目录）解析，权重放项目 `models/` 时写 `models/model.ncnn.param` 即可，本体调试与打包独立 APK 同一写法；绝对路径原样使用 | `boolean` | 校验：inputSize 为 32 倍数、阈值 0..1、labels 非空无重复、文件存在非空、param 魔数 `7767517` |
| 实例 `initYoloModel(config, paramPath, binPath, expectedParamSha256, expectedBinSha256)` | 另加可选 SHA-256 期望值（`null` 跳过） | `boolean` | 校验模型文件完整性 |
| 实例 `detectBitmap(image, labels?)` | `image`：Bitmap 或 `images` 结果；`labels?: string[]` 只保留这些类别，缺省/`[]` 全部返回 | 结果数组 | 未初始化/失败返回 `[]` + `getErrorMsg()`；过滤名写错只会得到 `[]`，不报错 |
| 实例 `detectImage(image, labels?)` | 同上 | 结果数组 | `detectBitmap` 别名 |
| 实例 `getLastRawStats()` | 无 | `string` | 最近一次原始输出诊断（shape/逐通道范围/top-5 分数）；检出为 0 时先看它 |
| 实例 `isInitialized()` | 无 | `boolean` | 模型已加载为 `true` |
| 实例 `getErrorMsg()` | 无 | `string \| null` | 最近一次错误 |
| 实例 `release()` / `releaseAll()` | 无 | `boolean`（恒 `true`） | 释放模型，可重复调用；两者互为别名 |

结果项：`{ name, label, classId, confidence, left, top, right, bottom, width, height, center: {x, y} }`，
坐标为原图像素（浮点）；`label` 是 `name` 的别名，`width/height` 为框宽高。
结果按置信度降序，已做同类 NMS。类分数明显越出 0..1（导出剥离 sigmoid）时
自动做 sigmoid 变换。

### 3.2 配置对象字段

`getDefaultConfig` 返回的对象可直接改字段再传 `initYoloModel`；
解析时 snake_case/旧拼写（`imgsz`、`box_thr`、`obj_names`、`useVulkanCompute`、
`backend` 等）亦可，但新脚本用下表规范名。

| 字段 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `modelName` | string | `"yolov8s-640"` | 模型标识（仅记录，不决定加载） |
| `inputSize` | number | `640` | 训练 `imgsz`，须为 32 的倍数 |
| `confThreshold` | number | `0.25` | 置信度阈值，0..1 |
| `iouThreshold` | number | `0.35` | IoU/NMS 阈值，0..1 |
| `bindCpu` | `"ALL"\|"BIG"\|"LITTLE"` | `"ALL"` | CPU 绑核；非法值回退 `ALL` |
| `useVulkan` | `0 \| 1 \| "auto"` | `0` | `1` Vulkan、`0` CPU、`"auto"` 自动（实例版生成；全局版仅 0/1） |
| `labels` | `string[]` | 无默认，必填 | 类别名，顺序与个数须与训练一致 |
| `num_thread` | number | `4`（实例版生成） | NCNN 线程数，须 1..16 |
| `preprocess` | `"letterbox"\|"stretch"` | `"letterbox"` | 保比例+灰边 / 直接拉伸；检出为 0 且怀疑训练口径不同时切换对比 |
| `channelOrder` | `"rgb"\|"bgr"` | `"rgb"` | 通道序 |

### 3.3 YOLO 错误

包装层：`FEATURE_NOT_INCLUDED`（抛错）、`YOLO_INVALID_CONFIG`、
`YOLO_INVALID_MODEL_PATH`、`YOLO_INVALID_IMAGE`。
引擎层错误为可读英文文案（无稳定前缀），包括：未初始化、Bitmap 已回收、
配置校验失败（inputSize/阈值/线程数/labels）、模型文件不存在/为空、
SHA-256 不符、param 非文本 NCNN 格式、native 加载失败、
输出 shape 与 `4 + labels.length` 不符、推理失败。
脚本判断成败用返回值 + `getErrorMsg()` 是否为 `null`，不要匹配文案。

### 3.4 完整示例

见 `examples/ocr-yolo-hid/yolo.js`（含 dets=0 时打印 `getLastRawStats()`）。

## 4. HID：`hidEvent` / `bleEvent`

统一入口 `hidEvent`，用 `transport` 区分通道，后面的动作代码完全不用动：

| `transport` | 形态 | 主控端 |
|---|---|---|
| `"network"` | 手机经 WebSocket 连主控 | `python3 cli.py serve-backend`（WS :8765，面板 token） |
| `"usb"` | Ubuntu 主机 USB 直连，accessory 数据通道 | 主控激活配件模式 + `serve-usb`/后台 USB 通道；手机点授权弹窗 |
| `"ble"` | 手机作 GATT 客户端连 BLE HID 盒/主控 | `python3 cli.py serve-ble` |

连接是进程级单例：脚本 `init` 与抽屉「HID 连接」页共享同一会话。
已连接时再 `init` 同一 transport 直接返回 `true`（新配置被忽略，
改地址/token 先 `close()`）；换 transport 返回 `false` +
`HID_TRANSPORT_CONFLICT`。所有动作同步等待主控 ACK（默认 5 秒，
长手势按时长延长）；断线期间命令直接失败、绝不排队重放。

### 4.1 `init` 配置字段

配置合并优先级：脚本参数 > 抽屉「HID 连接」用户设置 > 打包预设 > 内置默认。
脚本里写空字符串的字段视为未写、继续向下合并（故 `token: ""` 不会清掉
设置里保存的 token）。

| 字段 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `transport` | `"ble"\|"usb"\|"network"` | 设置/预设，无则 `"usb"` | 通道；大小写不敏感 |
| `centerUrl` | string | 设置/预设 | `network` 主控地址，`ws://` 或 `wss://`（`http/https` 亦映射）；token 不要放 URL 里 |
| `token` | string | 设置/预设 | 面板 WS token（默认生成并持久化，面板关了 token 才可空）；经 `Authorization: Bearer` 头发送 |
| `deviceName` | string | `""`（= 默认名 `autojs-hid-ble`） | `ble` 广播名或 MAC 地址（MAC 跳过扫描） |
| `timeout` | number（毫秒） | `15000` | 连接超时；network 钳制 1000..60000，usb/ble 下限 1000 |
| `autoReconnect` | boolean | `true` | 已建立连接断开后自动重连（network/ble）；首次连接失败不重试 |
| `offsetX` / `offsetY` | number（像素） | 持久化的 `setOffset` 值 | 坐标微调，见 `setOffset` |
| `screenWidth` / `screenHeight` / `orientation` | number | 自动上报真实分辨率/旋转 | 一般不要传；传了宽高仍自动补密度/状态栏/导航栏几何 |
| `deviceId` | string | 自动生成设备标识 | 一般不要传 |

### 4.2 `hidEvent` 方法

| 分类 | 方法 | 参数/返回 | 说明 |
|---|---|---|---|
| 连接 | `init()` | 无参用设置/预设 → `boolean` | 未勾选 HID 抛 `FEATURE_NOT_INCLUDED` |
| 连接 | `init(config)` | `config: object`（§4.1）→ `boolean` | 同上 |
| 连接 | `isConnected()` | → `boolean` | 发现底层已断开时会清会话并记录断线原因 |
| 连接 | `close()` | → `boolean` | 先尽力 `stopAll` 再断开；未连接时返回 `true` |
| 连接 | `getErrorMsg()` | → `string \| null` | 最近一次错误 |
| 连接 | `setOffset(offsetX, offsetY)` | 像素偏移 → `boolean` | 持久化、连接中立即生效、未连接下次 hello 携带；`setOffset(0, 0)` 清除 |
| 触摸 | `clickPoint(x, y)` | → `boolean` | 单击 |
| 触摸 | `doubleClickPoint(x, y)` | → `boolean` | 双击 |
| 触摸 | `press(x, y, delayMs)` | 长按毫秒 → `boolean` | |
| 触摸 | `swipe(x1, y1, x2, y2, durationMs)` | → `boolean` | |
| 触摸 | `multiTouch(points, timeoutMs)` | 见下 → `boolean` | 空数组 `HID_INVALID_ARGUMENT` |
| 触摸 | `touchDown(x, y)` / `touchMove(x, y)` / `touchUp(x, y)` | → `boolean` | 单指按下/移动/抬起，须配对，异常时 `stopAll()` |
| 系统键 | `home()` / `back()` / `recents()` / `openNotification()` | → `boolean` | |
| 键盘 | `keyPress(modifier, keyCode)` | `modifier: string`（`""`/`"ctrl"`/`"ctrl+shift"` 等），`keyCode: number` 为 HID keyboard usage id → `boolean` | 不是 Android KeyEvent 码（那是 `ime.pressKey`） |
| 键盘 | `keyPressChar(modifier, char)` | `char: string` 单字符 → `boolean` | 空字符串 `HID_INVALID_ARGUMENT`；多字符原样下发、由主控决定 |
| 安全 | `stopAll()` | → `boolean` | 释放全部触摸点与按键；未连接返回 `false` + `HID_NOT_CONNECTED` |

`multiTouch` 点位：`{ action, x, y, pointer, delay }`，`action` 0 按下 /
1 弹起 / 2 移动，`pointer` 手指编号从 1 起，`delay` 该动作延迟毫秒；
缺字段默认 `action=0, x=0, y=0, pointer=1, delay=0`。坐标/时长不做
手机端范围校验，越界由主控报错（`HID_SERVER_ERROR`）。

兼容别名（内部映射统一实现，新脚本优先用上面的规范名）：

| 方法 | 说明 |
|---|---|
| `setHidCenter(url)` → `boolean`（恒 `true`） | 记住 network 主控地址，供 `initUsbDevice()` 用 |
| `initUsbDevice()` → `boolean` | 旧式 network 初始化：用 `setHidCenter` 的地址连接。**不走设置合并**：token 为空、timeout 固定 15000；面板 token 开着时会 401。未先 `setHidCenter` 返回 `HID_INVALID_URL` |
| `closeUsbDevice()` → `boolean` | 等同 `close()` |
| `initUsbDeviceByUsb()` → `boolean` | 强制 usb 通道连接（不走设置合并，timeout 固定 15000） |
| `clickPointByUsb(x, y)` / `doubleClickPointByUsb(x, y)` / `pressByUsb(x, y, delayMs)` / `swipeByUsb(x1, y1, x2, y2, durationMs)` / `multiTouchByUsb(points, timeoutMs)` / `homeByUsb()` / `backByUsb()` / `recentAppsByUsb()`（= `recents`）/ `openNotificationByUsb()` | 仅当当前连接是 usb 通道时可用，否则 `false` + `HID_NOT_CONNECTED` |

### 4.3 `bleEvent` 方法（蓝牙兼容别名）

与 `hidEvent` 共享同一连接槽，强制 `transport="ble"`。表面比 `hidEvent` 小：
**没有** `setOffset`、`setHidCenter`、`*ByUsb` 系列，`init` 无无参版且
不走设置合并（配置字段同 §4.1 的 ble 相关项）。

| 方法 | 参数/返回 | 说明 |
|---|---|---|
| `startConnect(deviceName, autoReconnect, timeoutMs)` | → `boolean` | 未勾选 HID 抛 `FEATURE_NOT_INCLUDED`；`deviceName` 空用默认名 |
| `stopConnect()` | → `boolean` | 等同 `close()` |
| `init(config)` | → `boolean` | transport 被强制为 ble |
| `isConnected()` / `getErrorMsg()` / `close()` | 同 hidEvent | |
| `clickPoint` / `doubleClickPoint` / `press` / `swipe` / `multiTouch` / `touchDown` / `touchMove` / `touchUp` / `home` / `back` / `recents` / `openNotification` / `keyPress` / `keyPressChar` / `stopAll` | 参数同 hidEvent 同名方法 | 动作作用于当前共享连接（不限 ble） |
| `doubleClick(x, y, intervalMs)` | → `boolean` | 旧式双击；`intervalMs` 当前被忽略 |

### 4.4 HID 错误码

通用：`FEATURE_NOT_INCLUDED`（抛错）、`FEATURE_PROVIDER_MISSING`（构建接线错误）、
`HID_NOT_CONNECTED`、`HID_TRANSPORT_NOT_INCLUDED`、`HID_TRANSPORT_CONFLICT`、
`HID_INVALID_TRANSPORT`、`HID_INVALID_ARGUMENT`、`HID_ACK_TIMEOUT`
（命令可能已在主控执行，不确定时先 `stopAll()`）、`HID_SERVER_ERROR`
（主控 `ok:false` 的 error 原样带出）、`HID_CONNECTION_LOST`、
`HID_SEND_FAILED`、`HID_PROTOCOL_ERROR`、`HID_HELLO_FAILED`、
`HID_USB_NOT_IMPLEMENTED` / `HID_BLE_NOT_IMPLEMENTED`（该构建未接线对应通道）。
network：`HID_INVALID_URL`、`HID_HOST_NOT_FOUND`、`HID_CONNECT_REFUSED`、
`HID_CONNECT_TIMEOUT`、`HID_CONNECT_FAILED`、`HID_HANDSHAKE_FAILED`
（含 401/403 提示查 token）、`HID_TLS_FAILED`、`HID_HEARTBEAT_TIMEOUT`、
`HID_RECONNECTING` / `HID_RECONNECT_FAILED`。
usb：`HID_USB_NOT_FOUND`（无 accessory/身份不符）、`HID_USB_UNSUPPORTED`、
`HID_USB_PERMISSION_DENIED` / `HID_USB_PERMISSION_TIMEOUT`（授权弹窗）、
`HID_USB_OPEN_FAILED`、`HID_USB_HELLO_FAILED`、`HID_USB_SEND_FAILED`。
ble：`HID_BLE_UNSUPPORTED`、`HID_BLE_DISABLED`、`HID_BLE_PERMISSION_DENIED`、
`HID_BLE_NOT_FOUND`、`HID_BLE_PAIRING_REQUIRED`、`HID_BLE_CONNECT_FAILED`、
`HID_BLE_SERVICE_NOT_FOUND`、`HID_BLE_OPEN_FAILED`、`HID_BLE_HELLO_FAILED`、
`HID_BLE_SEND_FAILED`、`HID_BLE_TIMEOUT`。

安全约束：脚本停止、连接断开、异常退出时自动释放全部触摸点与按键
（`stopAll`），避免外设停留在按下状态。USB 切 accessory 模式由主控端
发起、可能断 ADB；手机/服务器不在手边时不要激活，蓝牙首次配对同理。

### 4.5 完整示例

见 `examples/ocr-yolo-hid/hid.js`（三通道只改 `transport` 一行）。

## 5. IME：`ime`

默认内置、无需勾选。正常模式是简单拼音键盘，候选栏右侧「剪贴板」
入口打开剪贴板面板：复制过的内容自动记录（历史上限 50 条，本地
持久化），点选上屏，可置顶为常用短语（上限 50 条，清空历史不删
置顶）、单条删除、清空历史；脚本模式不弹面板。脚本模式点输入框
不弹键盘，脚本直接输入；脚本结束自动恢复正常模式并收起键盘，
下次点输入框再弹出。首次需在抽屉「输入法」开启并设为默认
（只需一次）。

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `ime.setScriptMode(enabled)` | `enabled: boolean` | `boolean` | `true` 脚本模式（不弹键盘），`false` 正常模式；脚本停止自动恢复。注意：未设为默认输入法时也返回 `true`（只置标志），输入类方法才会报 `IME_NOT_DEFAULT`，故先查 `isDefaultIme()` |
| `ime.isScriptMode()` | 无 | `boolean` | 当前是否脚本模式 |
| `ime.isDefaultIme()` | 无 | `boolean` | AutoJs6 输入法是否为系统默认输入法 |
| `ime.inputText(text)` | `text: string` | `boolean` | 直接输入到焦点输入框（commitText，不走剪贴板） |
| `ime.pressEnter()` | 无 | `boolean` | 优先编辑器动作（发送/搜索/完成），回退回车键 |
| `ime.pressDelete()` | 无 | `boolean` | 删除一字（KEYCODE_DEL） |
| `ime.pressBackspace()` | 无 | `boolean` | `pressDelete` 别名 |
| `ime.pressKey(keyCode)` | `keyCode: number`，Android KeyEvent 码（如 66 回车、67 删除） | `boolean` | 发送按下+抬起一对事件 |
| `ime.clearText()` | 无 | `boolean` | 清空焦点输入框（前后双向删除） |
| `ime.getErrorMsg()` | 无 | `string \| null` | 最近一次失败原因 |

错误码：`IME_NOT_DEFAULT`（未开启/未设为默认）、`IME_NO_INPUT_FOCUS`
（无焦点输入框，先点击目标输入框）、`IME_INPUT_FAILED`（输入连接拒绝，
可能已失焦）、`IME_PROVIDER_MISSING`（构建接线错误）。
完整示例见 `examples/ocr-yolo-hid/ime.js`。

## 6. 云控：`cloud`

打包勾选「云控」后，APK 启动自动连接中控（WS 长连接，默认端口
8766）、注册设备、接收中控下发的 JS 任务并**串行**执行（同一时刻
只跑一个，其余排队）；状态与日志实时回传，支持远程停止、超时、
断线退避重连与 `taskId` 幂等（重复下发回原结果、不重跑）。
设计见 [CLOUD-CONTROL-DESIGN.md](CLOUD-CONTROL-DESIGN.md)，打包
预设见 [PACKAGING.md](PACKAGING.md)。

`cloud` 全局只在**云控任务内**有上下文。本地手动运行的脚本里它
是占位对象：属性读为空（`params` 为 `{}`、`taskId`/`deviceId`
为 `""`），方法调用抛可读错误 `CLOUD_NOT_IN_TASK`；先用
`cloud.isInTask()` 判断即可写出本地/云控双跑的流程。

| 成员 | 类型 | 说明 |
|---|---|---|
| `cloud.params` | `object` | 下发参数（`task.assign.params`），如 `cloud.params.keyword`；任务开始时快照 |
| `cloud.taskId` | `string` | 本任务 id |
| `cloud.deviceId` | `string` | 本机设备 id（ANDROID_ID 哈希派生，注册上报同一值） |
| `cloud.getTaskInfo()` | `object` | EC 风格任务信息一次取齐：`{taskId, name, deviceId, params}`（对齐 EC `ecloud.getTaskInfo()`）；任务外各字段读空、永不抛错 |
| `cloud.isInTask()` | `boolean` | 是否在云控任务内，永不抛错 |
| `cloud.reportProgress(progress, message?)` | 方法 | 进度 `0.0–1.0`（越界钳制）+ 可选文案，回传中控面板；同时续命看门狗 |
| `cloud.heartbeat()` | 方法 | 长等待续命：无日志/进度/心跳超 10 分钟判定卡死并停任务 |
| `cloud.log(text)` | 方法 | 等同 `log()`，归集到本任务日志流（批量回传，断线暂存补发） |
| `cloud.isCancelled()` | `boolean` | 协作停止检查点：中控远程停止/超时宽限期后为 `true`，长循环应轮询并退出；宽限 5 秒后框架强停引擎 |

约定：

- 脚本 `log()` 输出按任务归集回传，无需改用 `cloud.log`；
  任务结束先刷日志尾、再回终态（`succeeded`/`failed`/`stopped`/
  `timeout`）。脚本返回值作为结果摘要回传（结构化值原样，
  其他转字符串并截断）。
- 任务下发带 `requires`（如 `["ocr","yolo","hid"]`）时设备先
  预检能力，缺功能直接拒绝入队并回原因，不进队列空跑；
  脚本源码 sha256 不匹配同样拒绝。
- 每个任务独立脚本引擎实例，全局变量互不污染；任务结束统一
  释放 OCR/YOLO/HID/IME 资源（同本地脚本退出兜底）。
- 完整示例见 `examples/ocr-yolo-hid/cloud.js`。
- EC 云控概念对齐（设备/脚本/任务/参数/数据映射、数据分发与
  `cloud.data` CRUD 设计）见
  [CLOUD-CONTROL-DESIGN.md §10](CLOUD-CONTROL-DESIGN.md)；
  数据接口为二期，一期脚本只能回传日志/进度/结果摘要。

## 7. 与打包勾选的关系

- 打包界面扫描脚本中的 `ocr.`、`yolov8Api.`、`hidEvent.`、`bleEvent.`
  调用自动预勾选，允许手动增减；`ime`/`features`/`cloud` 不触发
  勾选（云控任务源码由中控下发，本地脚本用 `cloud.` 不代表要把
  包做成云控节点，云控勾选由打包者在勾选区手动选）。
- 未勾选却调用入口方法抛 `FEATURE_NOT_INCLUDED`；脚本可用
  `features.isAvailable(...)` 预检、`features.hidTransports()` 查通道。
- 勾选与裁剪细节（16 模板、超集模板裁剪、权限、包体）见
  [PACKAGING.md](PACKAGING.md)。

## 8. 已知不一致（2026-12-23 核对，2026-12-23 已修）

以下为 2026-12-23 核对发现的文档/实现不一致，已全部修复：

1. **OCR backend 默认值（已修）**：脚本解析未传时回退 `cpu`
   （真机定版，Vulkan opt-in），与 `OcrConfig.backend` 默认一致。
2. **OCR 非法枚举（已修）**：`modelTier`/`backend` 写错时
   `initOcr` 返回 `false`，`getErrorMsg()` 报 `OCR_INVALID_CONFIG`。
3. **YOLO 两个 `getDefaultConfig`（已修）**：全局版与实例版字段一致
   （含 `num_thread`/`preprocess`/`channelOrder`），`useVulkan`
   均收 `0`/`1`/`"auto"`。
4. **类型声明字段名错误（已修）**：`useVulkanCompute` 改 `useVulkan`；
   `BleEventApi` 已按补齐后的实际表面声明。
5. **`bleEvent` 表面（已修）**：补齐 `setOffset`/`setHidCenter`/
   `*ByUsb`/`initUsbDevice(ByUsb)` 与 `init()` 无参版，init 走设置合并。
6. **旧式 HID 别名（已修）**：`initUsbDevice()`/`initUsbDeviceByUsb()`
   走统一设置合并（脚本 > 抽屉设置 > 打包预设），token 不再为空。
7. **`ime.setScriptMode`（已修）**：未设为默认输入法时开启脚本模式
   返回 `false` + `IME_NOT_DEFAULT`；关闭始终成功。
8. **`getErrorMsg()` 旧错误（已修）**：OCR/YOLO `release()` 清错误；
   YOLO 不再回退 native 运行时旧错误。
9. **HID `close()`（已修）**：未连接返回 `false` +
   `HID_NOT_CONNECTED`；`stopAll` 或关闭任一失败返回 `false`。
10. **HID 参数校验（已修）**：坐标/时长为负、`multiTouch`
    action 非 0|1|2、pointer 非 1..10、`keyPressChar` 非单字符、
    `keyCode <= 0` 均手机端返回 `false` + `HID_INVALID_ARGUMENT`。
11. **OCR `extra`（已修）**：`region` 形状错误、`minConfidence`
    非数字/越界返回空结果 + `OCR_INVALID_EXTRA`，不再静默忽略。
12. **已连接 `init` 新配置（已修）**：同 transport 但
    地址/token/设备不同返回 `false` + `HID_ALREADY_CONNECTED`，
    须先 `close()`；相同/未指定配置仍幂等返回 `true`。
13. **历史文档口径陈旧**：`ARCHITECTURE.md`、`YOLO-API-DRAFT.md`、
    `HID-ANDROID-BRIDGE.md` 等保留早期方案/staging 口径（如蓝牙未实现），
    以本文、[IME.md](IME.md)、[PACKAGING.md](PACKAGING.md)、
    [STATUS.md](STATUS.md) 为准；索引中已标注。
