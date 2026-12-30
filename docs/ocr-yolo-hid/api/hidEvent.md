# HID 外设控制（hidEvent / bleEvent）

统一入口 `hidEvent`，用 `transport` 区分通道，动作代码完全不用动，
只改一个变量即可切换。打包时勾选 **HID**。

| transport | 形态 | 主控端 |
|---|---|---|
| `"network"` | 手机经 WebSocket 连主控 | 主控后台内置 WS :8765，token 看面板 |
| `"usb"` | Ubuntu 主机 USB 直连（accessory 通道） | 主控激活配件模式，手机点授权弹窗（勾默认后免弹窗） |
| `"ble"` | 手机作 GATT 客户端连 BLE HID 盒/主控 | 主控 `serve-ble` |

连接是进程级单例：脚本 `init` 与抽屉「HID 连接」页共享同一会话。
所有动作同步等待主控 ACK（默认 5 秒，长手势按时长延长）；断线期间
命令直接失败、绝不排队重放。脚本停止/断连/异常自动 `stopAll`
释放全部触摸点与按键。

## 快速开始（完整可运行）

```javascript
// HID 示例：点击/双击/长按/滑动/多点触摸/系统键
// 打包时需要勾选：HID
// 三条通道共用同一套 hidEvent 接口，只改下面 transport 一个变量，
// 后面的动作代码完全不用动：
//   "network" 手机经 WebSocket 连主控（主控: python3 cli.py serve-backend --host 0.0.0.0 --port 8770，
//             WS 通道内置面板进程 :8765，token 看面板「WS 远程连接」区）
//   "usb"     Ubuntu 主机 USB 直连（主控: python3 cli.py serve-usb，手机点授权弹窗）
//   "ble"     手机作 GATT 客户端连 BLE HID 盒/主控（主控: python3 cli.py serve-ble）
// 注意：USB 切 accessory 模式可能断 ADB，手机不在手边时不要激活；
//       蓝牙首次配对同理，等人在场再做。

const TRANSPORT = "network"; // ble | usb | network，只改这一行切换通道

function hidConfig() {
    if (TRANSPORT === "network") {
        return {
            "transport": "network",
            "centerUrl": "ws://192.168.1.10:8765", // 改成你的主控地址
            "token": "", // 填面板显示的 WS token（面板默认生成并持久化；关了 token 才可空）
            "timeout": 15000
        };
    }
    if (TRANSPORT === "usb") {
        return { "transport": "usb", "timeout": 15000 };
    }
    return {
        "transport": "ble",
        "deviceName": "autojs-hid-ble", // 广播名或 MAC 地址，空表示默认名
        "timeout": 15000
    };
}

function main() {
    if (!features.isAvailable("hid")) {
        log("HID 未勾选打包：请在打包页勾选 HID 后重新打包");
        return;
    }

    let ok = hidEvent.init(hidConfig());
    if (!ok) {
        log("HID 初始化失败: " + hidEvent.getErrorMsg());
        return;
    }
    log("HID connected, transport=" + TRANSPORT +
        " isConnected=" + hidEvent.isConnected() +
        " transports=" + features.hidTransports());
    // 坐标微调（像素偏移，持久化）：落点系统性偏了再开，(0,0) 清除
    // hidEvent.setOffset(0, 0);

    // 坐标为屏幕像素坐标，按你的分辨率调整
    hidEvent.clickPoint(500, 800);
    sleep(500);
    hidEvent.doubleClickPoint(500, 800);
    sleep(500);
    hidEvent.press(500, 800, 2000);          // 长按 2 秒
    sleep(500);
    hidEvent.swipe(300, 1200, 300, 400, 500); // 上滑，500ms
    sleep(500);

    // 多点触摸：action 0 按下 / 2 移动 / 1 弹起，pointer 从 1 起
    hidEvent.multiTouch([
        { "action": 0, "x": 250, "y": 1800, "pointer": 1, "delay": 100 },
        { "action": 2, "x": 300, "y": 1200, "pointer": 1, "delay": 100 },
        { "action": 1, "x": 300, "y": 1200, "pointer": 1, "delay": 100 }
    ], 1000);
    sleep(500);

    // 单指按下/移动/抬起（须配对；异常时 hidEvent.stopAll() 释放全部）
    // hidEvent.touchDown(300, 1200); hidEvent.touchMove(300, 800);
    // hidEvent.touchUp(300, 800);

    hidEvent.home();
    // hidEvent.back();
    // hidEvent.recents();
    // hidEvent.openNotification();
    // 键盘：modifier 如 ""/"ctrl"/"ctrl+shift"；keyPress 的 keyCode 是
    // HID usage id（4=a），keyPressChar 直接传字符
    // hidEvent.keyPressChar("", "a");
    // hidEvent.keyPress("ctrl", 4);

    hidEvent.close(); // 先 stopAll 释放全部触摸点/按键再断开
}

main();
```

