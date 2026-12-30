# OCR 文字识别（ocr.newOcr）

内置 PP-OCRv6 small + NCNN（与 YOLO 共用一份 NCNN 运行时），模型已打包进
assets，脚本不用传模型路径。打包时勾选 **OCR**；未勾选调用 `ocr.newOcr()`
抛 `FEATURE_NOT_INCLUDED`，先用 `features.isAvailable("ocr")` 预检。

生命周期：创建实例 → `initOcr` 初始化 → `ocrImage` 识别 → `releaseAll` 释放。
脚本退出时运行时自动兜底释放，文档仍要求显式释放。

## 快速开始（完整可运行）

```javascript
// OCR 示例：截屏 -> PP-OCRv6 small (NCNN) 识别全部文字并打印坐标
// 打包时需要勾选：OCR（模型已内置进 assets，无需自备模型文件）
// 运行前：把要识别的界面切到前台；首次运行会弹录屏授权，点允许。

function main() {
    if (!features.isAvailable("ocr")) {
        log("OCR 未勾选打包：请在打包页勾选 OCR 后重新打包");
        return;
    }

    let paddleOcr = ocr.newOcr();

    // 真机验证过的默认口径：CPU 后端（Vulkan 为 opt-in）、FP16 关、
    // maxSideLen 768。自备模型时加 "modelsDir": "/sdcard/models/" 覆盖内置模型。
    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",
        "modelTier": "small",   // tiny | small | medium
        "numThread": 2,
        "padding": 32,
        "maxSideLen": 768,      // 长边缩放，0 表示不缩放
        "backend": "cpu",       // cpu | vulkan
        "useFp16": false
    });
    if (!ok) {
        log("OCR 初始化失败: " + paddleOcr.getErrorMsg());
        return;
    }

    if (!images.requestScreenCapture(false)) {
        log("录屏授权未通过，无法截屏");
        paddleOcr.releaseAll();
        return;
    }
    let img = images.captureScreen();
    log("captureScreen ok, " + img.getWidth() + "x" + img.getHeight());

    let t0 = Date.now();
    // timeout 毫秒（默认 20000）；extra 可传 { region:{x,y,width,height},
    // minConfidence:0.8 } 只识别区域/过滤低置信度，见 SCRIPT-API-SPEC §2.3
    let result = paddleOcr.ocrImage(img, 20 * 1000, {});
    log("ocr lines=" + result.length + " 耗时ms=" + (Date.now() - t0));
    result.forEach(function (item) {
        // item: { label, confidence, x, y, width, height, center:{x,y} }
        // x/y 为左上角，center 可直接用于点击
        log(item.label + " confidence=" + item.confidence +
            " x=" + item.x + " y=" + item.y +
            " width=" + item.width + " height=" + item.height +
            " center=(" + item.center.x + "," + item.center.y + ")");
    });
    img.recycle();

    paddleOcr.releaseAll();
}

main();
```

## 函数列表

| 函数 | 说明 |
|---|---|
| `ocr.newOcr()` | 创建 OCR 实例 |
| `initOcr(config?)` | 初始化模型 |
| `ocrImage(image, timeout?, extra?)` | 识别图片文字 |
| `ocrBitmap(image, timeout?, extra?)` | 同 `ocrImage`（别名） |
| `isInitialized()` | 是否已初始化 |
| `getErrorMsg()` | 最近一次错误 |
| `releaseAll()` / `release()` | 释放模型 |

### ocr.newOcr()

```javascript
let paddleOcr = ocr.newOcr();
```

无参数。

**返回值**：`object` OCR 实例

**示例**：

```javascript
if (!features.isAvailable("ocr")) { log("OCR 未勾选打包"); exit(); }
let paddleOcr = ocr.newOcr();
```

**注意事项**：未勾选 OCR 抛 `FEATURE_NOT_INCLUDED`。可创建多个实例，各自独立初始化/释放。

### initOcr(config?)

