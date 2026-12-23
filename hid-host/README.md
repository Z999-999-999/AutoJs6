# hid-host — Ubuntu AOA HID 主控程序

Ubuntu 主机 USB 直连安卓手机，通过 **AOA 2.0 HID**（Android Open Accessory）
把主机模拟成键盘 / 绝对鼠标 / 多点触摸 Digitizer 操作手机。手机端脚本
（AutoJs6 二开）发 JSON 命令有两条路，协议完全相同（id/ACK、同一执行器）：
**USB 直连**（`transport:"usb"`，命令经同一根 USB 线的 AOA accessory
数据通道 NDJSON 传输，`cli.py serve-usb`）或 **WebSocket 外连**
（`transport:"network"`，手机与主机可以不在同一局域网）或 **蓝牙**
（`transport:"ble"`，主机作 GATT 服务端广播 NUS 服务 `autojs-hid-ble`，
`cli.py serve-ble`，需 `pip install bless`；手机作 GATT 客户端）。

> **安全红线**：`serve-usb --usb-vid/--usb-pid` 会把手机切进 accessory
> 模式，可能丢 ADB；手机/服务器不在身边时禁止运行，真机验证须人在场。

> 状态：代码已完成并通过纯逻辑单元测试，**尚未真机验证**（见文末清单）。

## 架构

```
手机脚本 ──WebSocket(JSON/ACK)──▶ server.py ──队列──┐
手机脚本 ──USB accessory(NDJSON)─▶ usb_channel.py ──┤
手机脚本 ──BLE GATT(NDJSON 分片)──▶ ble_channel.py ──┤
                                                    ▼
                                              commands.py（共用执行器）
                                                    │ 坐标换算/轨迹
                                                    ▼
                                              aoa_hid.py ──USB AOA HID──▶ 手机
cli.py：本地命令行入口（serve / serve-usb / serve-ble / serve-backend / click / swipe / key / stop-all / raw）
backend.py：主控后台（概览卡片/设备/手动操作/坐标校准/实时日志，无鉴权）
channel_report.py：serve/serve-usb/serve-ble 向后台上报通道连接/心跳/断线（--backend-url）
```

| 文件 | 职责 |
|---|---|
| `aoa_hid.py` | AOA 常量（51/53/54/55/56/57）、键盘/鼠标/多点触摸报告描述符、报告打包、`AoaDevice`（可选 pyusb）、`RecordingDevice`（dry-run） |
| `commands.py` | JSON 命令解析校验、像素→0..32767 坐标换算、滑动插值、stopAll 状态机、执行器 |
| `server.py` | 标准库实现的最小 WebSocket 服务端（握手/帧/心跳）、token 认证、命令队列、ACK、断线 stopAll |
| `usb_channel.py` | USB 直连通道：NDJSON 分帧、与 WS 共用 `CommandExecutor`、EOF/出错自动 stopAll |
| `ble_channel.py` | 蓝牙通道：NUS GATT 服务（可选 `bless`/BlueZ）、NDJSON 按 MTU 分片、与 WS/USB 共用 `CommandExecutor`、断线自动 stopAll；`serve-ble --dry-run` 无硬件走 stdin/stdout |
| `backend.py` | 主控后台：`serve-backend` 网页/API（概览卡片、扫描 USB 设备、设备状态分类 普通/配件/HID/adb 接口、激活切 accessory+注册 HID、重置 stopAll+注销、手动注入 click/swipe/key/home/back/text/paste、坐标校准 setOffset+五点落点、`GET /api/logs?since=` 增量实时日志；WS 远程通道已内置面板进程（默认 8765，token 面板显示），独立 `serve` 保留兼容）；暂不做鉴权，默认只绑 127.0.0.1:8770，`--host 0.0.0.0` 仅限可信局域网；激活须勾选「手机在手边」确认（切 accessory 可能断 adb） |
| `cli.py` | 本地 CLI：启动 WS/USB 服务或经 WS 发单条命令；`--dry-run` 无设备打印报告（serve-usb 时 NDJSON 走 stdin/stdout） |
| `tests/test_hid_host.py` | unittest 纯逻辑测试（解析/坐标/打包/插值/帧编解码/回环 WS） |

