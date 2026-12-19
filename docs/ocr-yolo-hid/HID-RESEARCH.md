# HID 开源方案调研与安排（修订版）

> 形态已澄清：不是开发板。一台装 Ubuntu 的主机 USB 直连安卓手机，
> 主机上启动主控程序，通过 USB 对安卓设备做 OTG 操作，模拟键盘鼠标。
> 手机与服务器可能不在同一局域网，后期用 WebSocket 远程控制。

## 这是什么原理：AOA 2.0 HID

Ubuntu 主机是 USB Host，手机是 USB 设备。Android Open Accessory 2.0
允许 USB Host 向手机注册虚拟 HID 设备（键盘、鼠标、触摸屏等），
手机输入系统把它们当普通外设处理，无需 Root、无需手机端 App。

主控程序通过 libusb 发四类控制请求：
注册 HID 设备、注销、发送报告描述符、发送输入事件。
报告描述符决定模拟成什么：键盘、相对/绝对鼠标、多点触摸 Digitizer。

参考：
- AOSP 官方 AOA 2.0 文档（协议定义）。
- AOSP platform_testing 的 aoa-helper（Apache-2.0）：
  主机侧工具，可无 ADB 向设备发点击、滑动、按键。
- scrcpy 的 AOA HID 实现（Apache-2.0）：libusb 控制传输注册键盘/鼠标。

## 我们的安排

```text
现在（本地 USB）：
  Ubuntu 主控程序 --USB AOA HID--> 手机（键盘/鼠标/触摸）
  本地命令入口：CLI / 本地 socket / 串口式文本命令

后期（远程 WS）：
  手机脚本 hidEvent --WebSocket--> Ubuntu 主控程序 --USB AOA HID--> 手机
  手机主动外连 wss，解决不在同一局域网/NAT；token 认证、心跳、ACK
```

- 服务器端自研主控（Go 或 Python + libusb）：
  设备发现与 accessory 模式切换、注册键盘+鼠标+多点触摸三类 HID、
  命令队列、坐标换算（屏幕像素 → Digitizer 逻辑范围）、
  滑动轨迹插值、STOP_ALL 安全释放、断线重连。
- 安卓端：`hidEvent.init({transport:"network", centerUrl:"wss://..."})`
  走 WS 到主控；脚本 API 与文档保持不变。
- 不需要 ESP32/CH9329 等额外硬件；Ubuntu 主机直连即可。
  ESP32-S3/BLE 方案降为无主机场景的后续可选 transport。

## 协议草案（WS 与本地命令共用）

```json
{"id":1,"cmd":"click","x":500,"y":800}
{"id":2,"cmd":"swipe","x1":300,"y1":1200,"x2":300,"y2":400,"duration":500}
{"id":3,"cmd":"multiTouch","points":[{"action":0,"x":250,"y":1800,"pointer":1,"delay":100},{"action":1,"x":250,"y":1800,"pointer":1,"delay":100}],"timeout":1000}
{"id":4,"cmd":"key","modifier":"","key":"home"}
{"id":5,"cmd":"stopAll"}
```

响应：`{"id":1,"ok":true}` 或 `{"id":1,"ok":false,"error":"..."}`。
连接时手机上报屏幕宽高与方向，主控据此换算坐标。

## 待验证

- 目标手机是否支持 AOA accessory 模式（个别厂商可能禁用）。
- accessory 模式下 ADB 是否同时可用（影响截图/调试通道）。
- 多点触摸 Digitizer 描述符在目标机上的落点与横竖屏行为。
- Ubuntu 主机 USB 权限（udev 规则）与多手机同时连接的设备区分。
