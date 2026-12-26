# YOLO 目标检测（yolov8Api）

兼容自备 YOLOv8s/YOLO11 NCNN 权重（`param`+`bin`，权重不内置，随项目
`models/` 目录打包或放绝对路径）。打包时勾选 **YOLO**；未勾选调用入口
抛 `FEATURE_NOT_INCLUDED`，先用 `features.isAvailable("yolo")` 预检。

生命周期：`newYolov8()` → `getDefaultConfig(...)` → `initYoloModel(...)`
→ `detectBitmap(...)` → `release()`。

## 快速开始（完整可运行）

```javascript
// YOLO 示例：截屏 -> YOLOv8s NCNN 检出并打印类别/置信度/框
// 打包时需要勾选：YOLO（运行时内置，权重自备）
// 权重随包分发：把 model.ncnn.param + model.ncnn.bin 放进项目目录的
//   models/ 子目录（与 project.json、main.js 同级），打包时整个项目
//   目录随包进 APK，相对路径按项目目录解析，本体调试与独立 APK 同一
//   写法。注意必须是项目（文件夹）打包，单脚本文件打包只带脚本本身。
// 也可以外置：MODEL_DIR 改成 "/sdcard/脚本/" 等绝对路径，权重不随包。
// 运行前把目标界面切到前台（示例模型是抖音界面专用训练，
// 停在抖音视频界面才有检出；换自己的模型改 LABELS 与阈值）。

const MODEL_DIR = "models/";
// 类别顺序必须与训练时一致，类别数写错检出恒为 0。
// 这组是示例模型的真实 6 类：点赞/评论/收藏/转发/关注/分享。
const LABELS = ["aixin", "pinglun", "2", "3", "4", "share"];

function main() {
    if (!features.isAvailable("yolo")) {
        log("YOLO 未勾选打包：请在打包页勾选 YOLO 后重新打包");
        return;
    }

    let yolov8s = yolov8Api.newYolov8();

    // getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold,
    //                  bindCpu, useVulkan, labels)
    // 速度：FP32 权重 CPU 约 2.85s/帧（真机实测）。useVulkan 传 1 或
    // "auto" 走 GPU、config["num_thread"] 调线程数，都需真机对比检出
    // 与耗时后再定；换 FP16/INT8 权重或减小 inputSize 同理。
    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.5, 0.35, "ALL", 0, LABELS
    );
    // 预处理默认 letterbox + rgb（真机验证最佳）。检出为 0 且怀疑
    // 训练口径不同时，可改下面两行后重新 init 对比：
    // config["preprocess"] = "stretch";   // 或保持 "letterbox"
    // config["channelOrder"] = "bgr";     // 或保持 "rgb"

    let ok = yolov8s.initYoloModel(
        config,
        MODEL_DIR + "model.ncnn.param",
        MODEL_DIR + "model.ncnn.bin"
    );
    if (!ok) {
        log("初始化 yolov8s 失败: " + yolov8s.getErrorMsg());
        return;
    }

    if (!images.requestScreenCapture(false)) {
        log("录屏授权未通过，无法截屏");
        yolov8s.release();
        return;
    }
    let bitmap = images.captureScreen();
    log("captureScreen ok, " + bitmap.getWidth() + "x" + bitmap.getHeight());

    let t0 = Date.now();
    // 只取 pinglun 类传 ["pinglun"]；传 [] 表示不过滤、全部返回
    let result = yolov8s.detectBitmap(bitmap, []);
    log("yolo dets=" + result.length + " 耗时ms=" + (Date.now() - t0));
    result.forEach(function (item) {
        // item: { name, label, classId, confidence, left, top, right,
        //         bottom, width, height, center:{x,y} }，label 是 name 别名
        log(item.name + " classId=" + item.classId +
            " confidence=" + item.confidence +
            " [" + item.left + "," + item.top + "," +
            item.right + "," + item.bottom + "]" +
            " center=(" + Math.round(item.center.x) +
            "," + Math.round(item.center.y) + ")");
    });
    if (result.length === 0) {
        // dets=0 时看原始输出诊断：shape/逐通道范围/top 分数，
        // 先确认类别数与预处理口径，再动阈值。
        // 实例方法与全局 yolov8Api.getLastRawStats()（最近实例）等价
        log("rawStats:\n" + yolov8s.getLastRawStats());
    }
    bitmap.recycle();

    yolov8s.release();
}

main();
```

