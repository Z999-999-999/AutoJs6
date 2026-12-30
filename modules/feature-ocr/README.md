# feature-ocr — PP-OCRv6 NCNN OCR 模块

AutoJs6 二开的内置 OCR 功能模块。打包时勾选 **OCR** 才进包体；与 YOLO 共用
`feature-ncnn` 的一份 NCNN 运行时（CPU / Vulkan），不带 ONNX Runtime、不带完整 OpenCV。
默认档位为性能均衡配置：**PP-OCRv6 small FP16**、arm64-v8a、后端 `auto`。
默认 small 模型由构建打包内嵌（本体 app 恒含、inrt 勾选 OCR 时含，
见下「模型放置约定」）；用户也可外置目录自定义训练 / 提供模型覆盖。

脚本 API 规范见仓库 `docs/ocr-yolo-hid/SCRIPT-API-SPEC.md` 第 2 节，类型声明见
`types/autojs6-extensions.d.ts`。本 README 只讲模块内部约定与验证事项。

## 文件结构

```text
modules/feature-ocr/
├─ build.gradle.kts            # 上游约定 plugins/versions；依赖 feature-api + feature-ncnn
├─ README.md
└─ src/
   ├─ main/java/org/autojs/feature/ocr/
   │  ├─ OcrTypes.kt           # OcrConfig / OcrResult / OcrExtra，脚本 map 解析与校验
   │  ├─ OcrEngine.kt          # initOcr / ocrBitmap / ocrPixels / release(All) / getErrorMsg
   │  ├─ DbNetPostProcess.kt   # 概率图阈值 + 连通域框提取 + unclip + 阅读顺序（纯 Kotlin）
   │  └─ CtcDecoder.kt         # 贪心 CTC 解码（去 blank / 去重）+ 字典解析校验（纯 Kotlin）
   └─ test/java/org/autojs/feature/ocr/   # 上述纯逻辑的 JVM 单元测试
```

## 脚本用法

```javascript
function main() {
    let paddleOcr = ocr.newOcr();

    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",  // PP-OCRv6 NCNN（首版唯一引擎类型）
        "modelTier": "small",       // tiny | small | medium，默认 small
        "numThread": 2,             // CPU 线程数
        "padding": 32,              // 图像外接白框（原图像素），结果坐标已还原
        "maxSideLen": 768,          // 长边缩放，0 表示不缩放
        "backend": "cpu",           // cpu | auto(=cpu 安全回退) | vulkan(显式开启)
        "modelsDir": "/sdcard/models/ocr/"  // 外置模型目录；打包内嵌时可省略
        // "detName": "det", "recName": "rec", "keysName": "keys.txt"
    });
    if (!ok) {
        log("OCR初始化失败: " + paddleOcr.getErrorMsg());
        return;
    }

    let img = images.captureScreen();
    let result = paddleOcr.ocrImage(img, 20 * 1000, {});
    // result: [{ label, confidence, x, y, width, height, center: {x, y} }]
    // 坐标为原图像素，可直接对 center 做点击。
    result.forEach(function (item) {
        log(item.label, item.confidence, item.x, item.y, item.width, item.height);
    });
    img.recycle();

    paddleOcr.releaseAll();
}
main();
```

`extra` 扩展参数：`region: {x, y, width, height}` 只识别区域（结果坐标仍为全图坐标）、
`minConfidence` 覆盖默认过滤阈值（`dropScore`，默认 0.5）。
超时（默认 20s，`timeout <= 0` 表示不限）返回已识别的部分结果，并通过
`getErrorMsg()` 报告 `OCR_TIMEOUT`。初始化只在脚本开头做一次，不要每次识别都重新初始化。

## 模型放置约定

外置（本体开发 / 用户自定义模型）与内嵌（打包独立 APK）用同一套布局：

```text
<modelsDir>/                        # 或 assets/models/ocr/<tier>/（tier = tiny|small|medium）
├─ det.ncnn.param                   # DBNet 检测，detName 默认 "det"
├─ det.ncnn.bin
├─ rec.ncnn.param                   # CTC 识别，recName 默认 "rec"
├─ rec.ncnn.bin
└─ keys.txt                         # 字典，keysName 默认 "keys.txt"；dict.txt 亦可
```