核心逻辑只用 Python 3 标准库。`pyusb` 仅真机 USB 时需要、`bless` 仅真机
蓝牙 GATT 服务端时需要（均可选导入，缺失时给出清晰报错）；`websockets`
不需要（服务端为标准库实现）。

## 协议

一条命令 = 一个 WebSocket 文本帧（JSON），坐标为**手机像素**；
每条命令回一个 ACK：`{"id": ..., "ok": true, "result": {...}}` 或
`{"id": ..., "ok": false, "error": "..."}`。

```jsonc
{"id":"c1","type":"click","x":540,"y":1200,"durationMs":80,
 "screenWidth":1080,"screenHeight":2400}
{"id":"c2","type":"swipe","x1":540,"y1":1800,"x2":540,"y2":600,
 "durationMs":300,"easing":"linear"}            // easing: linear|easeInOut
{"id":"c3","type":"multiTouch","durationMs":250,"contacts":[
  {"id":0,"path":[{"x":200,"y":1000},{"x":400,"y":1000}]},
  {"id":1,"path":[{"x":800,"y":1000},{"x":600,"y":1000}]}]}
{"id":"c4","type":"key","key":"enter","modifiers":["ctrl"],"durationMs":50}
// 多键同按：{"type":"key","keys":["a","b"]}；键名 a-z/0-9/enter/esc/tab/
// space/backspace/delete/home/end/pageup/pagedown/方向键/f1-f12/back/menu…
{"id":"c5","type":"stopAll"}
```

- `screenWidth/screenHeight` 可逐条传，也可在服务端用
  `--screen-width/--screen-height` 设默认值；点击类命令必须能拿到屏幕尺寸。
- 命令串行执行（HID 是串行资源）；`stopAll` 不排队：立即取消排队与正在
  执行的命令并抬起所有手指/按键/鼠标键。客户端断线也会自动 stopAll。
- 心跳：服务端定时发 WS ping，超时断开；客户端也可发文本 `ping`，
  服务端回 `{"type":"pong"}`。
- 认证：启动时设 `--token`（或环境变量 `HID_HOST_TOKEN`），客户端以
  `Authorization: Bearer <token>`、`X-HID-Token`（安卓端）或
  `X-Auth-Token` 头携带；`?token=` 只适合本机测试（会进日志）。
- 传输加密：`serve --tls-cert cert.pem --tls-key key.pem` 即以
  `wss://` 提供服务（TLS ≥ 1.2）。安卓端按系统信任库校验，自签证书
  会被手机拒绝——跨网用正规证书、TLS 反代或 VPN。**默认拒绝**非回环
  地址的明文/无 token 启动（谁连上谁就能控制手机，明文 token 还能被
  嗅探）；仅在可信局域网才加 `--allow-insecure` 放行明文 `ws://`。

## 部署（Ubuntu）

```bash
# 1) 依赖（真机才需要 pyusb + libusb；dry-run/测试不需要）
sudo apt install python3 libusb-1.0-0
pip install pyusb        # 或 pip install -r requirements.txt 后取消注释

# 2) udev 规则：让普通用户能访问 accessory 模式的手机（18d1:2d00/2d01）
#    以及手机普通模式的 VID（切换 accessory 前需要，按自己手机改）
sudo tee /etc/udev/rules.d/51-android-aoa.rules <<'EOF'
SUBSYSTEM=="usb", ATTR{idVendor}=="18d1", ATTR{idProduct}=="2d00", MODE="0666", GROUP="plugdev"
SUBSYSTEM=="usb", ATTR{idVendor}=="18d1", ATTR{idProduct}=="2d01", MODE="0666", GROUP="plugdev"
# 示例：小米 2717、华为 12d1、三星 04e8、OPPO 22d9、vivo 2d95、Google 18d1
SUBSYSTEM=="usb", ATTR{idVendor}=="2717", MODE="0666", GROUP="plugdev"
EOF
sudo udevadm control --reload-rules && sudo udevadm trigger
# 重新插拔手机；lsusb 应能看到手机，普通用户无需 sudo 即可访问

# 3) 先 dry-run 验证链路（无手机也可）
python3 cli.py serve --dry-run --host 127.0.0.1 --port 8765 --token SECRET \
    --screen-width 1080 --screen-height 2400
python3 cli.py click --x 540 --y 1200 --token SECRET     # 另一终端
python3 cli.py stop-all --token SECRET

# 4) 真机运行
#    手机已在 accessory 模式（lsusb 显示 18d1:2d00/2d01）时：
# 可信局域网明文（手机 ws:// 连入）；跨网改用 --tls-cert/--tls-key 走 wss://
python3 cli.py serve --port 8765 --token SECRET --allow-insecure \
    --screen-width 1080 --screen-height 2400
#    手机还在普通模式时，先给普通模式 VID/PID（lsusb 查看）自动切换：
python3 cli.py serve --usb-vid 0x2717 --usb-pid 0xff40 \
    --port 8765 --token SECRET --allow-insecure \
    --screen-width 1080 --screen-height 2400
```