## 函数列表

| 函数 | 说明 |
|---|---|
| `hidEvent.init(config?)` | 连接主控（无参读设置/打包预设） |
| `isConnected()` / `close()` / `getErrorMsg()` | 状态/断开/错误 |
| `setOffset(x, y)` | 坐标微调（持久化） |
| `clickPoint(x,y)` / `doubleClickPoint(x,y)` / `press(x,y,delayMs)` | 点击/双击/长按 |
| `swipe(x1,y1,x2,y2,durationMs)` | 滑动 |
| `multiTouch(points, timeoutMs)` | 多点触摸（贝塞尔滑动等） |
| `touchDown/Move/Up(x,y)` | 单指按下/移动/抬起 |
| `home()`/`back()`/`recents()`/`openNotification()` | 系统键（home/back/recents 经 ime 通道，openNotification 为触摸下滑） |
| `keyPress(modifier,keyCode)` / `keyPressChar(modifier,char)` | 按键（经 ime 通道，ctrl/alt/meta 组合不支持） |
| `stopAll()` | 释放全部触摸点与按键 |
| `bleEvent.*` | 蓝牙兼容别名（见文末） |

### hidEvent.init(config?)

```javascript
let ok = hidEvent.init(config);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| config | object | 否 | 设置/预设 | 连接配置，字段见下方定义表；无参 `init()` 读抽屉「HID 连接」设置与打包预设 |

**返回值**：`boolean` 成功 `true`，失败 `false` 查 `getErrorMsg()`

**示例**：

```javascript
// WS 远程：
hidEvent.init({ transport: "network", centerUrl: "ws://192.168.1.10:8765", token: "面板token", timeout: 15000 });
// USB 直连：
hidEvent.init({ transport: "usb", timeout: 60000 });
// 蓝牙：
hidEvent.init({ transport: "ble", deviceName: "autojs-hid-ble", timeout: 15000 });
// 无参：用 App 内 HID 设置（推荐打包分发时用）：
hidEvent.init();
```

**注意事项**：配置合并优先级：脚本参数 > App 内用户设置 > 打包预设 > 默认 usb；空字符串视为未写。已连接时同 transport 同配置幂等返回 `true`，配置不同返回 `false`+`HID_ALREADY_CONNECTED`，换 transport 返回 `HID_TRANSPORT_CONFLICT`，先 `close()`。未勾选 HID 抛 `FEATURE_NOT_INCLUDED`。USB 首次授权弹窗要在超时内点掉，timeout 建议 60000。

#### init 配置字段定义

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `transport` | string | 设置/预设，无则 `"usb"` | `"ble"`/`"usb"`/`"network"`，大小写不敏感 |
| `centerUrl` | string | 设置/预设 | network 主控地址 `ws://`/`wss://`，token 不要放 URL |
| `token` | string | 设置/预设 | 面板 WS token，经 Authorization 头发送 |
| `deviceName` | string | `""`=默认名 | ble 广播名或 MAC（MAC 跳过扫描） |
| `timeout` | number | `15000` | 连接超时毫秒 |
| `autoReconnect` | boolean | `true` | 断开后自动重连（network/ble）；首次失败不重试 |
| `offsetX`/`offsetY` | number | 持久化值 | 坐标微调像素 |
| `screenWidth`/`screenHeight`/`orientation` | number | 自动上报 | 一般不要传，自动校准上报真实分辨率/密度/旋转 |
| `deviceId` | string | 自动生成 | 一般不要传 |

### isConnected()

```javascript
let ok = hidEvent.isConnected();
```

无参数。

**返回值**：`boolean` 当前是否已连接

**示例**：

```javascript
log("HID 已连接: " + hidEvent.isConnected());
```

**注意事项**：发现底层已断开会清会话并记录断线原因。

### close()

```javascript
hidEvent.close();
```

无参数。

**返回值**：`boolean` 先尽力 `stopAll` 再断开；未连接返回 `false`+`HID_NOT_CONNECTED`

**示例**：

```javascript
hidEvent.close();
```

**注意事项**：手动断开不自动重连。

### getErrorMsg()

```javascript
let msg = hidEvent.getErrorMsg();
```

无参数。

**返回值**：`string | null` 最近一次错误，稳定前缀如 `HID_NOT_CONNECTED: ...`

**示例**：

```javascript
if (!ok) log(hidEvent.getErrorMsg());
```

### setOffset(offsetX, offsetY)