- `detName` / `recName` 是**基础名**：实际文件为 `<name>.ncnn.param` + `<name>.ncnn.bin`；
  传入带 `.ncnn.param` 等后缀的名字会被自动归一化。名字不得包含 `..`。
- 未传 `modelsDir` 时，引擎（需以 `OcrEngine(context)` 构造）把
  `assets/models/ocr/<modelTier>/` 首次解压到 `filesDir` 后加载；两者都没有时
  `initOcr` 返回 false，错误码 `OCR_MODEL_DIR_REQUIRED` / `OCR_MODEL_NOT_INCLUDED`。
- 模型须已转换为 **NCNN FP16**（det + rec 两对 param/bin）。本模块不在手机端做格式转换，
  也不下载模型。
- 内嵌 small 模型来源：PP-OCRv6 small 无官方 NCNN 版，构建时从
  社区转换版 `qefro/pp-OCRv5-6-ncnn`（apache-2.0，钉 revision）
  下载、SHA256 校验并适配本模块约定（blob `in0/out0`、rec 输出
  logits、keys 不含 blank）后写入 assets，附 `model.json` 记录
  来源与哈希；权重二进制不入仓。细节见
  `docs/ocr-yolo-hid/PACKAGING.md` §5。

## 字典（keys）约定与校验

- UTF-8，一行一个字符，**不包含 CTC blank**（blank 固定为 class 0，字典第 i 行 = class i+1）。
- 行内容不做 trim：单空格行是合法的空格条目；仅剥离 CRLF 的 `\r` 与文件末尾空行。
- 中间出现空行会被判为字典损坏（`OCR_KEYS_INVALID`），避免后续所有字符错位。
- 首次识别时校验 rec 输出类别数：必须等于 `字典行数 + 1`（blank + 字典），或
  `字典行数 + 2`（blank + 字典 + 末尾空格类，解码为 `" "`）；不符即报错，
  通常意味着 keys 文件与 rec 模型不配套（例如拿了别的档位/语种的字典）。

`initOcr` 的静态校验（任一失败返回 false + 错误码，不抛异常穿过脚本层）：

| 检查 | 错误码 |
|---|---|
| 配置字段范围（numThread/padding/maxSideLen/阈值等） | `OCR_INVALID_CONFIG` |
| modelsDir 不存在 / 未提供且无内嵌模型 | `OCR_MODEL_DIR_NOT_FOUND` / `OCR_MODEL_DIR_REQUIRED` / `OCR_MODEL_NOT_INCLUDED` |
| param/bin 缺失或为空文件 | `OCR_MODEL_NOT_FOUND` / `OCR_MODEL_EMPTY` |
| param 首行不是 NCNN magic `7767517` | `OCR_MODEL_INVALID` |
| keys 缺失 / 空行 / 与 rec 类别数不符 | `OCR_KEYS_NOT_FOUND` / `OCR_KEYS_INVALID` |
| NCNN 加载 det/rec 失败（转换、FP16、blob 名） | `OCR_DET_LOAD_FAILED` / `OCR_REC_LOAD_FAILED` |

建议用户自备模型包时另附 `model.json` 记录来源、档位、精度（FP16/FP32）、
SHA-256 与许可证；打包校验可据此核对，本模块运行时不强制要求该文件。

## 前后处理约定（与转换时对齐）

- det 输入：白边 padding → 长边缩放到 `maxSideLen`、边长取整到 32 的倍数 →
  BGR、CHW、ImageNet mean/std `[0.485,0.456,0.406]/[0.229,0.224,0.225]`。
- det 输出：概率图（`[1,1,H,W]` 或 `[H,W]`）；若输出是 logits（值域超出 0..1）
  自动做 sigmoid。阈值 `detThreshold=0.2` 二值化、连通域（8 连通）提框、
  框内平均概率 `< boxThreshold=0.45` 丢弃、unclip `1.4` 扩框（PP-OCRv6
  small 官方/参考 NCNN 管线默认值；unclip 距离按框面积×ratio/周长）、按阅读顺序排序。
  框为**轴对齐包围盒**，不是最小面积旋转框（见下方遗留项）。
