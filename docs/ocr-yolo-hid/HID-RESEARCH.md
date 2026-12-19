# HID 开源方案调研与安排

> 需求：服务器做主控，USB 连接手机做触摸/滑动/点击；目前串口/USB 通信，
> 手机与服务器可能不在同一局域网，后期用 WebSocket 远程控制。
> 安卓端与服务器端一起做，脚本 API 保持 `hidEvent` 不变。

## 候选方案

### A. ESP32-S3 双 USB-C（推荐）

```text
服务器主控程序 --串口(CDC)--> ESP32-S3 --原生USB HID Digitizer--> 手机
手机脚本 --WebSocket(后期)--> 服务器主控程序 --串口--> ESP32-S3 --> 手机
```

- ESP32-S3 有原生 USB，可声明为标准多点触摸 Digitizer + 键盘，
  Android 按绝对坐标落点；双 USB-C 板一个口接服务器串口、一个口接手机。
- 参考：BRANDAY/esp32s3-usb-hid-bridge（MIT）：ESP32-S3 复合 USB 设备，
  虚拟串口收文本命令，输出键盘/相对鼠标/绝对鼠标；但它是鼠标不是触摸屏，
  需改造为 Digitizer 才能在安卓上稳定绝对落点与多点触摸。
- 参考：tapveo/core（Apache-2.0）：ESP32-S3 USB/BLE HID，
  USB CDC 串口或 Wi-Fi TCP 控制，带 HMAC 认证与 mDNS；
  偏 iOS 场景，固件与主机思路可借鉴。
- 结论：固件自研（TinyUSB Digitizer + 键盘 + CDC 串口命令），
  借鉴上述项目的串口命令与安全释放设计，不直接照搬。

### B. CH9329 串口转 HID 芯片（备选）

```text
服务器 --USB串口(CH340)--> CH9329 --USB HID 键盘/鼠标--> 手机
```

- 参考：sjmf/kvm-serial（MIT）、sunasaji/serial-hid-kvm（MIT）：
  UART 转 USB HID 键盘/鼠标，串口协议成熟，有 Python 库与 TCP API。
- 缺点：只有键盘/鼠标，没有真多点触摸 Digitizer；
  绝对鼠标在部分安卓设备上会被忽略，落点与滑动体验不如方案 A。
- 适合：已有 CH9329 硬件、只需点击/键盘的场景快速落地。

### C. 纯软件主控（服务器端自研）

无论选 A 还是 B，服务器主控程序都自研，统一协议：

- 现在：串口后端（pyserial/Go serial），命令队列、ACK、超时、STOP_ALL。
- 后期：WebSocket 服务端，手机脚本主动外连 `wss://服务器`，
  解决不在同一局域网/NAT 问题；token 认证、心跳、设备注册表、
  多手机多 HID 设备路由。
- 安卓端：`hidEvent.init({transport:"network", centerUrl:"wss://..."})`
  走 WS；`transport:"usb"`/`"ble"` 走 ESP32 直连。脚本写法不变。

## 协议草案（串口与 WS 共用同一命令集）

```json
{"id":1,"cmd":"click","x":500,"y":800}
{"id":2,"cmd":"swipe","x1":300,"y1":1200,"x2":300,"y2":400,"duration":500}
{"id":3,"cmd":"multiTouch","points":[{"action":0,"x":250,"y":1800,"pointer":1,"delay":100},{"action":1,"x":250,"y":1800,"pointer":1,"delay":100}],"timeout":1000}
{"id":4,"cmd":"key","modifier":"","key":"home"}
{"id":5,"cmd":"stopAll"}
```

响应：`{"id":1,"ok":true}` 或 `{"id":1,"ok":false,"error":"..."}`。
坐标用手机屏幕像素坐标，固件/主控按 Digitizer 逻辑范围换算；
连接时上报屏幕宽高与方向。

## 安排顺序

1. YOLO 接入（进行中）→ OCR 接入 → HID。
2. HID 先做服务器主控串口后端 + ESP32-S3 Digitizer 固件，
   安卓端 `hidEvent` network transport 对接。
3. 再加 WebSocket 远程通道与认证；BLE/USB 直连 transport 后补。