开机自启（systemd，`/etc/systemd/system/hid-host.service`，仓库内
模板 `hid-host.service` 同内容）：面板单进程（8770 面板 + 内置
USB/WS 通道），状态文件固定路径使 WS token 与自动开关跨重启持久化。

```ini
[Unit]
Description=AutoJs6 HID host panel (USB + WS channels)
After=network.target
[Service]
WorkingDirectory=/opt/hid-host
Environment=HID_HOST_STATE_FILE=/var/lib/hid-host/panel-state.json
ExecStart=/usr/bin/python3 cli.py serve-backend --host 0.0.0.0 --port 8770
Restart=on-failure
RestartSec=3
[Install]
WantedBy=multi-user.target
```

安装：把 `hid-host/` 放到 `/opt/hid-host`（或改 WorkingDirectory），
`mkdir -p /var/lib/hid-host`，复制 unit 后
`systemctl daemon-reload && systemctl enable --now hid-host`。
注意面板无鉴权，`--host 0.0.0.0` 仅限可信局域网、勿映射公网。

注意：AOA accessory 模式与 ADB 共存取决于 PID（2d01 带 ADB）。

**App 通道弹窗只需点一次**：主控 accessory 身份字符串是固定常量
（manufacturer `hid-host` / model `aoa-hid` / description `AOA HID host` /
version `1.0` / uri 空 / serial `0001`，见 aoa_hid.py）。安卓按 accessory
身份记忆授权：首次弹窗勾选「默认用于该 USB 配件」并点确定后，之后重插、
重启主控都免弹窗，App 通道自动打开。只有换主控身份字符串、重装手机 App
或清除 App 数据后，才需重新勾一次。HID 注入本身从不弹窗。

## 测试

```bash
cd hid-host
python3 -m py_compile aoa_hid.py commands.py server.py cli.py usb_channel.py backend.py cloud.py tests/test_hid_host.py tests/test_cloud.py
python3 -m unittest discover -s tests -v
```

## 主控后台

```bash
# 只需启动这一个进程：面板 + 内置 USB 直连通道 + 内置 WS 远程通道（默认 8765），
# 不再需要单独跑 serve-usb / serve。WS token 未设置时自动生成并持久化，面板「WS 远程连接」
# 区显示地址 ws://<局域网IP>:8765 与 token；手机 AutoJs6 抽屉「HID 连接」选 WS 远程填入连接。
# --ws-port 改端口、--ws-token 指定 token、--ws-no-token 无 token（仅可信局域网，面板警告）、--no-ws 关闭。
# 手机 WS hello 带 deviceId/型号/序列号，按标识归到对应设备行（无 USB 行新建 WS 设备行，
# 同一序列号与 USB 行合并）；WS 注入打到该手机自己的 HID 会话，未激活 HID 明确报错。启动即自动扫描；手机已在 accessory 模式会自动接管注册 HID
# 并打开 bulk 通道（--no-auto-activate 可关；多台 accessory 手机全部自动接管，每台独立会话），普通模式手机不会被自动切换，
# 仍需在面板行内点「激活 / 注册 HID」并确认（切 accessory 可能断 adb）。
python3 cli.py serve-backend --host 0.0.0.0 --port 8770
# 浏览器打开 http://<主机IP>:8770/ ：概览卡片（手机数/三通道状态与时长/断线次数）、
# 设备列表只显示手机（hub/控制器等其他 USB 折叠在「其他 USB 设备」里）、勾选+行内激活/重置、
# 手动操作（点击/滑动/Home/Back/Recents/按键/文本/粘贴）、坐标校准、实时日志
# 局域网访问（无鉴权，仅可信网络；后续可能搬 SaaS 云控后台）
python3 cli.py serve-backend --dry-run   # 无设备模拟，同样单进程
```

