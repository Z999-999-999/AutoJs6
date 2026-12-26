# 功能预检（features）

打包勾选决定功能是否进包：OCR/YOLO/HID/云控可勾选，IME 默认内置。
全局对象永远存在，未勾选调用入口抛 `FEATURE_NOT_INCLUDED`，
脚本先预检给出可读提示。

## 函数列表

| 函数 | 说明 |
|---|---|
| `features.isAvailable(feature)` | 功能是否打包可用 |
| `features.hidTransports()` | 本包 HID 通道列表 |

### features.isAvailable(feature)

```javascript
let ok = features.isAvailable(feature);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| feature | string | 是 | - | `"ocr"`/`"yolo"`/`"hid"`/`"cloud"` 小写 |

**返回值**：`boolean`；未知字符串返回 `false` 不抛错

**示例**：

```javascript
if (!features.isAvailable("ocr")) { log("OCR 未勾选打包"); exit(); }
if (!features.isAvailable("yolo")) { log("YOLO 未勾选打包"); exit(); }
```

**注意事项**：打包界面扫描脚本 `ocr.`/`yolov8Api.`/`hidEvent.`/`bleEvent.` 自动预勾选，可手动增减。

### features.hidTransports()

```javascript
let list = features.hidTransports();
```

无参数。

**返回值**：`string[]` 固定顺序 `["ble","usb","network"]` 的子集；HID 未打包 `[]`

**示例**：

```javascript
log(features.hidTransports()); // 如 ["ble","usb","network"]
```

**注意事项**：`init` 用未打包通道返回 `false`+`HID_TRANSPORT_NOT_INCLUDED`。