## 函数列表

| 函数 | 说明 |
|---|---|
| `yolov8Api.newYolov8()` | 创建 YOLO 实例 |
| `getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold, bindCpu, useVulkan, labels)` | 生成配置对象 |
| `initYoloModel(config, paramPath, binPath, sha256?, sha256?)` | 加载模型 |
| `detectBitmap(image, labels?)` | 检测图片目标 |
| `detectImage(image, labels?)` | 同 `detectBitmap`（别名） |
| `getLastRawStats()` | 原始输出诊断 |
| `isInitialized()` / `getErrorMsg()` / `release()` | 状态/错误/释放 |

### yolov8Api.newYolov8()

```javascript
let yolov8s = yolov8Api.newYolov8();
```

无参数。

**返回值**：`object` YOLO 实例

**示例**：

```javascript
let yolov8s = yolov8Api.newYolov8();
```

**注意事项**：未勾选 YOLO 抛 `FEATURE_NOT_INCLUDED`。

### getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold, bindCpu, useVulkan, labels)

```javascript
let config = yolov8s.getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold, bindCpu, useVulkan, labels);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| modelName | string | 是 | - | 模型标识，如 `"yolov8s-640"`（仅记录） |
| inputSize | number | 是 | - | 训练 `imgsz`，如 `640`，须为 32 的倍数 |
| confThreshold | number | 是 | - | 置信度阈值 0..1，如 `0.5`（抖音界面推荐 0.5，过滤低置信误报） |
| iouThreshold | number | 是 | - | IoU/NMS 阈值 0..1，如 `0.35` |
| bindCpu | string | 是 | - | `"ALL"`/`"BIG"`/`"LITTLE"` CPU 绑核 |
| useVulkan | number|string | 是 | - | `0` CPU、`1` Vulkan、`"auto"` 自动 |
| labels | string[] | 是 | - | 类别名数组，顺序与个数必须与训练一致 |

**返回值**：`object` 配置对象，可改字段后再传 `initYoloModel`。字段定义见下方配置表

**示例**：

```javascript
const LABELS = ["aixin", "pinglun", "2", "3", "4", "share"];
let config = yolov8s.getDefaultConfig("yolov8s-640", 640, 0.5, 0.35, "ALL", 0, LABELS);
config["num_thread"] = 4;              // NCNN 线程数 1..16
config["preprocess"] = "letterbox";    // letterbox | stretch
config["channelOrder"] = "rgb";        // rgb | bgr
```

**注意事项**：全局版 `yolov8Api.getDefaultConfig(...)` 与实例版字段一致。labels 个数与模型通道数（`4+labels.length`）不符时检出恒为 0，先查类别数。

#### 配置对象字段定义

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `modelName` | string | `"yolov8s-640"` | 模型标识（仅记录） |
| `inputSize` | number | `640` | 训练 imgsz，32 的倍数 |
| `confThreshold` | number | `0.25` | 置信度阈值 0..1；抖音界面示例用 `0.5` 过滤低置信误报 |
| `iouThreshold` | number | `0.35` | IoU/NMS 阈值 0..1 |
| `bindCpu` | string | `"ALL"` | `ALL`/`BIG`/`LITTLE` |
| `useVulkan` | number/string | `0` | `0` CPU、`1` Vulkan、`"auto"` |
| `labels` | string[] | 必填 | 类别名，顺序/个数与训练一致 |
| `num_thread` | number | `4` | NCNN 线程数 1..16 |
| `preprocess` | string | `"letterbox"` | `letterbox` 保比例+灰边 / `stretch` 直接拉伸 |
| `channelOrder` | string | `"rgb"` | `rgb`/`bgr` |
| `useFp16Arithmetic` | boolean | `false` | NCNN FP16 运算（可选，默认关；可能轻微漂移置信度，开前真机核对检出） |
| `debug` | boolean | `false` | 分段计时日志 + 每帧 RawStats；关时仅 dets=0 计算 RawStats |

### initYoloModel(config, paramPath, binPath, expectedParamSha256?, expectedBinSha256?)

```javascript
let ok = yolov8s.initYoloModel(config, paramPath, binPath);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| config | object | 是 | - | `getDefaultConfig` 返回的配置对象 |
| paramPath | string | 是 | - | NCNN param 文件路径；相对路径按项目目录解析，如 `models/model.ncnn.param` |
| binPath | string | 是 | - | NCNN bin 权重路径，如 `models/model.ncnn.bin` |
| expectedParamSha256 | string | 否 | `null` 跳过 | param 文件 SHA-256 期望值 |
| expectedBinSha256 | string | 否 | `null` 跳过 | bin 文件 SHA-256 期望值 |

