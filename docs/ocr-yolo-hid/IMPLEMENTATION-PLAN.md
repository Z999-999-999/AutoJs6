# 实施计划（AutoJs6 二开 + OCR/YOLO/HID 内置）

> 状态：执行草案。架构见 ARCHITECTURE.md，脚本 API 见 SCRIPT-API-SPEC.md，
> 验证清单见 PHASE0-CHECKLIST.md。

## 0. 已定版决策（不再反复）

- 单机版，基于 AutoJs6 二开；不做 PC/群控版。
- OCR、YOLO、HID 可勾选；本体开发与打包独立 APK 共用勾选配置。
- 单个 APK 内置打包，不做脚本 APK + 插件 APK 双包。
- 统一 NCNN；OCR 默认 PP-OCRv6 small FP16；YOLO 首版用现有 YOLOv8s NCNN 权重
  （`model.ncnn.param/.bin`，imgsz 640，conf 0.25，IoU 0.35，
  labels `["aixin", "pinglun"]`）；arm64-v8a 默认；后端 Auto CPU/Vulkan。
- 脚本 API 参考 EasyClick 写法：`ocr` / `yolov8Api` / `hidEvent` / `bleEvent`，
  脚本端传参，初始化/调用/释放/错误查询成套，返回类型统一。

## 1. 仓库与模块结构

```text
autojs6-fork/
├─ app/                      # 本体（开发版，含全部功能）
├─ inrt/                     # 打包模板（按功能矩阵预构建）
├─ feature-api/              # 永远包含：接口、注册表、FEATURE_NOT_INCLUDED 桩
├─ feature-ncnn/             # OCR/YOLO 共用 NCNN 运行时（arm64-v8a）
├─ feature-ocr/              # PP-OCRv6 small NCNN 实现 + 模型 assets
├─ feature-yolo/             # YOLOv8s 解码/NMS + 模型导入
├─ feature-hid/              # BLE/USB/网络 HID 通讯（纯 Kotlin 为主）
├─ script-api/               # JS 桥接：ocr / yolov8Api / hidEvent / bleEvent / features
├─ docs/                     # 脚本 API 文档（ocr/ yolo/ hid/）
├─ examples/                 # 可运行示例脚本
└─ types/                    # autojs6-extensions.d.ts
```

固件与协议独立仓库：`hid-firmware`（ESP32-S3）、`hid-protocol`（协议与测试向量）。

### 1.1 与上游 AutoJs6 6.8.1 结构的对齐（已核查源码目录）

- 上游为单仓库多模块：`app`（含 `src/app` 本体与 `src/inrt` 打包模板源码集）、
  `modules/*`（通用库）、`plugin-api/*`（插件协议 API）、
  `plugins/apk-builder-template`（打包模板插件）、`test-apps/*`（一致性测试）。
- `plugin-api` 已有 `yolo-api`、`paddle-ocr-api`、`paddle-ocr-engine`、
  `paddle-ocr-onnx-engine`、`rapid-ocr-engine`、`opencv-api`、
  `apk-builder-template` 等模块：内置化时优先复用其接口定义，
  把 provider 实现从独立插件 APK 改为同进程模块，而不是另起一套协议。
- 新增功能模块建议放在 `modules/feature-api`、`modules/feature-ncnn`、
  `modules/feature-ocr`、`modules/feature-yolo`、`modules/feature-hid`，
  并在 `settings.gradle.kts` 注册；`app` 本体全量依赖，
  `inrt` 模板按功能矩阵用 product flavor / 条件依赖裁剪。
- 脚本桥接（`ocr` / `yolov8Api` / `hidEvent` / `bleEvent`）挂在
  `app/src/main` 的脚本运行时注册处，本体与 inrt 共用同一注册代码。
- 构建要求（上游 version.properties）：compile/target SDK 37、min SDK 24、
  JDK 17–26（建议 21+）。

## 2. 功能勾选与打包

- 项目配置 `project.json` 增加 `features: { ocr, yolo, hid }`，
  schema 见 schemas/project-features.schema.json。
- 本体开发设置与打包界面共用同一份勾选；打包时扫描脚本
  `ocr.` / `yolov8Api.` / `hidEvent.` / `bleEvent.` 自动预勾选。
- 打包模板矩阵：3 个开关共 8 种组合，CI 预构建；
  手机端按勾选选模板、注入脚本与模型、改包名/应用名、签名。
- 未勾选功能不进包体：无代码、无 native 库、无模型、无相关权限
  （如未勾 HID 不声明蓝牙权限）。
- 勾选后独立 APK 必须离线可运行：模型默认内嵌 assets，
  外部路径模型仅作开发期选项。

## 3. 分阶段任务

### Phase 0：可行性验证（先做，见 PHASE0-CHECKLIST.md）

1. AutoJs6 6.8.1 本体与 inrt 模板可构建、可打包 hello-world 独立 APK。
2. PP-OCRv6 small NCNN FP16 与官方 ONNX 对照精度/耗时/内存。
3. 现有 YOLOv8s NCNN 权重直接导入，golden 图片验证解码与 NMS。
4. NCNN CPU/Vulkan 在 OCR det/rec、YOLO 上测速，定 Auto 策略。
5. 功能开关原型：都不勾 / 只勾 YOLO / 全勾三模板包体与权限差异。
6. ESP32-S3 BLE GATT + BLE HID 共存与落点精度；USB HID Digitizer 绝对坐标。
7. 许可证审计：AutoJs6、OCR/YOLO 插件与模型、固件参考代码。

### Phase 1：功能模块与脚本 API

1. `feature-api` + 注册表 + 未勾选桩 + `features.isAvailable()`。
2. `feature-ncnn` 共用运行时封装（加载、线程、Vulkan 开关、错误码）。
3. `feature-yolo`：`yolov8Api` 全套方法，兼容现有脚本参数。
4. `feature-ocr`：`ocr` 全套方法，PP-OCRv6 small 默认。
5. `feature-hid`：`hidEvent`/`bleEvent`，先 BLE，再 USB/网络。
6. 示例脚本与文档同步交付；每个 API 有文档页与示例。

### Phase 2：打包矩阵与发布

1. CI 预构建 8 种 inrt 模板，校验包体增量与权限清单。
2. 打包界面勾选 UI + 脚本扫描预勾选 + 模型内嵌/外置选择。
3. 本体开发者版/精简版分发；离线模板策略定版。
4. 首个公开版本：文档、示例、固件、刷机说明齐全。

## 4. 验收标准

- 只勾 YOLO 打包的 APK：含 YOLO 代码与模型，不含 OCR 模型与蓝牙权限，
  独立安装后示例脚本可检出 `aixin/pinglun`。
- 全勾打包的 APK：OCR、YOLO、HID 示例均可离线运行。
- 都不勾打包的 APK：调用 `ocr/yolov8Api/hidEvent` 抛 `FEATURE_NOT_INCLUDED`
  并提示勾选位置，包体最小。
- 脚本 API 文档与 `types/autojs6-extensions.d.ts` 一致，
  示例脚本与文档示例一致。