```javascript
let ok = paddleOcr.initOcr(config);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| config | object | 否 | 默认配置 | 配置对象，字段见下方配置表；不传或传 `null` 用默认 |

**返回值**：`boolean` 成功 `true`，失败 `false`，原因查 `getErrorMsg()`

**示例**：

```javascript
let ok = paddleOcr.initOcr({
    "type": "paddleOcrNcnnV6",
    "modelTier": "small",
    "numThread": 2,
    "padding": 32,
    "maxSideLen": 768,
    "backend": "cpu",
    "useFp16": false
});
if (!ok) log("OCR 初始化失败: " + paddleOcr.getErrorMsg());
```

**注意事项**：重复初始化会先释放旧模型；新初始化失败时实例处于未初始化状态。配置类型不对/枚举非法返回 `false` + `OCR_INVALID_CONFIG`。真机定版口径：`backend:"cpu"`（Vulkan opt-in）、`useFp16:false`。

#### initOcr 配置字段定义

未知字段忽略；snake_case 别名（如 `num_thread`、`models_dir`）亦可。

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `type` | string | `"paddleOcrNcnnV6"` | 仅支持此值，其余 `OCR_INVALID_CONFIG` |
| `modelTier` | string | `"small"` | 内置模型档位 `tiny`/`small`/`medium` |
| `numThread` | number | `2` | NCNN CPU 线程数，1..16 |
| `padding` | number | `32` | 图像外接白框像素，0..256；结果坐标已还原 |
| `maxSideLen` | number | `768` | 长边缩放上限，`0` 不缩放，非 0 须 ≥32 |
| `backend` | string | `"cpu"` | `cpu`/`auto`/`vulkan`；`auto` 安全回退 cpu（Vulkan 路径真机大面积乱码），Vulkan 须显式传 `vulkan` 并实测 |
| `useFp16` | boolean | `false` | FP16 默认关（部分设备乱码/NaN） |
| `modelsDir` | string | 无 | 外部模型目录（含 det/rec 的 `.ncnn.param/.bin` 与 keys 文件）；给了就不用内置模型 |
| `detName`/`recName`/`keysName` | string | `"det"`/`"rec"`/`"keys.txt"` | 模型基名/字典文件名 |
| `detThreshold` | number | `0.2` | DBNet 二值化阈值，0..1 |
| `boxThreshold` | number | `0.45` | 框内平均概率下限，0..1 |
| `unclipRatio` | number | `1.4` | 扩框比，1..3 |
| `dropScore` | number | `0.5` | 结果置信度下限，0..1，可被 `extra.minConfidence` 覆盖 |
| `recHeight`/`recMaxWidth` | number | `48`/`1600` | 识别输入高/宽上限 |
| `recOutputIsProbability` | boolean | `false` | rec 末层已带 softmax 时设 `true` |
| `detInputName`/`detOutputName`/`recInputName`/`recOutputName` | string | `"in0"`/`"out0"` | NCNN blob 名，自备转换模型不同时覆盖 |

### ocrImage(image, timeout?, extra?)

```javascript
let result = paddleOcr.ocrImage(image, timeout, extra);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| image | Bitmap / Image | 是 | - | `images.captureScreen()` 或 `images.read()` 的结果 |
| timeout | number | 否 | `20000` | 超时毫秒，`<=0` 不限时；超时返回已识别的部分结果 + `OCR_TIMEOUT` |
| extra | object | 否 | 无 | `{region:{x,y,width,height}, minConfidence:number}`：只识别区域（结果坐标已加回偏移）/ 本次置信度下限 |

**返回值**：`Array<Object>` 结果数组，失败/无结果均返回 `[]`，靠 `getErrorMsg()` 区分。结果项定义：`{label:string 文字, confidence:number 置信度, x, y 左上角, width, height, center:{x,y} 中心点可直接点击}`，坐标为原图像素

**示例**：

```javascript
let img = images.captureScreen();
let result = paddleOcr.ocrImage(img, 20000, {});
result.forEach(function (item) {
    log(item.label + " " + item.confidence + " center=(" + item.center.x + "," + item.center.y + ")");
});
// 只识别屏幕下半区、只要高置信度：
let part = paddleOcr.ocrImage(img, 20000, {
    region: { x: 0, y: 1200, width: 1080, height: 1200 },
    minConfidence: 0.8
});
img.recycle();
```

**注意事项**：低于 `dropScore`/`minConfidence` 的结果被丢弃，空文本不返回。区域完全在图外返回 `[]` + `OCR_INVALID_REGION`；`extra` 形状不对返回 `[]` + `OCR_INVALID_EXTRA`。`ocrBitmap` 为同名别名，入参完全一致。

### isInitialized()

```javascript
let ok = paddleOcr.isInitialized();
```

无参数。

**返回值**：`boolean` det+rec 均已加载为 `true`

**示例**：

```javascript
log("已初始化: " + paddleOcr.isInitialized());
```

### getErrorMsg()

```javascript
let msg = paddleOcr.getErrorMsg();
```

无参数。

**返回值**：`string | null`，`null` 表示最近一次调用无错误；错误以稳定前缀开头（如 `OCR_MODEL_NOT_FOUND: ...`），按前缀判断，不要匹配完整文案

**示例**：

```javascript
if (!ok) log(paddleOcr.getErrorMsg());
```

### releaseAll() / release()

```javascript
paddleOcr.releaseAll();
```

无参数。

**返回值**：`boolean` 恒 `true`，可重复调用；`release()` 为别名

**示例**：

```javascript
paddleOcr.releaseAll();
```

**注意事项**：释放后可重新 `initOcr`。

## 错误码

`FEATURE_NOT_INCLUDED`（抛错）、`OCR_INVALID_CONFIG`、`OCR_INVALID_IMAGE`、
`OCR_INVALID_EXTRA`、`OCR_INVALID_REGION`、`OCR_NOT_INITIALIZED`、
`OCR_MODEL_DIR_NOT_FOUND`、`OCR_MODEL_DIR_REQUIRED`、`OCR_MODEL_NOT_INCLUDED`、
`OCR_MODEL_NOT_FOUND`、`OCR_MODEL_EMPTY`、`OCR_MODEL_INVALID`、
`OCR_MODEL_UNREADABLE`、`OCR_MODEL_EXTRACT_FAILED`、`OCR_KEYS_NOT_FOUND`、
`OCR_KEYS_INVALID`、`OCR_DET_LOAD_FAILED`、`OCR_REC_LOAD_FAILED`、
`OCR_MODEL_LOAD_FAILED`、`OCR_DET_FAILED`、`OCR_REC_FAILED`、
`OCR_REC_OUTPUT_SHAPE`、`OCR_INFERENCE_FAILED`、`OCR_TIMEOUT`（返回部分结果）。

## 与上游 ocr 的区别

`ocr` 全局同时承载上游插件体系（`ocr(...)`、`ocr.recognizeText`、
`ocr.detect`、`ocr.summary`、`ocr.tap`，ML Kit/Paddle/Rapid 插件引擎），
与本页 NCNN 实例互不影响、也不要求勾选 OCR。新脚本优先用
`ocr.newOcr()`（单机内置、打包可勾选）。
