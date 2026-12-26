# 云控后台（hid-host）交接说明

> 用途：交给其他 AI 工具/开发者重新开发云控后台 UI 与功能时使用。
> **红线：不影响现有功能。** 新开发必须与现行面板并行隔离，设备协议与状态格式保持兼容（见 §6 兼容契约），验证通过后再切换。
> 基线：分支 `feature/ocr-yolo-hid`，hid-host 单测 154/154（2026-12-24）。PR #1 仅触发 CI，不合并。

## 1. 系统全景

单进程 Python 主控 `hid-host`，无第三方依赖（标准库），一台 Ubuntu 主机 USB 连手机：

| 端口 | 服务 | 说明 |
|---|---|---|
| 8770 | 面板 HTTP | 管理 UI + JSON API，**无鉴权，仅局域网，禁止映射公网** |
| 8765 | HID WS 远程 | 手机 App `hidEvent.init({transport:"network"})` 连入，指令最终经 USB AOA 注入 |
| 8766 | 云控 WS | 手机云控客户端注册/心跳/任务下发/日志回传，配对码+设备 token |

手机端三条通信通道（WS 远程、USB App 通道、蓝牙 BLE）全部**手机发起连接、主控监听**；
唯一主控发起的是 USB 切配件模式（AOA）与 HID 注入本身。纯网络 HID 不存在：注入最后一公里是 USB 线（或蓝牙盒）。

## 2. 代码结构（hid-host/，约 8600 行）

| 文件 | 行数 | 职责 |
|---|---|---|
| `backend.py` | ~3860 | 面板 HTTP 服务+内嵌前端 HTML/JS、设备列表合并、自动激活、通道状态、日志 |
| `cloud.py` | ~1770 | 云控 WS 服务端：注册/配对/token 续期、任务队列、脚本库、词库、日志 |
| `aoa_hid.py` | ~790 | AOA 配件模式切换、HID 描述符注册、Digitizer 触摸报告注入 |
| `commands.py` | ~680 | HID 指令模型与校验（click/swipe/key/multiTouch 等） |
| `cli.py` | ~600 | 入口：`serve-backend`（面板全包）/`serve`/`serve-usb`/`serve-ble`（独立进程模式） |
| `server.py` | ~520 | HID WS 服务端（8765） |
| `ble_channel.py` | ~170 | 蓝牙 NUS 通道（手机作 GATT 客户端） |
| `usb_channel.py` | ~115 | USB bulk App 通道 |
| `channel_report.py` | ~85 | 通道状态上报模型 |
| `tests/test_hid_host.py`、`tests/test_cloud.py` | — | 单测合计 154 项 |

仓库位置：`Z999-999-999/AutoJs6` 分支 `feature/ocr-yolo-hid` 的 `hid-host/` 目录；
手机端对应模块：`modules/feature-cloud`（云控客户端）、`modules/feature-hid`（HID 三通道）。
脚本 API 文档：https://z999-999-999.github.io/AutoJs6-Documentation/ （云控类/控制类二级目录）。

## 3. 面板 HTTP API（8770，JSON）

GET：`/api/status`（设备合并列表+通道状态）、`/api/health`、`/api/cloud/status`、
`/api/cloud/scripts`、`/api/cloud/scripts/<id>`、`/api/cloud/logs`、`/api/logs`

POST：`/api/scan`、`/api/activate`、`/api/register-hid`、`/api/unregister-hid`、
`/api/app-channel`、`/api/app-channel/request`、`/api/ws/token`、
`/api/cloud/scripts`（上传）、`/api/cloud/scripts/update`、`/api/cloud/scripts/delete`、
`/api/cloud/wordbank`（保存远程词库）、`/api/cloud/wordbank/sync`（同步到设备本地）、
`/api/cloud/task`（下发，支持 scriptId/inline、deviceId/group/all、params、schedule）、
`/api/cloud/task/stop`、`/api/cloud/pairing`（生成配对码）、`/api/cloud/pairing/delete`、
`/api/cloud/device/revoke`（吊销设备 token）、`/api/cloud/token`、
`/api/auto-activate`（双自动开关）、`/api/reset`、`/api/inject`（手动注入）、
`/api/offset`（坐标偏移）、`/api/calibrate/five-point`、`/api/logs/clear`、`/api/channels/<...>`（外部进程上报）

## 4. 云控 WS 协议（8766，信封格式）

信封：`{"v":1,"id":"<uuid>","type":"...","ts":<毫秒>,"payload":{...}}`

手机→主控：`device.register`（含 deviceId/hardwareId/appPackage/设备名/分组/配对码或 token）、
`ping`/`pong`、`task.ack`、`task.status`（running/succeeded/failed/stopped）、
`wordbank.synced`（回执条数/版本）、`log.batch`、`error`

主控→手机：注册结果（下发/续期设备 token、owner）、任务下发（taskId/脚本源码快照/params/schedule）、
远程停止、词库同步 `wordbank.sync`、心跳。

脚本侧 API（手机端已定版，勿改）：`cloud.getTaskInfo()` → `{taskId,name,deviceId,params}`、
`cloud.params`、`cloud.log()`、`cloud.reportProgress()`、`cloud.isCancelled()`；
脚本首行 `// @params {...}` 为参数模板，面板下发弹窗按模板生成表单并保留上次配置；
评论词来源 `commentSource=local|remote`，本地词库文件 `/sdcard/脚本/comment-wordbank.txt`。

## 5. 状态文件格式

路径由环境变量 `HID_HOST_STATE_FILE` 指定（默认 `~/.hid-host-panel-state.json`）。
新服务器部署：`/var/lib/hid-host/panel-state.json`；旧服务器：`/tmp/hid-host-state.json`。

