# Phase 0 验证清单：AutoJs6 二开 + OCR/YOLOv8/HID 单 APK 内置

> 目标：在写正式代码前，用最小原型验证四件最不确定的事。
> 决策已定：单机版、AutoJs6 6.8.1 Fork、OCR/YOLOv8/HID 可勾选、单个 APK 内置打包。

## A. 基座可构建

- [ ] Fork AutoJs6 6.8.1，本地 Android Studio 能编译 `app` 并安装到目标机
- [ ] 编译 inrt 模板（`inrt:assemble` 或 6.8 的 APK Builder Template 插件链路），
      用本体把一个 hello-world 脚本打包成独立 APK 并成功安装运行
- [ ] 记录：JDK / SDK / NDK / CMake 版本，目标机 Android 版本与品牌
- 通过标准：本体能跑脚本，打包 APK 能独立跑脚本

## B. OCR / YOLO 现状摸底

- [ ] 在本体中安装官方 OCR 插件，跑通截图 OCR 示例，记录耗时与模型档位
- [ ] 找到 YOLO 插件源码仓库，确认：
  - [ ] 模型格式（ONNX / NCNN）、输入尺寸、是否支持自定义模型与类别文件
  - [ ] 推理引擎与 OCR 是否共用 ONNX Runtime，还是各带一份 native 库
  - [ ] 插件与模型权重的许可证（尤其 Ultralytics 系 AGPL）
- [ ] 验证现状：打包应用中调用 `yolo` 是否报 `PACKAGED_APP_UNAVAILABLE`，
      OCR 在打包应用中是否可用、需要勾选什么
- [ ] 验证推荐配置：PP-OCRv6 small NCNN FP16 与官方 ONNX 版做精度、耗时、内存、稳定性对照
- [ ] 验证已确认配置：直接导入用户现有 YOLOv8s NCNN `model.ncnn.param/.bin`，按脚本参数 `imgsz=640`、conf `0.25`、IoU `0.35`、bindCpu `ALL`、Vulkan 关闭、labels `["aixin", "pinglun"]` 验证 raw 输出解码、NMS、权重精度与耗时；YOLO26 仅预留后续 profile
- [ ] 对比 NCNN CPU / Vulkan 在 OCR det、OCR rec、YOLO 上的实际速度，确定 Auto 后端选择策略
- 通过标准：明确 OCR/YOLO 各自的代码、native 库、模型文件清单及体积

## C. 单 APK 内置原型（核心验证）

用 Gradle 功能开关做一个最小模板矩阵原型，只验证机制，不追求完整功能：

- [ ] 新建模块：`feature-api`、`feature-ncnn`、`feature-ocr`、`feature-yolo`、`feature-hid`
      （先放空实现或最小实现，如 yolo 返回固定框、hid 只做日志）
- [ ] inrt 模板按开关组合构建出至少 3 个模板：
      `template-base`（都不勾）、`template-yolo`（只勾 YOLO）、`template-all`（全勾）
- [ ] 本体打包时按 `project.json` 的 `features` 勾选选择模板，注入脚本并签名
- [ ] 验证：不勾 YOLO 的包里没有 YOLO 的 dex/.so/模型，体积明显更小；
      勾了 YOLO 的包能独立安装并调用 `yolo.*`；未勾选却调用时报 `FEATURE_NOT_INCLUDED`
- [ ] 验证 Manifest 差异：勾 HID 的包有蓝牙权限，不勾的没有
- 通过标准：一个 APK、按勾选增减功能、独立运行，三点同时成立

## D. HID 硬件原型

- [ ] ESP32-S3 开发板（双 USB-C 口优先）到手，能刷机、看日志
- [ ] 无线形态：ESP32 同时提供自定义 GATT 服务 + BLE HID 鼠标/键盘，
      同一台手机既发指令又接收 HID 输入，验证点击落点与校准精度
- [ ] 有线形态：ESP32 以 USB HID Digitizer 接入手机，验证绝对坐标点击、
      滑动、多点触控、横竖屏旋转后的坐标映射
- [ ] 记录目标机品牌/Android 版本下的兼容情况（指针加速、BLE Digitizer 支持等）
- 通过标准：至少一种形态能稳定完成 click / swipe / key，且断连后触点自动释放

## E. 许可证审计

- [ ] AutoJs6 本体 LICENSE 与上游 Auto.js 条款（MPL-2.0 及可能的非商业条款）
- [ ] OCR 插件、YOLO 插件、OpenCV、ONNX Runtime 的许可证
- [ ] YOLOv8 代码与权重（AGPL-3.0）的分发影响；必要时评估 YOLOX 等替代
- [ ] 固件参考项目（BlueHIDFlow / esp32-iphone-agent / PocketHID）的许可证
- 通过标准：形成一份可分发清单，明确哪些能进开源仓库、哪些只能用户自备

## 产出

- [ ] 四项验证的结论回填到 ARCHITECTURE.md，更新风险表
- [ ] 确定 MVP 范围：先做哪种 HID 形态、OCR/YOLO 模型档位、模板分发方式（下载/随本体）

## 进度记录

- 2026-12-20：YOLO 插件源码与许可证核查完成，见 YOLO-PLUGIN-AUDIT.md。
  插件为 AutoJs6-Plugin-Yolo-NCNN（MPL-2.0，NCNN 后端，不内置模型）；
  YOLOv8 兼容性与双运行时体积仍待实测。
- 2026-12-20：根据“最新、性能强、包不要特别大、模型用户自定义训练”的取向，
  ARCHITECTURE.md 新增推荐配置：统一 NCNN，默认 PP-OCRv6 small FP16 +
  arm64-v8a + Auto CPU/Vulkan。用户已接受这些建议，但 YOLO 首版改用已有参数与现成权重的
  YOLOv8s，YOLO26 作为后续可选升级；现成权重已是 NCNN param/bin，可直接导入，
  输入尺寸、类别数和权重精度待确认，整体配置仍需 Phase 0 实测。
