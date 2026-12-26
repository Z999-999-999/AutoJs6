# YOLO 插件源码与许可证核查报告

> 核查日期：2026-12-20
> 对象：SuperMonster003/AutoJs6-Plugin-Yolo-NCNN（master，版本 0.2.1）
> 方法：阅读仓库 README、LICENSE、THIRD_PARTY_NOTICES、模型许可政策与构建配置；未构建、未运行其代码。

## 1. 结论速览

- 插件源码存在且公开：`AutoJs6-Plugin-Yolo-NCNN`，MPL-2.0。
- 它不是 ONNX 方案，而是 **Tencent NCNN** 后端；这意味着与 OCR 的 ONNX Runtime
  不是同一套运行时，单 APK 内置时两个运行时可能同时进包（见第 5 节决策点）。
- 插件 **不内置任何模型**，模型由用户自备并以目录形式传入；
  因此插件本身的许可证干净，模型许可证由使用者/分发者承担。
- 官方定位是 YOLO11 detect；YOLOv8 输出张量形状相同，但清单工具固定校验
  YOLO11 档位，YOLOv8 模型能否直接使用需要真机/导出实测，不能默认兼容。
- 插件尚未发布公开 Release、未进官方插件索引，且要求与宿主同证书签名；
  对我们的 Fork 单 APK 路线，这意味着应抽取其推理与解码代码做同进程内置，
  而不是原样依赖插件形态。

## 2. 插件基本情况

| 项目 | 内容 |
|---|---|
| 仓库 | SuperMonster003/AutoJs6-Plugin-Yolo-NCNN |
| 版本 | 0.2.1（versionCode 41），协议版本 1.0 |
| 后端 | Tencent NCNN 20260526，CPU 推理（不支持 Vulkan/GPU） |
| 任务 | 仅 detect；不支持分割、姿态、OBB、分类、跟踪 |
| 解码器 | 仅 `ultralytics-detect`，未知解码器直接拒绝 |
| 输入 | 640x640 letterbox，RGBA_8888，manifest v1 固定档位 |
| 输出 | 标签 + 置信度 + 像素坐标边界框；单会话串行，并发 detect 直接失败 |
| ABI | arm64-v8a、armeabi-v7a、x86、x86_64，含 universal 包 |
| 运行形态 | 独立 `:provider` 进程，Binder/AIDL，受签名权限 `org.autojs.permission.PLUGIN` 保护 |
| 宿主要求 | AutoJs6 6.8.0+（build 5275+），且与插件同证书签名 |
| 发布状态 | 仓库公开，但无公开 Release、未收录官方插件索引；测试包需手动授权启用 |

脚本 API：`yolo.load(modelDir, options)` 打开会话，`detector.detect(image, options)`
执行检测，`detector.close()` 释放；另有 `yolo_detect` 插件工具供 MCP/Agent 调用。

## 3. 模型格式与自定义模型

模型目录固定三个文件：