```javascript
hidEvent.setOffset(offsetX, offsetY);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| offsetX | number | 是 | - | X 方向像素偏移 |
| offsetY | number | 是 | - | Y 方向像素偏移 |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.setOffset(0, 0); // 清除微调
```

**注意事项**：持久化、连接中立即生效、未连接下次连接携带。自动校准后落点偏差 <1 像素，一般不用调。

### clickPoint(x, y)

```javascript
hidEvent.clickPoint(x, y);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| x | number | 是 | - | 屏幕像素 X |
| y | number | 是 | - | 屏幕像素 Y |

**返回值**：`boolean` 动作是否被主控确认

**示例**：

```javascript
hidEvent.clickPoint(540, 1200);
```

**注意事项**：未连接返回 `false`+`HID_NOT_CONNECTED`。坐标为 Digitizer 绝对坐标自动校准。

### doubleClickPoint(x, y)

```javascript
hidEvent.doubleClickPoint(x, y);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| x | number | 是 | - | 屏幕像素 X |
| y | number | 是 | - | 屏幕像素 Y |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.doubleClickPoint(540, 1200);
```

### press(x, y, delayMs)

```javascript
hidEvent.press(x, y, delayMs);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| x | number | 是 | - | 屏幕像素 X |
| y | number | 是 | - | 屏幕像素 Y |
| delayMs | number | 是 | - | 长按毫秒 |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.press(540, 1200, 2000); // 长按2秒
```

### swipe(x1, y1, x2, y2, durationMs)

```javascript
hidEvent.swipe(x1, y1, x2, y2, durationMs);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| x1/y1 | number | 是 | - | 起点像素 |
| x2/y2 | number | 是 | - | 终点像素 |
| durationMs | number | 是 | - | 滑动时长毫秒 |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.swipe(540, 1800, 540, 600, 500); // 上滑
```

**注意事项**：拟人贝塞尔轨迹用 `multiTouch` 分段移动。

### multiTouch(points, timeoutMs)

```javascript
hidEvent.multiTouch(points, timeoutMs);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| points | object[] | 是 | - | 点位数组，字段见下 |
| timeoutMs | number | 是 | - | 整体超时毫秒 |

**返回值**：`boolean`；空数组 `HID_INVALID_ARGUMENT`

**示例**：

```javascript
hidEvent.multiTouch([
    { action: 0, x: 250, y: 1800, pointer: 1, delay: 100 },
    { action: 2, x: 300, y: 1200, pointer: 1, delay: 100 },
    { action: 1, x: 300, y: 1200, pointer: 1, delay: 100 }
], 1000);
```

**注意事项**：点位定义：`{action, x, y, pointer, delay}`，action 0 按下/1 弹起/2 移动，pointer 手指编号 1..10，delay 该动作延迟毫秒。

### touchDown(x,y) / touchMove(x,y) / touchUp(x,y)

```javascript
hidEvent.touchDown(x, y);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| x/y | number | 是 | - | 屏幕像素坐标 |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.touchDown(300, 1200);
hidEvent.touchMove(300, 800);
hidEvent.touchUp(300, 800);
```

**注意事项**：须配对，异常时 `stopAll()` 释放。

### home() / back() / recents() / openNotification()

```javascript
hidEvent.home();
```

无参数。

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.home();
hidEvent.back();
hidEvent.recents();
hidEvent.openNotification();
```

### keyPress(modifier, keyCode)

```javascript
hidEvent.keyPress(modifier, keyCode);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| modifier | string | 是 | - | 修饰键 `""`/`"ctrl"`/`"ctrl+shift"` 等 |
| keyCode | number | 是 | - | HID keyboard usage id，如 4=a |

**返回值**：`boolean`

**示例**：

```javascript
hidEvent.keyPress("ctrl", 4); // Ctrl+A
```

**注意事项**：不是 Android KeyEvent 码（那是 `ime.pressKey`）。

### keyPressChar(modifier, char)

```javascript
hidEvent.keyPressChar(modifier, char);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| modifier | string | 是 | - | 修饰键 |
| char | string | 是 | - | 单字符 |

**返回值**：`boolean`；非单字符 `HID_INVALID_ARGUMENT`

**示例**：

```javascript
hidEvent.keyPressChar("", "a");
```

**注意事项**：中文输入用 `ime.inputText`，HID 键盘不能可靠输入中文。

### stopAll()

```javascript
hidEvent.stopAll();
```

无参数。

**返回值**：`boolean` 释放全部触摸点与按键；未连接 `false`+`HID_NOT_CONNECTED`

**示例**：

```javascript
hidEvent.stopAll();
```

**注意事项**：ACK 超时不确定动作是否执行时先 stopAll。

## bleEvent 蓝牙兼容别名

与 `hidEvent` 共享同一连接槽，强制 `transport="ble"`，动作方法与
`hidEvent` 同名同参（`clickPoint/doubleClickPoint/press/swipe/
multiTouch/touchDown/touchMove/touchUp/home/back/recents/
openNotification/keyPress/keyPressChar/stopAll/isConnected/
getErrorMsg/close/setOffset`）。蓝牙专用入口：

### bleEvent.startConnect(deviceName, autoReconnect, timeoutMs)

```javascript
let ok = bleEvent.startConnect("autojs-hid-ble", true, 15000);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| deviceName | string | 否 | 默认名 | 广播名或 MAC |
| autoReconnect | boolean | 否 | `true` | 断开自动重连 |
| timeoutMs | number | 否 | `15000` | 连接超时毫秒 |

