# OCR / YOLO / HID 内置功能

AutoJs6 二开项目：单机版安卓自动化，OCR、YOLO、HID 可勾选内置，
打包为单个 APK。脚本 API 参考 EasyClick 写法，脚本端传参。

## 文档

- [架构蓝图](ARCHITECTURE.md)
- [脚本 API 规范](SCRIPT-API-SPEC.md)：`ocr` / `yolov8Api` / `hidEvent` / `bleEvent`
- [实施计划](IMPLEMENTATION-PLAN.md)
- [Phase 0 验证清单](PHASE0-CHECKLIST.md)
- [YOLO 插件核查](YOLO-PLUGIN-AUDIT.md)
- [YOLO API 草案](YOLO-API-DRAFT.md)
- [官方接口文档覆盖核查](OFFICIAL-API-COVERAGE.md)：官方 `api/` 209 页全索引与实现注册表对照、差异清单

## 示例

- OCR：`examples/ocr-yolo-hid/ocr.js`（打包勾选：OCR）
- YOLO：`examples/ocr-yolo-hid/yolo.js`（打包勾选：YOLO）
- HID：`examples/ocr-yolo-hid/hid.js`（打包勾选：HID）

类型声明见 `types/autojs6-extensions.d.ts`，
功能勾选配置 schema 见 `schemas/project-features.schema.json`。
未勾选对应功能却调用接口会抛 `FEATURE_NOT_INCLUDED`。
