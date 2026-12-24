# 云控任务脚本（cloud）

打包勾选「云控」后 APK 启动自动连接中控（WS :8766）、配对注册、
接收下发的 JS 任务串行执行，日志/进度实时回传，支持远程停止、
断线重连、任务幂等。任务脚本里 OCR/YOLO/HID/IME 写法与本地脚本
完全一致，只多了 `cloud` 任务上下文（对齐 EC `ecloud.getTaskInfo()`）。

`cloud` 只在云控任务内有上下文；本地运行是占位对象，先用
`cloud.isInTask()` 判断即可一份脚本本地调试、云控上线。

## 快速开始（完整可运行）

```javascript
/**
 * 云控任务示例：中控下发的 JS 流程长这样。
 *
 * 打包勾选「云控」并填预设（中控地址/token/设备名/分组）后，APK
 * 启动自动连接中控、注册设备；中控下发任务（inline 源码 + params
 * + requires）后在本机串行执行，本文件就是一段被下发的源码示例。
 *
 * 本地手动运行也可以：cloud 是占位对象，isInTask() 为 false，
 * params 用本地默认值，reportProgress 跳过——同一份流程本地调试、
 * 云控上线不用改代码。
 *
 * 下发示例（中控侧 payload）：
 * {
 *   "taskId": "task-uuid",
 *   "name": "云控示例流程",
 *   "script": { "mode": "inline", "source": "<本文件源码>", "sha256": "<源码 sha256>" },
 *   "params": { "keyword": "哈哈哈", "rounds": 3 },
 *   "requires": ["cloud"],
 *   "timeoutMs": 600000
 * }
 */

let inTask = cloud.isInTask();
// EC 风格写法（对齐 ecloud.getTaskInfo()）：一次取齐任务信息与参数，
// 与 cloud.params / cloud.taskId / cloud.deviceId 等价，二选一即可。
let taskInfo = cloud.getTaskInfo();
let params = inTask ? taskInfo.params : {};
let keyword = params.keyword || "哈哈哈";
let rounds = params.rounds || 3;

log("云控示例开始 inTask=" + inTask +
    " taskId=" + taskInfo.taskId + " name=" + taskInfo.name +
    " deviceId=" + cloud.deviceId +
    " keyword=" + keyword + " rounds=" + rounds);

for (let i = 1; i <= rounds; i++) {
    // 协作停止检查点：中控远程停止后 isCancelled() 为 true，
    // 主动退出比被强停干净（强停在 5 秒宽限后发生）。
    if (inTask && cloud.isCancelled()) {
        log("收到停止指令，第 " + i + " 轮前退出");
        break;
    }

    // === 业务流程写在这里 ===
    // OCR / YOLO / HID / IME 与本地脚本完全一致，例如：
    //   let ocrInstance = ocr.newOcr(); ...
    //   hidEvent.init(); hidEvent.clickPoint(x, y);
    //   ime.inputText(keyword);
    // 本示例只做等待，演示进度/日志/心跳回传。
    sleep(1000);

    log("第 " + i + "/" + rounds + " 轮完成");
    if (inTask) {
        cloud.reportProgress(i / rounds, "已完成 " + i + "/" + rounds + " 轮");
        // 长等待时定期 heartbeat() 续命看门狗（10 分钟无动静判定卡死）；
        // reportProgress 和 log() 本身也会续命。
        cloud.heartbeat();
    }
}

log("云控示例结束");
// 脚本返回值作为结果摘要回传中控。
({ keyword: keyword, rounds: rounds, inTask: inTask });
```

## 参数模板（下发弹窗自动生成表单）

脚本首行写 `// @params {...}` JSON 模板，面板下发弹窗按模板生成
参数表单（开关/数字/数组每行一条/下拉），配置保留下次自动带上：

```javascript
// @params {"dryRun":true,"durationMin":10,"commentSource":"local","keywords":["试管","机构"],"probComment":50,"limitComment":20}
let info = cloud.getTaskInfo();
let p = info.params;
log("试运行=" + p.dryRun + " 时长=" + p.durationMin);
```

评论词库：面板粘贴评论词保存为远程词库，可同步到设备本地
`/sdcard/脚本/comment-wordbank.txt`；下发参数 `commentSource`
选 `"local"` 用设备本地词库、`"remote"` 随任务下发远程词库。

## 成员列表