API：`GET /api/status|health|logs?limit=&since=`、`POST /api/scan|activate|reset|inject|offset|calibrate/five-point|logs/clear`。`inject` 除 click/doubleClick/press/swipe/key/stopAll 外支持面板便捷动作 home/back/recents/openNotification/text（仅 ASCII，中文走剪贴板+paste Ctrl+V）/paste/setOffset，均走同一 CommandExecutor 真注入路径；每台手机一个独立会话（自己的 AoaDevice/CommandExecutor/bulk 通道线程/校准/offset），可同时激活多台、同时注入互不干扰；面板勾选哪台，手动操作/校准/重置就打到哪台（API 带 device:{vid,pid,serial,bus,address}，serial 优先、bus/address 兜底区分同为 18d1:2d01 的多台）；普通 USB 模式不能直接注册 HID（AOA 协议限制，HID 注册只在配件模式可用），行内「激活 / 注册 HID」一步切配件模式+注册，之后手动操作直接走 HID；若旧 serve-usb 进程还在上报，面板顶部横幅提示停掉它，行内按钮保留为「接管激活」，不整页禁用。设备列表主表只含手机类设备，其他 USB 在 `otherDevices` 折叠返回，概览计数只算手机。日志带递增 `seq`，`since` 增量拉取实现实时尾随。状态含 `connection`：USB 是否已连接、连接起始时间与已持续时长、上次断线的时间/原因/该次持续时长与累计断线次数（面板每 5 秒自动刷新显示，断线同时进环形日志 `disconnect` 事件；断线在扫描发现设备消失、注入传输失败或重置时记录）。 状态另含 `channels{usb,network,ble}` 三通道同口径可见性（是否已连接/对端/连接起始与时长/最近心跳与心跳年龄/上次断线时间·原因·时长/累计断线次数）：USB 由后台直接观察；WS 已内置面板进程直接观察；蓝牙是独立 `serve-ble` 进程，启动时加 `--backend-url http://127.0.0.1:8770` 即向后台上报连接/心跳（20 秒）/断线/注入失败（`POST /api/channels/<通道>`，上报失败不影响注入），未上报的通道如实显示「未上报」；上报通道心跳超过 75 秒未到，后台在下次读状态时判定断线（原因 `heartbeat timeout`）并记日志。连接/断线/注入失败均进环形日志（`channel-connected`/`channel-disconnect`/`channel-inject-failed`，带时间戳）。
注入走与 WS/USB 相同的 `CommandExecutor`，未激活时拒绝注入。

## 云控（一期 MVP）

面板同进程内置云控服务（`cloud.py`）：独立 WS 端口 **8766**，与 HID WS
（8765）分开。手机打包勾选「云控」（或本体云控设置）填面板「云控」区显示的
`ws://<局域网IP>:8766` 与云控 token，启动后自动注册（deviceId/设备名/单标签
分组/能力 ocr·yolo·hid·cloud/型号/版本/分辨率/IME 是否默认），面板设备行
通道列并列显示「云控 已连接/离线」pill（按 deviceId/序列号与 USB/WS 行合并，
匹配不上时新建云控行），云控区有完整设备表。

```bash
python3 cli.py serve-backend --host 0.0.0.0 --port 8770
# --cloud-port 改端口（默认 8766）、--cloud-token 指定 token（未设自动生成并
# 持久化到面板状态文件，与 WS token 同模式）、--cloud-no-token 无 token
# （仅可信局域网，面板警告）、--no-cloud 关闭云控服务。
```

用法：面板「云控」区选目标（单台设备 / 按分组 / 全部）→ 填任务名、JS 源码
（inline 下发，带 sha256 校验）、params JSON（脚本内 `cloud.params` 读取）、
勾选 requires 能力、超时与待发过期分钟数 →「下发任务」。设备侧默认串行排队
执行；状态（待发/排队/运行中/成功/失败/停止/超时/过期作废/设备拒绝）、进度、
回传日志在任务列表实时可见，点「日志」看该任务日志，「远程停止」下发
`control.stopTask`。离线设备（或尚未注册、按 deviceId 下发）的任务进待发
队列，上线注册后自动补发；超过 expireAt 自动作废不补发。同一 taskId 重复
下发到同一设备不重复入队（幂等）。心跳：应用层 ping/pong，45 秒无帧判定
离线（记录保留，待发任务不丢）；同一 deviceId 重连顶替旧连接。token 不对
在 WS 握手阶段以 401 拒绝；面板可轮换 token（已连手机需改填重连）。