- rec 输入：按框裁剪（竖排文本 `高 > 宽×1.5` 时顺时针旋转 90°）→ 高度固定
  `recHeight=48`、宽度按宽高比动态（16..`recMaxWidth=1600`，长行不横向
  挤压）→ BGR、CHW、
  `(v/255-0.5)/0.5` 归一化。
- rec 输出：`[T, C]` 或 `[1, T, C]`，贪心 CTC 解码；默认按 logits 处理（内部 softmax
  算置信度），若转换时已带 softmax 层，配置 `recOutputIsProbability: true`。
- blob 名默认 `in0` / `out0`（Paddle→ONNX→NCNN 常规转换）；自定义转换可用
  `detInputName` / `detOutputName` / `recInputName` / `recOutputName` 覆盖。
- 未包含方向分类（cls）模型：靠竖排启发式旋转，倒置文本暂不纠正。

## 假设的 feature-ncnn 接口（协调者对齐用）

本模块只依赖以下签名，`feature-ncnn` 落地时如有出入，只需改 `OcrEngine` 的
import 与 `options()` 映射：

```kotlin
package org.autojs.feature.ncnn

enum class NcnnBackend { AUTO, CPU, VULKAN }

data class NcnnOptions(
    val numThreads: Int = 2,
    val backend: NcnnBackend = NcnnBackend.AUTO,
    val inputName: String = "in0",
    val outputName: String = "out0",
    val inputChannels: Int = 3,
    val useFp16: Boolean = true,
)

class NcnnOutput(val data: FloatArray, val shape: IntArray)
// shape 示例：det [1, 1, H, W]，rec [1, T, C] 或 [T, C]

class NcnnNet {
    fun load(paramPath: String, binPath: String, options: NcnnOptions): Boolean
    fun forward(input: FloatArray, width: Int, height: Int): NcnnOutput
    // input 为 CHW float，通道数 = options.inputChannels
    fun release()
}
```

另外两个宿主层衔接点（不在本模块内）：脚本全局对象 `ocr.newOcr()` 的 Rhino 绑定、
`ocrImage(AutoImage, ...)` 到 `ocrBitmap(Bitmap, ...)` 的适配；未勾选 OCR 时的
`FEATURE_NOT_INCLUDED` 桩也由宿主层提供（本模块类存在即视为已勾选，`initOcr`
会向 `FeatureRegistry` 注册 `Feature.OCR`）。

## 真机验证项（遗留）

1. **模型转换与精度**：PP-OCRv6 small 转 NCNN FP16 后，与官方 ONNX 版在同一批
   截图上对照识别率、耗时、内存；确认 det/rec 的 blob 名、输入尺寸约束
   （det 动态尺寸、rec 动态宽度）在 NCNN 下成立。
2. **rec 输出语义**：确认输出是 logits 还是已 softmax（决定
   `recOutputIsProbability`）、shape 是 `[T,C]` 还是转置、类别数与 keys 的
   `+1/+2` 关系；用 golden 图片核对解码文本与置信度量级。
3. **det 输出语义**：确认概率图尺寸与输入一致、值域为概率还是 logits；
   在真实截图上调 `detThreshold/boxThreshold/unclipRatio/maxSideLen/padding`，
   尤其小字号、深色模式、低对比度场景。
4. **竖排/旋转文本**：验证旋转方向（当前顺时针 90°）与轴对齐框在斜排文本下的
   可用性；如不足，再补最小面积旋转框或 cls 方向模型。
5. **后端与性能**：`auto/cpu/vulkan` 在目标机型上的耗时与回退行为，rec 大量
   小图裁剪时 Vulkan 是否反而更慢；`numThread` 取值与发热。
6. **打包链路**：勾选/不勾选 OCR 时包体增量、内嵌 assets 模型解压与加载、
   打包独立 APK 中 `ocr.*` 全流程；未勾选时 `FEATURE_NOT_INCLUDED` 提示。
7. **坐标回映射**：padding + 缩放 + region 组合下结果框与原图文字的对齐误差
   （像素级抽查），以及横竖屏截图。
8. **稳定性**：长时间连续识别的内存/句柄泄漏、重复 init/release、多实例并存、
   脚本中途停止时宿主兜底释放。