| 成员 | 类型 | 说明 |
|---|---|---|
| `cloud.getTaskInfo()` | 方法 | 任务信息一次取齐 |
| `cloud.params` | object | 下发参数 |
| `cloud.taskId` / `cloud.deviceId` | string | 任务 id / 设备 id |
| `cloud.isInTask()` | 方法 | 是否在云控任务内 |
| `cloud.reportProgress(progress, message?)` | 方法 | 回传进度 |
| `cloud.heartbeat()` | 方法 | 长等待续命 |
| `cloud.log(text)` | 方法 | 任务日志 |
| `cloud.isCancelled()` | 方法 | 协作停止检查 |

### cloud.getTaskInfo()

```javascript
let info = cloud.getTaskInfo();
```

无参数。

**返回值**：`object` `{taskId, name, deviceId, params}`；任务外各字段读空、永不抛错

**示例**：

```javascript
let info = cloud.getTaskInfo();
log(info.name + " " + JSON.stringify(info.params));
```

**注意事项**：EC 风格写法，与 `cloud.params/taskId/deviceId` 等价二选一。

### cloud.params / cloud.taskId / cloud.deviceId

```javascript
let keyword = cloud.params.keyword;
```

无参数。

**返回值**：`params` 下发参数对象（任务外 `{}`）；`taskId/deviceId` 字符串（任务外 `""`）。设备唯一编号 hardwareId 跨 App 一致，面板按物理设备合并一行

**示例**：

```javascript
let rounds = cloud.params.rounds || 3;
```

**注意事项**：params 是任务开始时快照。

### cloud.isInTask()

```javascript
let ok = cloud.isInTask();
```

无参数。

**返回值**：`boolean` 是否在云控任务内，永不抛错

**示例**：

```javascript
let p = cloud.isInTask() ? cloud.params : { rounds: 3 };
```

**注意事项**：本地/云控双跑判断。

### cloud.reportProgress(progress, message?)

```javascript
cloud.reportProgress(progress, message);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| progress | number | 是 | - | 进度 0.0–1.0，越界钳制 |
| message | string | 否 | 无 | 进度文案 |

**返回值**：无返回值；回传面板并续命看门狗

**示例**：

```javascript
cloud.reportProgress(i / rounds, "已完成 " + i + "/" + rounds);
```

### cloud.heartbeat()

```javascript
cloud.heartbeat();
```

无参数。

**返回值**：无返回值；长等待续命

**示例**：

```javascript
sleep(60000); cloud.heartbeat();
```

**注意事项**：无日志/进度/心跳超 10 分钟判定卡死停任务；log/reportProgress 也续命。

### cloud.log(text)

```javascript
cloud.log(text);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| text | string | 是 | - | 日志内容 |

**返回值**：无返回值；归集到任务日志流批量回传，断线暂存补发

**示例**：

```javascript
cloud.log("第1轮完成");
```

**注意事项**：普通 `log()` 也自动回传，无需改用 cloud.log。日志带执行时间、中文输出。

### cloud.isCancelled()

```javascript
let stopped = cloud.isCancelled();
```

无参数。

**返回值**：`boolean` 中控远程停止/超时宽限后为 `true`

**示例**：

```javascript
while (!cloud.isCancelled()) { /* 业务循环 */ sleep(1000); }
```

**注意事项**：长循环轮询主动退出；宽限 5 秒后框架强停。

## 约定

- 任务串行执行（同一时刻一个，其余排队），每任务独立引擎，
  全局变量互不污染；结束统一释放 OCR/YOLO/HID/IME。
- 脚本返回值作为结果摘要回传；终态 `succeeded/failed/stopped/timeout`。
  远程停止后脚本优雅退出也记 `stopped`（已停止），不记成功。
- 云控断线快速重连：首重试约 0.5 秒、退避封顶 10 秒，心跳 5 秒；
  服务重启后通常数秒内重新上线。
- 抖音任务启动参数拆分：`autoLaunchDouyin`（自动启动抖音）与
  `confirmDouyinHome`（OCR 确认首页）两个开关；旧名 `launchDouyin`
  兼容，`launchDouyin=false` = 不自动启动且不确认首页（假定已手动
  进抖音）。手动启动但仍确认：`autoLaunchDouyin=false` +
  `confirmDouyinHome=true`。
- 下发带 `requires`（如 `["ocr","yolo","hid"]`）时设备预检能力，
  缺功能拒绝入队回原因。
- 截图类任务先在云控页连接设置里手动申请一次截图权限，
  下发脚本 `requestScreenCapture()` 直接加入不再弹框。
- 配对：面板生成配对码，App 只填中控地址+配对码，设备 token
  自动保存续期（滑动 90 天），换后台重新配对。