API：`GET /api/cloud/status`（服务信息+设备+分组+任务）、
`POST /api/cloud/task`（`{name, source, params, requires, timeoutMs,
expireAt|expireMinutes, deviceId|deviceIds|group|all, taskId?}`）、
`POST /api/cloud/task/stop`（`{taskId, deviceId?}`）、
`GET /api/cloud/logs?taskId=&deviceId=&afterSeq=&limit=`、
`POST /api/cloud/token`（`{regenerate|noToken|token}`）。

一期不含：定时任务、bundle 脚本包、任务重试、失败截图、APK 自更新
（二期）；云控可下发任意 JS 执行，明文 ws:// + 无鉴权面板仅可信局域网，
**勿映射公网**（公网需 wss + 每设备 token + 任务签名，见
`docs/ocr-yolo-hid/CLOUD-CONTROL-DESIGN.md` §7）。

## 真机验证清单（尚未执行）

- [ ] `lsusb` 确认手机普通模式 VID/PID；udev 规则后普通用户可访问
- [ ] `getProtocol` 返回 2（AOA 2.0，HID 需 ≥2）；`start_accessory` 后
      手机重枚举为 18d1:2d00/2d01，授权弹窗处理
- [ ] 三个 HID（键盘/鼠标/触摸）注册成功，描述符被手机接受
      （`register_hid` 的分片偏移 wIndex 语义需实测确认）
- [ ] click 落点准确：四角/中心像素→绝对坐标映射、横竖屏/刘海/导航栏
      对坐标原点的影响
- [ ] swipe 轨迹平滑、无跳点；长按 duration 准确
- [ ] multiTouch 双指捏合/放大可被应用识别（Digitizer 描述符兼容性，
      部分 ROM 可能只认单点或需要 Contact Count 语义调整）
- [ ] key：字母/enter/方向键有效；`back/menu` 映射在目标 ROM 上是否生效
- [ ] 鼠标报告（绝对坐标）是否出现光标、点击是否生效（当前 click 走
      触摸通道，鼠标通道已注册但命令层未用）
- [ ] stopAll 中断长滑动后手指确实抬起；WS 断线后无粘连触摸
- [ ] token 错误被拒（401）；跨网（非同一局域网）WS 连接与心跳保活
- [ ] USB 拔插/手机重启后的恢复流程（当前需手动重启服务）
- [ ] USB 直连：serve-usb 后脚本 transport:"usb" 授权弹窗、hello ACK、
      click/swipe/key 落点、拔线后 stopAll 与重连（须人在场，见安全红线）
- [ ] 长时间运行稳定性、连续命令吞吐与 ACK 延迟


## Coordinate mode: absolute Digitizer (no relative mouse)

All touch injection uses the AOA HID **Digitizer / Touch Screen**
descriptor (Usage Page 0x0D, Usage 0x04 Touch Screen, Finger 0x22,
Tip Switch 0x42, Contact Identifier 0x51, X/Y Logical Maximum 32767,
Input Data/Var/Abs). Coordinates are absolute: report a point, the
phone touches that point; there is no relative-mouse accumulation or
acceleration to calibrate away. The auxiliary mouse descriptor is also
absolute (0..32767) and is not used for clicks. Logical range stays
0..32767 (uint16): finer than the common 0..4095 / 0..10000 ranges,
so no descriptor change or re-enumeration is needed.

Conversion: `abs = round((pixel + offset) / (realScreenSize - 1) * 32767)`.
The phone reports its REAL display size (incl. status/navigation
bars), density, insets and rotation in hello/screen, and the host
auto-calibrates from that report; explicit `--screen-width/--screen-height`
remains a manual override. `hidEvent.setOffset(x, y)` (persisted on
the phone) is the fixed-offset micro-adjustment.