```text
models/<name>/
|-- model.json          # Model Manifest v1：输入输出声明、标签、长度与 SHA-256
|-- model.ncnn.param
`-- model.ncnn.bin
```

- 导出方式：Ultralytics `yolo export format=ncnn imgsz=640`。
- 自定义类别：manifest 声明标签，支持 1–256 类，官方与自训练模型同等对待。
- 校验严格：打开会话时核验文件长度与 SHA-256，运行时核验 NCNN 图输出形状
  `[1, 4 + N, 8400]`，不符以 `MODEL_REJECTED` 拒绝，不做猜测式兼容。
- 仓库提供 manifest 生成工具，可从 Ultralytics `metadata.yaml` 生成 `model.json`，
  但工具固定校验 YOLO11 / detect / 640 / batch / 标签档位。

### YOLOv8 兼容性（待实测）

- YOLOv8 detect 在 640 输入下输出形状同为 `[1, 4 + N, 8400]`，解码逻辑理论上可复用。
- 但插件文档与工具均以 YOLO11 为档位，manifest 生成与校验可能拒绝 YOLOv8 元数据。
- Phase 0 需实测：导出 yolov8n NCNN 模型 → 生成/手写 manifest → 真机 detect；
  若被拒，评估在 Fork 中放宽档位校验（增加 `yolov8-detect` profile）的改动量。

## 4. 许可证清单

| 组件 | 许可证 | 对我们的含义 |
|---|---|---|
| 插件源码 | MPL-2.0 | 可 Fork、修改、分发；修改过的文件需继续以 MPL-2.0 提供源码，保留声明 |
| Tencent NCNN 20260526 | BSD-3-Clause（含其上游第三方声明） | 可商用、可闭源分发；需保留版权与许可声明，不得用腾讯名义背书 |
| Kotlin 运行时 | Apache-2.0 | 保留许可文本即可 |
| AutoJs6 协议 AAR（common/protocol-wire/yolo/plugin-tool） | MPL-2.0 | 同插件源码处理；单 APK 内置时这些 AAR 的去留需一并梳理 |
| 模型权重 | **不随插件分发**，保留来源许可 | 见下方 Ultralytics 条款；转换格式不改变模型许可 |
| AutoJs6 本体 | MPL-2.0（GitHub 标识） | 上游 Auto.js 的附加条款仍需单独审计（见 PHASE0 清单 E） |

### Ultralytics YOLOv8 / YOLO11 模型许可（重点）

- Ultralytics 官方口径：YOLOv8、YOLO11 等代码与模型为 **AGPL-3.0**，
  且其主张 AGPL 覆盖训练代码产生的模型权重，包括自训练/微调模型。
- 免费使用的条件是整个项目以 AGPL-3.0 开源；闭源、商业产品、内部工具、
  SaaS、嵌入式分发需购买 Ultralytics Enterprise License。
- 插件的模型许可政策与此一致：模型转换到 NCNN 不改变许可，
  插件不授予任何模型再分发权利，分发者自行确认权利。
- 对本项目的实际影响：
  - 若项目整体以 AGPL-3.0 开源，可内置/分发 Ultralytics 模型；
  - 若想保持 MPL-2.0 等宽松协议或允许闭源打包分发，
    则**不要在仓库和默认包体中内置 Ultralytics 权重**，
    改为用户自备模型（与插件现状一致），并在文档中明示模型许可责任；
  - 长期可评估 YOLOX、RT-DETR 等宽松协议模型作为默认模型，
    保持同一 `yolo.*` API 与 manifest 机制。

> 以上为工程侧的许可证梳理，不构成法律意见；正式分发前建议再做一次完整审计。

## 5. 对单 APK 内置方案的影响

1. **双运行时问题**：OCR 走 ONNX Runtime，YOLO 走 NCNN。
   同时勾选 OCR+YOLO 时，两个 native 运行时都会进包。
   选项：(a) 接受双运行时，换取复用现有插件代码；
   (b) 把 YOLO 改写为 ONNX 实现与 OCR 共用运行时，工作量大但包体更干净；
   (c) OCR 改走 NCNN 版 RapidOCR 与 YOLO 共用 NCNN，需评估精度与维护。
   建议 Phase 0 先实测双运行时在 arm64 下的体积增量再决定。
2. **抽取而非依赖插件**：把 provider 的推理、解码、manifest 校验代码抽为
   `feature-yolo` 同进程模块，去掉同证书签名、插件中心启用、跨进程 Binder 约束；
   脚本 API `yolo.load/detect/close` 保持不变。
3. **模型不进默认包体**：勾选 YOLO 只带代码与 NCNN 运行时；
   模型由项目 assets 提供（用户自备或自训练），打包界面可选择模型目录，
   避免默认分发 AGPL 权重。
4. **进程隔离取舍**：插件原设计用独立进程隔离 native 崩溃；
   同进程内置后 native 异常可能拖垮脚本进程，需在文档中明示，
   或保留可选的独立进程模式作为高级选项。

## 6. 待办（回填 Phase 0 清单 B/E）

- [ ] YOLOv8n 导出 NCNN 并实测 manifest 生成与 detect 兼容性
- [ ] 实测 arm64 下 NCNN 运行时 + ONNX Runtime 的体积增量
- [ ] 决定双运行时取舍（接受 / YOLO 改 ONNX / OCR 改 NCNN）
- [ ] AutoJs6 本体与上游 Auto.js 附加条款审计
- [ ] 确定项目协议与默认模型策略（是否内置权重）
