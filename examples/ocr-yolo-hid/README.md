# OCR / YOLO / HID / IME 示例

本目录是 OCR、YOLO、HID 三个可勾选功能模块与默认内置输入法（IME）的脚本示例，单独成夹、
随仓库内置。每个 `.js` 都是可直接在 AutoJs6 里运行的完整脚本
（`function main() { ... } main();`），不是代码片段；改掉脚本顶部
标出的配置（模型路径、主控地址等）即可跑。

## 示例一览

| 文件 | 内容 | 需要勾选 | 前置条件 |
|---|---|---|---|
| [`ocr.js`](ocr.js) | 截屏 → PP-OCRv6 small 识别全部文字并打印坐标 | OCR | 录屏权限；模型已内置，无需自备 |
| [`yolo.js`](yolo.js) | 截屏 → YOLOv8s NCNN 检出并打印类别/置信度/框 | YOLO | 录屏权限；自备 NCNN 权重放脚本目录 |
| [`hid.js`](hid.js) | HID 点击/双击/长按/滑动/多点触摸/系统键 | HID | 主控已启动（见下），改 `transport` 切换通道 |
| [`ocr-yolo-hid.js`](ocr-yolo-hid.js) | 综合：OCR 找文字 → HID 点击其中心（找不到则 YOLO 找图标点击） | OCR + YOLO + HID | 上三者全部 |
| [`ime.js`](ime.js) | 脚本模式不弹键盘 → 输入中文 → 回车发送 | 无需勾选（默认内置） | 抽屉「输入法」开启并设为默认（只需一次） |
| [`cloud.js`](cloud.js) | 云控任务：params/进度/日志/协作停止（中控下发源码示例） | 云控 | 打包勾云控并填中控地址预设；本地可直接跑（占位模式） |
| [`wrapper-smoke.js`](wrapper-smoke.js) | 无模型冒烟：验证实例面、错误返回、释放幂等 | OCR + YOLO | 无（故意用不存在的模型路径测错误面） |

## 通用约定

- **勾选**：本体开发全开时直接跑；打包独立 APK 时在打包页勾选对应
  功能（脚本里出现 `ocr.` / `yolov8Api.` / `hidEvent.` 会自动预勾选，
  可手动增减）。未勾选却调用会抛 `FEATURE_NOT_INCLUDED`，脚本可用
  `features.isAvailable("ocr" | "yolo" | "hid")` 预检——示例开头都做了；
  `features.hidTransports()` 可查本包实际打包的 HID 通道子集。
- **生命周期**：初始化只在脚本开头做一次，不要每次识别/检测都重新
  初始化；用完显式释放（`releaseAll()` / `release()` / `close()`），
  脚本停止时运行时也会自动兜底释放。
- **返回**：初始化与动作返回 `boolean`，失败原因用 `getErrorMsg()`
  查询（无错误为 `null`）；识别/检测返回结构化数组，无结果为 `[]`。
- **截屏**：OCR/YOLO 示例先 `images.requestScreenCapture(false)` 拿
  录屏授权，再 `images.captureScreen()`；识别的是运行那一刻的屏幕，
  先把目标 App 切到前台再跑。

## OCR（`ocr.js`）

默认 PP-OCRv6 small + NCNN，模型已打包进 APK assets，脚本不用传
模型路径。示例用的是真机验证过的默认口径：`backend: "cpu"`
（Vulkan 为 opt-in）、`useFp16: false`、`maxSideLen: 768`。识别
结果项为 `{ label, confidence, x, y, width, height, center: {x, y} }`
（左上角坐标 + 宽高 + 中心点，`center` 可直接用于点击）。注意
`backend` 要显式传 `"cpu"`：未传时当前实现回退 `"auto"`（见
SCRIPT-API-SPEC §7 清单第 1 条）。自备模型时传
`modelsDir` 指向外部模型目录即可覆盖内置模型。

## YOLO（`yolo.js`）

