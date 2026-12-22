# 脚本 API 规范草案（OCR / YOLO / HID）

> 状态：已实现（OCR/YOLO/HID/IME 均已落地并真机验证，蓝牙待真机配对）。
> 示例见 `examples/ocr-yolo-hid/`，类型声明见 `types/autojs6-extensions.d.ts`。
> 参考对象：EasyClick 安卓文档的 OCR、YOLO、HID、蓝牙 HID 写法。
> 原则：借鉴其模块前缀、脚本端传参、初始化/调用/释放/错误查询的组织方式；
> 不复制其闭源实现与文档原文。接口命名尽量熟悉，返回类型统一规范。

## 1. 总体规范

### 1.1 模块对象

| 功能 | 全局对象 | 实例方式 | 打包勾选 |
|---|---|---|---|
| OCR | `ocr` | `ocr.newOcr()` 多实例 | OCR |
| YOLO | `yolov8Api` | `yolov8Api.newYolov8()` 多实例 | YOLO |
| HID（统一） | `hidEvent` | 单例连接 | HID |
| 蓝牙 HID（兼容别名） | `bleEvent` | 单例连接，内部走 BLE transport | HID |
| 功能预检 | `features` | `isAvailable()` / `hidTransports()` | 无 |
| 输入法 | `ime` | 单例，脚本模式不弹键盘直输 | 无（默认内置） |

- 全局对象永远存在。未勾选对应功能时，调用抛 `FEATURE_NOT_INCLUDED`，
  错误信息注明需要在本体开发设置或打包界面勾选哪个功能。
- 本体开发与打包独立 APK 使用同一套 API；区别只在功能是否被打进包体。
- 所有配置都在脚本端传参；`model.json` 只作打包校验与默认值，不替代脚本参数。

### 1.2 生命周期

每个模块都遵循同一套路：

```javascript
let instance = ocr.newOcr();          // 1. 创建实例（HID 为单例连接）
let ok = instance.initOcr(config);    // 2. 初始化，返回 boolean
if (!ok) { log(instance.getErrorMsg()); }
let result = instance.ocrImage(img);  // 3. 调用
instance.releaseAll();                // 4. 释放；脚本退出时自动兜底
```

- 初始化只在脚本开头做一次，不要每次识别/检测都重新初始化。
- `getErrorMsg()` 返回最近一次错误字符串；无错误返回 `null`。
- 脚本停止时运行时自动释放未释放的实例，但文档仍要求显式释放。

### 1.3 返回类型统一

参考软件的返回并不一致（有的返回 JSON 字符串，有的以 `null` 表示成功）。
本项目统一为：

| 场景 | 返回 |
|---|---|
| 初始化 / 动作执行 | `boolean`，失败原因用 `getErrorMsg()` 查询 |
| OCR / YOLO 识别 | 结构化数组 `Array<Object>`，无结果返回空数组 `[]` |
| 错误查询 | `string \| null` |

兼容层可另行提供旧式返回（如 YOLO 的 JSON 字符串、HID 的 `null` 表示成功），
但新文档只推荐统一规范。

### 1.4 文档模板

每个函数文档固定包含：功能说明、适配版本、所需打包勾选、参数表
（名称/类型/必填/默认值/说明）、返回值、错误情况、完整示例。
示例统一使用 `function main() { ... } main();` 结构。

## 2. OCR：`ocr`

默认引擎为 PP-OCRv6 small + NCNN，与 YOLO 共用一份 NCNN 运行时。

```javascript
function main() {
    let paddleOcr = ocr.newOcr();

    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",  // PP-OCRv6 NCNN
        "modelTier": "small",       // tiny | small | medium，默认 small
        "numThread": 2,             // CPU 线程数
        "padding": 32,              // 图像外接白框
        "maxSideLen": 640,          // 长边缩放，0 表示不缩放
        "backend": "auto"           // auto | cpu | vulkan
        // "modelsDir": "/sdcard/models/",  // 可选：外部模型目录
        // "detName": "det", "recName": "rec", "keysName": "keys.txt"
    });
    if (!ok) {
        log("OCR初始化失败: " + paddleOcr.getErrorMsg());
        return;
    }

    let img = images.captureScreen();
    let result = paddleOcr.ocrImage(img, 20 * 1000, {});
    result.forEach(function (item) {
        log(item.label, item.confidence, item.x, item.y, item.width, item.height);
    });
    img.recycle();

    paddleOcr.releaseAll();
}
main();
```

方法清单：

| 方法 | 说明 |
|---|---|
| `ocr.newOcr()` | 创建 OCR 实例，支持多实例 |
| `initOcr(map)` | 按配置 map 初始化，返回 boolean |
| `ocrBitmap(bitmap, timeout, extra)` | 识别 Bitmap |
| `ocrImage(image, timeout, extra)` | 识别 AutoImage |
| `getErrorMsg()` | 最近一次错误，`null` 表示无错误 |
| `releaseAll()` | 释放实例资源 |

识别结果项：`{ label, confidence, x, y, width, height, center: {x, y} }`。

`extra` 扩展参数预留：`region`（识别区域）、`minConfidence`（过滤阈值）。

## 3. YOLO：`yolov8Api`

首版兼容用户现有 YOLOv8s NCNN 权重；类别、阈值等全部脚本端传参。