**返回值**：`boolean` 成功 `true`，失败 `false` 查 `getErrorMsg()`

**示例**：

```javascript
let ok = yolov8s.initYoloModel(config, "models/model.ncnn.param", "models/model.ncnn.bin");
if (!ok) log("YOLO 初始化失败: " + yolov8s.getErrorMsg());
```

**注意事项**：权重随包：放项目 `models/` 目录、项目（文件夹）打包，相对路径本体与独立 APK 同一写法；也可传 `/sdcard/脚本/model.ncnn.param` 等绝对路径。校验含 inputSize/阈值/labels 非空无重复/文件存在非空/param 魔数。

### detectBitmap(image, labels?)

```javascript
let result = yolov8s.detectBitmap(image, labels);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| image | Bitmap / Image | 是 | - | `images.captureScreen()` 或 `images.read()` 结果 |
| labels | string[] | 否 | 全部 | 只保留这些类别，如 `["pinglun"]`；缺省/`[]` 全部返回 |

**返回值**：`Array<Object>` 按置信度降序、已做同类 NMS；失败/无检出返回 `[]`。结果项定义：`{name 类别名, label 同 name, classId 类别序号, confidence 置信度, left, top, right, bottom 框坐标（原图像素浮点）, width, height, center:{x,y}}`

**示例**：

```javascript
let bitmap = images.captureScreen();
let result = yolov8s.detectBitmap(bitmap, ["pinglun"]);
result.forEach(function (item) {
    log(item.name + " " + item.confidence + " center=(" + item.center.x + "," + item.center.y + ")");
});
if (result.length === 0) log(yolov8s.getLastRawStats());
bitmap.recycle();
```

**注意事项**：过滤名写错只得到 `[]` 不报错。检出为 0 先看 `getLastRawStats()` 的 shape/通道数，确认 labels 个数与预处理口径，再动阈值。`detectImage` 为别名。

### getLastRawStats()

```javascript
let stats = yolov8s.getLastRawStats();
```

无参数。

**返回值**：`string` 最近一次原始输出诊断（shape/逐通道范围/top-5 分数）；无实例/未检测为 `""`。全局 `yolov8Api.getLastRawStats()` 取最近创建实例

**示例**：

```javascript
log(yolov8s.getLastRawStats());
```

### isInitialized()

```javascript
let ok = yolov8s.isInitialized();
```

无参数。

**返回值**：`boolean` 模型已加载为 `true`

**示例**：

```javascript
log(yolov8s.isInitialized());
```

### getErrorMsg()

```javascript
let msg = yolov8s.getErrorMsg();
```

无参数。

**返回值**：`string | null`，`null` 表示无错误。引擎层为可读文案无稳定前缀，用返回值+是否 null 判断，不要匹配文案

**示例**：

```javascript
if (!ok) log(yolov8s.getErrorMsg());
```

### release() / releaseAll()

```javascript
yolov8s.release();
```

无参数。

**返回值**：`boolean` 恒 `true`，可重复调用，两者互为别名

**示例**：

```javascript
yolov8s.release();
```

## 错误说明

包装层：`FEATURE_NOT_INCLUDED`（抛错）、`YOLO_INVALID_CONFIG`、
`YOLO_INVALID_MODEL_PATH`、`YOLO_INVALID_IMAGE`。引擎层错误为可读文案：
未初始化、Bitmap 已回收、配置校验失败、模型文件不存在/为空、SHA-256
不符、param 非文本 NCNN 格式、native 加载失败、输出 shape 与
`4 + labels.length` 不符、推理失败。