权重不内置（避免把某个场景的模型塞进所有人的包），脚本端传参加载
自备的 NCNN 权重：把 `model.ncnn.param` + `model.ncnn.bin` 放到
手机脚本目录（示例默认 `/sdcard/脚本/`，改成你的实际路径）。
`getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold,
bindCpu, useVulkan, labels)` 的 `labels` 顺序必须与训练时一致，
类别数写错会导致检出恒为 0——示例里是抖音界面专用模型的真实
6 类 `aixin/pinglun/2/3/4/share`（点赞/评论/收藏/转发/关注/分享），
换自己的模型时把这组标签和阈值一起换掉。预处理默认
`letterbox` + `rgb`；检出为 0 时先看示例里打印的
`getLastRawStats()` 原始输出统计，再考虑改
`config["preprocess"] = "stretch"` / `config["channelOrder"] = "bgr"`
重新 init 对比。检测结果项为
`{ name, label, classId, confidence, left, top, right, bottom, width,
height, center: {x, y} }`（`label` 是 `name` 别名）。

## HID（`hid.js`）

三条通道共用同一套 `hidEvent` 接口，只改 `transport` 一个变量，
后面的点击/滑动/按键代码完全不用动：

| `transport` | 形态 | 主控端启动 | 脚本配置 |
|---|---|---|---|
| `"network"` | 手机经 WebSocket 连主控（同局域网或公网） | `python3 cli.py serve-backend --host 0.0.0.0 --port 8770`（WS 内置面板进程 :8765，见 `hid-host/README.md`） | `centerUrl: "ws://<主控IP>:8765"` + `token: "<面板显示的 token>"` |
| `"usb"` | Ubuntu 主机 USB 直连手机，accessory 数据通道 | `python3 cli.py serve-usb ...` | 无需地址，手机上点授权弹窗 |
| `"ble"` | 手机作 GATT 客户端连 BLE HID 盒 / 主控蓝牙服务 | `python3 cli.py serve-ble`（需 `pip install bless`） | `deviceName: "autojs-hid-ble"`（或 MAC 地址） |

示例默认 `transport = "network"`，把 `centerUrl` 改成你的主控地址
即可；切 USB/蓝牙只改这一行。坐标为屏幕像素坐标。脚本停止、连接
断开时会自动 `stopAll` 释放全部触摸点与按键，不会粘连。

> ⚠️ **安全红线**：USB 通道切 accessory 模式由主控端发起，可能断开
> ADB。手机/服务器不在手边、没人能现场恢复时不要激活；蓝牙首次
> 配对同理，等人在场再做。

## 综合示例（`ocr-yolo-hid.js`）

把三者串起来的最小闭环：截屏 → OCR 找目标文字（默认找「关注」，
改 `TARGET_TEXT`）→ HID 点击其中心；OCR 没找到时退到 YOLO 找
点赞图标 `aixin` 点击。坐标换算、找不到时的处理、资源释放都在
脚本里，是写真实脚本的起点。

## 验证状态（诚实口径）

- OCR、YOLO：已真机验证（PP-OCRv6 small 识别、YOLOv8s 6 类检出）。
- HID `network`：已真机验证（WS 远程真注入，click/swipe 落点生效）。
- HID `usb`：已真机验证（USB 直连 init/滑动/点击全通，五点落点
  偏差 <1 像素）。
- HID `ble`：代码 + 单元测试完成，真机配对/注入待人在场验证；
  首次连接先在抽屉「HID 连接」选蓝牙 BLE 点连接授予蓝牙权限。

更完整的接口与打包说明见
[`docs/ocr-yolo-hid/SCRIPT-API-SPEC.md`](../../docs/ocr-yolo-hid/SCRIPT-API-SPEC.md)、
[`docs/ocr-yolo-hid/IME.md`](../../docs/ocr-yolo-hid/IME.md)、
[`docs/ocr-yolo-hid/PACKAGING.md`](../../docs/ocr-yolo-hid/PACKAGING.md)、
[`docs/ocr-yolo-hid/README.md`](../../docs/ocr-yolo-hid/README.md)（文档索引）、
[`hid-host/README.md`](../../hid-host/README.md)。
