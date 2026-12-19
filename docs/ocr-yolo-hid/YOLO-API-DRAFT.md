# YOLO 脚本 API 草案（YOLOv8s NCNN）

> 状态：设计草案，未实现。
> 目标：让已有闭源软件脚本中的 YOLO 参数能平滑迁移到 AutoJs6 二开项目，
> 同时提供更清晰的对象式配置 API。

## 已确认的现有脚本参数

闭源软件示例中的调用：

```javascript
let config = yolov8s.getDefaultConfig(
  "yolov8s-640", 640, 0.25, 0.35, "ALL", 0,
  ["aixin", "pinglun"]
);
let ok = yolov8s.initYoloModel(
  config,
  "/sdcard/model.ncnn.param",
  "/sdcard/model.ncnn.bin"
);
let result = yolov8s.detectBitmap(bitmap, ["pinglun"]);
yolov8s.release();
```

参数含义：

| 位置 | 示例值 | 含义 |
|---|---|---|
| `model_name` | `"yolov8s-640"` | 模型名称/标识 |
| `input_size` | `640` | 训练与推理 `imgsz` |
| `box_thr` | `0.25` | 置信度阈值 |
| `iou_thr` | `0.35` | IoU/NMS 阈值 |
| `bind_cpu` | `"ALL"` | CPU 绑定策略：`ALL` / `BIG` / `LITTLE` |
| `use_vulkan_compute` | `0` | 是否启用 Vulkan：`1` 启用，`0` 关闭 |
| `obj_names` | `["aixin", "pinglun"]` | 训练类别名，顺序必须与模型输出类别顺序一致 |

结论：类别、输入尺寸、阈值、CPU 绑定和 Vulkan 开关都可以在脚本端传参；
`model.json` / labels 文件只是为了打包、校验和复用，不是运行时必需的唯一来源。

## 推荐的新 API

```javascript
let detector = yolo.create({
  family: "yolov8",
  variant: "s",
  name: "yolov8s-640",
  paramPath: "/sdcard/model.ncnn.param",
  binPath: "/sdcard/model.ncnn.bin",
  imgsz: 640,
  confThreshold: 0.25,
  iouThreshold: 0.35,
  bindCpu: "ALL",          // ALL | BIG | LITTLE
  backend: "auto",         // auto | cpu | vulkan
  numThreads: 4,
  labels: ["aixin", "pinglun"]
});

let bitmap = images.captureScreen();
let results = detector.detect(bitmap, {
  classes: ["pinglun"]     // 可选：只返回指定类别；不传则返回全部
});

results.forEach(r => {
  log(r.label, r.confidence, r.bounds, r.center);
});

detector.close();
```

设计要点：

- `labels` 顺序决定类别 ID 映射，初始化时校验 `labels.length` 与模型输出通道 `4 + nc`。
- `backend: "auto"` 是本项目默认；迁移旧脚本时若显式传 `useVulkanCompute: 0`，应尊重 CPU 模式。
- `detect` 返回结构化数组，不返回 JSON 字符串；每项至少包含
  `label`、`classId`、`confidence`、`bounds`、`center`。
- 支持多实例；`close()` 释放 NCNN Net 与 Vulkan 资源，脚本退出时自动兜底释放。
- 模型可来自外部路径、项目 assets 或打包内嵌 assets；脚本 API 不因模型来源不同而改变。

## 兼容层（可选）

为降低迁移成本，可提供与现有脚本接近的兼容入口：

```javascript
let yolov8s = yolov8Api.newYolov8();
let config = yolov8s.getDefaultConfig(
  "yolov8s-640", 640, 0.25, 0.35, "ALL", 0,
  ["aixin", "pinglun"]
);
let ok = yolov8s.initYoloModel(
  config,
  "/sdcard/model.ncnn.param",
  "/sdcard/model.ncnn.bin"
);
let result = yolov8s.detectBitmap(bitmap, ["pinglun"]);
yolov8s.release();
```

兼容层只做参数映射，内部统一转到新 API；新项目文档优先推荐对象式配置。