**返回值**：`boolean`。`bleEvent.stopConnect()` 等同 `close()`；
`bleEvent.init(config?)` 同 `hidEvent.init` 但强制 ble；
`bleEvent.doubleClick(x,y,intervalMs)` 旧式双击。

**注意事项**：蓝牙走手机作 GATT 客户端连 BLE HID 盒/主控 `serve-ble`
（手机作 BLE HID 外设无法注入自身）。真机配对验证待人在场。

## 旧式兼容别名（不推荐新脚本使用）

`setHidCenter(url)`、`initUsbDevice()`（旧式 network）、
`closeUsbDevice()`、`initUsbDeviceByUsb()`（强制 usb）、
`clickPointByUsb/doubleClickPointByUsb/pressByUsb/swipeByUsb/
multiTouchByUsb/homeByUsb/backByUsb/recentAppsByUsb/
openNotificationByUsb`（仅当前连接为 usb 时可用）。新脚本用统一
`hidEvent.init({transport: ...})` + 规范动作名。

## 错误码

通用：`FEATURE_NOT_INCLUDED`（抛错）、`HID_NOT_CONNECTED`、
`HID_TRANSPORT_NOT_INCLUDED`、`HID_TRANSPORT_CONFLICT`、
`HID_ALREADY_CONNECTED`、`HID_INVALID_TRANSPORT`、`HID_INVALID_ARGUMENT`、
`HID_ACK_TIMEOUT`、`HID_SERVER_ERROR`、`HID_CONNECTION_LOST`、
`HID_SEND_FAILED`、`HID_PROTOCOL_ERROR`、`HID_HELLO_FAILED`。
network：`HID_INVALID_URL`、`HID_HOST_NOT_FOUND`、`HID_CONNECT_REFUSED`、
`HID_CONNECT_TIMEOUT`、`HID_CONNECT_FAILED`、`HID_HANDSHAKE_FAILED`
（含 401/403 查 token）、`HID_TLS_FAILED`、`HID_HEARTBEAT_TIMEOUT`、
`HID_RECONNECTING`、`HID_RECONNECT_FAILED`。
usb：`HID_USB_NOT_FOUND`、`HID_USB_UNSUPPORTED`、
`HID_USB_PERMISSION_DENIED`、`HID_USB_PERMISSION_TIMEOUT`、
`HID_USB_OPEN_FAILED`、`HID_USB_HELLO_FAILED`、`HID_USB_SEND_FAILED`。
ble：`HID_BLE_UNSUPPORTED`、`HID_BLE_DISABLED`、`HID_BLE_PERMISSION_DENIED`、
`HID_BLE_NOT_FOUND`、`HID_BLE_PAIRING_REQUIRED`、`HID_BLE_CONNECT_FAILED`、
`HID_BLE_SERVICE_NOT_FOUND`、`HID_BLE_OPEN_FAILED`、`HID_BLE_HELLO_FAILED`、
`HID_BLE_SEND_FAILED`、`HID_BLE_TIMEOUT`。

**安全注意**：USB 切 accessory 模式由主控发起、可能断 ADB；手机/服务器
不在手边时不要激活，蓝牙首次配对同理。HID 注入本身不需人工确认，
只有 App 打开配件通道首次弹权限框，勾「默认用于该 USB 配件」后免弹窗。

## HID 描述符（触摸专用）

主控只注册 Digitizer 触摸描述符，不注册键盘/鼠标：硬键盘枚举会让
系统在 USB 插拔时 relaunchIME 杀掉默认输入法所在整个包（连带本体）。
按键统一走手机端 ime 通道（`ime.pressKey/pressEnter/pressDelete`），
`hidEvent` 按键方法已自动改道，脚本不用改。面板手动 home/back/
text/paste 按钮走主控键盘命令，现会明确报错，请用脚本 ime 方法。
BLE HID 盒为外部硬件，其固件描述符不在此范围；`serve-ble` 与
USB/WS 共用同一执行器，键盘命令同样拒绝。