顶层字段：`autoHid`、`autoApp`（双自动开关）、`wsToken`、`wsNoToken`、
`cloudToken`、`cloudNoToken`、`cloudAuth`（配对码哈希/设备 token 哈希/脚本库/词库/任务记录，
由 `cloud.export_state()` 导出）、`helloBySerial`（按序列号的 hello 身份，含 hardwareId，
面板重启后仍能合并设备行）。

**注意：状态文件含 token 明文与哈希，交接包不包含真实状态文件；新开发读写必须兼容旧字段，新增字段只能追加。**

## 6. 不能破坏的兼容契约（红线）

1. **设备协议**：8766 信封格式与消息 type、8765 HID hello/指令格式不变；已打包分发 APK 零迁移。
2. **配对码/token**：配对码 8 位（可设 6–8）、默认 24h/1 次、服务端只存 SHA-256 哈希；
   设备 token 每次注册自动续期（滑动 90 天，旧 token 10 分钟宽限）；单台吊销立即断开；
   旧共享 token 兼容迁移（authMode=legacy-shared）。错误码 `PAIRING_INVALID`/`TOKEN_EXPIRED`/`TOKEN_REVOKED` 不变。
3. **脚本库**：上传/编辑升版本/删除、下发取源码快照记录 scriptId+scriptVersion；持久化重启不丢。
4. **下发**：inline 与 scriptId 两路都保留；按物理设备去重（分组/全部下发同一手机只发一次）；
   串行队列、幂等、离线补发、远程停止。
5. **日志**：两处日志每行带执行时间（当天时分秒、跨天带日期）；内容中文（保留 deviceId 等技术标识）；
   token 脱敏，禁止明文打印。
6. **词库**：远程保存版本递增、同步落盘设备本地、回执条数/版本、local/remote 切换。
7. **hardwareId 合并**：`hw-`+SHA-256(ANDROID_ID)（不带包名，同签名多 App 一致；Widevine 在荣耀
   是 per-app 已弃用优先）；面板一行一台物理设备，分列云控/WS 远程/USB 配件·App 通道/蓝牙，
   各通道独立开关；同 IP+型号+屏幕二次合并兜底。
8. **HID 注入**：Digitizer 绝对坐标 0–32767、自动校准+setOffset；描述符含 In Range/Confidence；
   USB 扫描连续 4 次漏检才拆会话、bulk 重开退避；App 通道 15 秒心跳+60 秒过期判定。
9. **通道独立性**：HID 注入与 App 通道、自动激活与自动请求 App 连接分开显示分开开关；
   云控在线时 HID WS 必须能连（会话保槽，防互踢）。

## 7. 部署方式

启动：`python3 cli.py serve-backend --host 0.0.0.0 --port 8770`（内置 USB+WS 8765+云控 8766，单进程全包）。
依赖：Python 3 标准库 + pyusb（USB 通道）；防火墙只放行局域网网段到 8770/8765/8766。

- **新服务器**（2026-12-24 起，OPPO 真机）：代码 `/opt/hid-host`，systemd 服务 `hid-host`
  已 enable 开机自启，状态 `/var/lib/hid-host/panel-state.json`，面板为局域网地址 8770。
- **旧服务器**（荣耀等 4 台）：面板跑在 `/tmp/hid-host-v18`，重启需手动重起；其 8000 端口
  OTG 中控是用户既有系统，**不要动**。荣耀 USB 当前物理断开待重插。

## 8. 测试方法

- 单测：`python3 -m unittest discover -s tests`（154 项须全过）。
- CI：推分支 `feature/ocr-yolo-hid`，PR #1 触发；`coverage` 红叉是 fork 缺文档仓的已知问题，忽略。
- 真机冒烟：面板生成配对码→App 填地址+配对码→在线→脚本库下发 dryRun 任务→日志带时间回传→远程停止。
- 通道长测：USB 插着跑 40 分钟，日志无「设备消失」刷屏；云控在线同时 HID WS 连接成功。

## 9. 已知问题与待办

- 面板管理端无鉴权、明文 ws，仅局域网；公网/SaaS 化前需统一加鉴权与 wss（二期若依方案已定版未开工，
  设计见仓库 `docs/ocr-yolo-hid/CLOUD-CONTROL-DESIGN.md` §10.3：管理端若依二开、核心保持 Python）。
- 定时任务仅展示 schedule，服务端定时下发未做；数据 CRUD（cloud.data.*）二期。
- 蓝牙 HID 未真机配对验证；多设备同时注入未验证。
- WS token 曾在任务 params/面板记录可见，建议轮换。
- 设置页来源标签配对后不即时刷新（重进正常）。

## 10. 隔离开发建议（不影响现有功能）

1. **新分支/新目录并行**：在仓库开新分支（如 `feature/panel-v2`）或新目录 `hid-host-v2/` 开发，
   现行 `hid-host/` 与线上 systemd 服务保持运行不动。
2. **接口兼容层**：新后台先只做面板 UI/API 层，复用现有 `cloud.py`/`aoa_hid.py` 核心与
   §3/§4 协议；如需改协议，先加兼容层双写双读，旧 APK 能连新后台再切换。
3. **状态文件只读副本**：开发调试用状态文件副本（改 `HID_HOST_STATE_FILE` 指向副本），
   不直接写线上状态；上线切换前备份状态文件，保留一键回滚到旧面板。
4. **端口隔离**：新面板用其他端口（如 8771）与旧面板同机并行验证，云控 8766 同一时刻只能一个进程监听，
   切换时停旧起新并验证设备自动重连。
5. **验收门槛**：单测全过 + 真机配对/下发/日志/词库/HID 五项冒烟 + 设备一行合并正确，才允许替换线上。