```javascript
function main() {
    let yolov8s = yolov8Api.newYolov8();

    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.25, 0.35, "ALL", 0,
        ["aixin", "pinglun"]
    );
    // 可选：config["num_thread"] = 2;

    let ok = yolov8s.initYoloModel(
        config,
        "/sdcard/model.ncnn.param",
        "/sdcard/model.ncnn.bin"
    );
    if (!ok) {
        log("初始化yolov8s失败: " + yolov8s.getErrorMsg());
        return;
    }

    let bitmap = images.captureScreen();
    let result = yolov8s.detectBitmap(bitmap, ["pinglun"]); // 只取 pinglun 类
    result.forEach(function (item) {
        log(item.name, item.confidence, item.left, item.top, item.right, item.bottom);
    });
    bitmap.recycle();

    yolov8s.release();
}
main();
```

`getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold, bindCpu, useVulkan, labels)`：

| 参数 | 示例 | 说明 |
|---|---|---|
| `modelName` | `"yolov8s-640"` | 模型标识 |
| `inputSize` | `640` | 训练 `imgsz` |
| `confThreshold` | `0.25` | 置信度阈值 |
| `iouThreshold` | `0.35` | IoU/NMS 阈值 |
| `bindCpu` | `"ALL"` | `ALL` / `BIG` / `LITTLE` |
| `useVulkan` | `0` | `1` 启用 Vulkan，`0` 关闭；本项目另支持 `"auto"` |
| `labels` | `["aixin", "pinglun"]` | 类别名，顺序须与训练一致 |

方法清单：

| 方法 | 说明 |
|---|---|
| `yolov8Api.newYolov8()` | 创建 NCNN 实例，支持多实例 |
| `getDefaultConfig(...)` | 生成配置 map，可再改 `num_thread` 等字段 |
| `initYoloModel(config, paramPath, binPath)` | 加载模型，返回 boolean |
| `detectBitmap(bitmap, labels?)` | 检测 Bitmap，可按类别过滤 |
| `detectImage(image, labels?)` | 检测 AutoImage，可按类别过滤 |
| `getErrorMsg()` | 最近一次错误 |
| `release()` | 释放实例，不要用一次释放一次 |

检测结果项：`{ name, classId, confidence, left, top, right, bottom, center: {x, y} }`。

模型来源不改变 API：外部路径、项目 assets、打包内嵌 assets 均可；
内嵌时脚本可用相对路径或资源名引用。

## 4. HID：`hidEvent` / `bleEvent`

统一入口 `hidEvent`，用 `transport` 区分蓝牙、USB、网络主控；
`bleEvent` 作为蓝牙兼容别名，方法名与参考写法保持一致。

```javascript
function main() {
    let ok = hidEvent.init({
        "transport": "network",   // ble | usb | network，只改这一行切换
        "centerUrl": "ws://192.168.1.10:8765", // 网络模式主控地址
        "token": "",              // 面板 WS token（默认生成并持久化，关了才可空）
        "deviceName": "",         // BLE 设备名/MAC，空表示默认名
        "timeout": 15000
    });
    if (!ok) {
        log("HID初始化失败: " + hidEvent.getErrorMsg());
        return;
    }

    hidEvent.clickPoint(500, 800);
    hidEvent.doubleClickPoint(500, 800);
    hidEvent.press(500, 800, 2000);
    hidEvent.swipe(300, 1200, 300, 400, 500);

    hidEvent.multiTouch([
        { "action": 0, "x": 250, "y": 1800, "pointer": 1, "delay": 100 },
        { "action": 2, "x": 300, "y": 1200, "pointer": 1, "delay": 100 },
        { "action": 1, "x": 300, "y": 1200, "pointer": 1, "delay": 100 }
    ], 1000);

    hidEvent.home();
    hidEvent.back();
    hidEvent.keyPressChar("", "a");

    hidEvent.close();
}
main();
```

方法清单：

| 分类 | 方法 |
|---|---|
| 连接 | `init(config?)`（不传参用抽屉「HID 连接」保存的设置/打包预设）、`isConnected()`、`close()`、`getErrorMsg()`、`setOffset(x, y)`（坐标微调）、`stopAll()` |
| 触摸 | `clickPoint(x, y)`、`doubleClickPoint(x, y)`、`press(x, y, delay)`、`swipe(x1, y1, x2, y2, duration)`、`multiTouch(points, timeout)`、`touchDown(x, y)`、`touchMove(x, y)`、`touchUp(x, y)` |
| 系统键 | `home()`、`back()`、`recents()`、`openNotification()` |
| 键盘 | `keyPress(modifier, keyCode)`、`keyPressChar(modifier, char)` |

`multiTouch` 点位格式：`action` 0 按下 / 1 弹起 / 2 移动，
`x`/`y` 坐标，`pointer` 手指编号（从 1 起），`delay` 该动作延迟毫秒。

兼容别名（内部映射到统一实现，不单独维护逻辑）：

- `bleEvent.startConnect(name, autoReconnect, timeout)` / `stopConnect()` / `isConnected()`
- 网络模式：`hidEvent.setHidCenter(url)`、`initUsbDevice()`、`closeUsbDevice()`
- USB 模式：`initUsbDeviceByUsb()`、`clickPointByUsb(...)` 等 `ByUsb` 后缀方法

安全约束：脚本停止、连接断开、异常退出时必须自动释放全部触摸点与按键
（`STOP_ALL`），避免外设停留在按下状态。

## 5. 与打包勾选的关系

- 文档每个模块页顶部标注“需要勾选：OCR/YOLO/HID”。
- 打包界面扫描脚本中的 `ocr.`、`yolov8Api.`、`hidEvent.`、`bleEvent.`
  调用自动预勾选，允许手动增减。
- 未勾选却调用时抛 `FEATURE_NOT_INCLUDED`，并提示勾选位置；
  脚本可用 `features.isAvailable("ocr" | "yolo" | "hid")` 预检。
