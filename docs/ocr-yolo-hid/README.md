# OCR / YOLO / HID / IME 内置功能

AutoJs6 二开项目：单机版安卓自动化，OCR、YOLO、HID 可勾选内置，
打包为单个 APK；双模式输入法（IME）默认内置。脚本 API 参考 EasyClick
写法，脚本端传参。

## 新增功能 API（按类型二级目录）

### 识别类

- [OCR 文字识别](api/ocrNcnn.md)
- [YOLO 目标检测](api/yoloNcnn.md)

### 控制类

- [HID 外设控制 hidEvent](api/hidEvent.md)
- [双模式输入法 ime](api/ime.md)（另见 [IME.md](IME.md)）

### 云控类

- [云控任务脚本 cloud](api/cloudScript.md)
- [云控模式设计](CLOUD-CONTROL-DESIGN.md)

### 打包类

- [功能预检 features](api/features.md)
- [功能勾选与单 APK 打包](PACKAGING.md)

### 规范汇总

- [脚本 API 规范](SCRIPT-API-SPEC.md)

## 文档（现行口径）

- [脚本 API 规范](SCRIPT-API-SPEC.md)：`ocr.newOcr()` / `yolov8Api` /
  `hidEvent` / `bleEvent` / `features` / `ime` 逐方法参数、默认值、
  返回值与错误码（正式版，含已知不一致清单）
- [内置双模式输入法](IME.md)：正常拼音模式 / 脚本模式、`ime` 接口
- [语燕词库与许可来源清单](YUYAN-LICENSE-INVENTORY.md)：组件出处/许可证/再分发标注，存疑项待维护者定
- [功能勾选与单 APK 打包](PACKAGING.md)：project.json 勾选、8 模板矩阵、
  权限、模型内嵌/外置、包体实测、全功能模板按勾选裁剪（§9）
- [官方 API 文档覆盖索引](OFFICIAL-API-COVERAGE.md)：上游官方接口文档的覆盖情况
- [完成度与真机调试清单](STATUS.md)：验证状态与真机记录（诚实口径）
- [云控模式设计](CLOUD-CONTROL-DESIGN.md)：打包内置云控、长驻任务下发（设计稿，未实现）
- [打包减少特征设计](PACKAGING-ANTIFINGERPRINT-DESIGN.md)：随机包名/证书/组件类名评估与分期（设计稿，未实现）
- [CI 编译验证](CI.md)

## 文档（历史/调研，口径可能陈旧）

以下保留早期方案与调研过程，与现行实现冲突时以上面现行文档为准：

- [架构蓝图](ARCHITECTURE.md)（方案草案，含已放弃的 ESP32/ONNX 设想）
- [实施计划](IMPLEMENTATION-PLAN.md)
- [Phase 0 验证清单](PHASE0-CHECKLIST.md)
- [HID 安卓端 + 脚本桥接](HID-ANDROID-BRIDGE.md)（staging 说明，蓝牙等状态已过期）
- [HID 开源方案调研](HID-RESEARCH.md)
- [YOLO 插件核查](YOLO-PLUGIN-AUDIT.md)
- [YOLO API 草案](YOLO-API-DRAFT.md)（已被脚本 API 规范 §3 取代）

主控端（Ubuntu HID host）说明见 [`hid-host/README.md`](../../hid-host/README.md)。

## 示例

`examples/ocr-yolo-hid/` 单独成夹、随仓库内置，每份都是可直接运行的完整脚本：

- OCR：`examples/ocr-yolo-hid/ocr.js`（打包勾选：OCR）
- YOLO：`examples/ocr-yolo-hid/yolo.js`（打包勾选：YOLO）
- HID：`examples/ocr-yolo-hid/hid.js`（打包勾选：HID）
- IME：`examples/ocr-yolo-hid/ime.js`（无需勾选，默认内置）
- 综合：`examples/ocr-yolo-hid/ocr-yolo-hid.js`（OCR + YOLO + HID）
- 冒烟：`examples/ocr-yolo-hid/wrapper-smoke.js`（无模型验证实例面/错误面）
- 示例说明：`examples/ocr-yolo-hid/README.md`

类型声明见 `types/autojs6-extensions.d.ts`，
功能勾选配置 schema 见 `schemas/project-features.schema.json`。
未勾选对应功能却调用入口接口会抛 `FEATURE_NOT_INCLUDED`，
脚本可用 `features.isAvailable("ocr" | "yolo" | "hid")` 预检、
`features.hidTransports()` 查本包打包的 HID 通道。

## 全部文档分类目录（在线文档）

在线文档全部 215 页已按类型分二级目录（一级大类 → 二级子类 → 页面），
入口：<https://z999-999-999.github.io/AutoJs6-Documentation/>，左侧边栏展开查看。
分类与页数：

| 一级分类 | 页数 |
|---|---:|
| 入门与文档 | 12 |
| 新增功能（OCR / YOLO / HID / 云控） | 10 |
| 脚本基础 | 33 |
| 自动化控制 | 14 |
| UI 界面 | 29 |
| 图像与识别 | 15 |
| 文件与存储 | 20 |
| 网络与通信 | 19 |
| 设备与系统 | 16 |
| 应用与通知 | 9 |
| 多媒体 | 15 |
| 文本与语言 | 17 |
| 插件与运行时 | 6 |
| **合计** | **215** |

二级子类：开始使用/项目与配置；识别/控制/云控/打包；
全局引擎/语言扩展/并发流程/控制台调试；无障碍控件/按键任务；
界面基础/Compose/ImGui；图像颜色/识别AI；文件压缩/存储数据库/文档表格；
HTTP-Web/邮件；设备设置/系统终端；应用/通知；音视频/语音；
文本工具/中文国际化；插件/多语言运行时。页面链接不变。
