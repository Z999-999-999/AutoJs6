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
