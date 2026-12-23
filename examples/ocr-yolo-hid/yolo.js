// YOLO 示例：截屏 -> YOLOv8s NCNN 检出并打印类别/置信度/框
// 打包时需要勾选：YOLO（运行时内置，权重自备）
// 权重随包分发：把 model.ncnn.param + model.ncnn.bin 放进项目目录的
//   models/ 子目录（与 project.json、main.js 同级），打包时整个项目
//   目录随包进 APK，相对路径按项目目录解析，本体调试与独立 APK 同一
//   写法。注意必须是项目（文件夹）打包，单脚本文件打包只带脚本本身。
// 也可以外置：MODEL_DIR 改成 "/sdcard/脚本/" 等绝对路径，权重不随包。
// 运行前把目标界面切到前台（示例模型是抖音界面专用训练，
// 停在抖音视频界面才有检出；换自己的模型改 LABELS 与阈值）。

const MODEL_DIR = "models/";
// 类别顺序必须与训练时一致，类别数写错检出恒为 0。
// 这组是示例模型的真实 6 类：点赞/评论/收藏/转发/关注/分享。
const LABELS = ["aixin", "pinglun", "2", "3", "4", "share"];

function main() {
    if (!features.isAvailable("yolo")) {
        log("YOLO 未勾选打包：请在打包页勾选 YOLO 后重新打包");
        return;
    }

    let yolov8s = yolov8Api.newYolov8();

    // getDefaultConfig(modelName, inputSize, confThreshold, iouThreshold,
    //                  bindCpu, useVulkan, labels)
    // 速度：FP32 权重 CPU 约 2.85s/帧（真机实测）。useVulkan 传 1 或
    // "auto" 走 GPU、config["num_thread"] 调线程数，都需真机对比检出
    // 与耗时后再定；换 FP16/INT8 权重或减小 inputSize 同理。
    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.25, 0.35, "ALL", 0, LABELS
    );
    // 预处理默认 letterbox + rgb（真机验证最佳）。检出为 0 且怀疑
    // 训练口径不同时，可改下面两行后重新 init 对比：
    // config["preprocess"] = "stretch";   // 或保持 "letterbox"
    // config["channelOrder"] = "bgr";     // 或保持 "rgb"

    let ok = yolov8s.initYoloModel(
        config,
        MODEL_DIR + "model.ncnn.param",
        MODEL_DIR + "model.ncnn.bin"
    );
    if (!ok) {
        log("初始化 yolov8s 失败: " + yolov8s.getErrorMsg());
        return;
    }

    if (!images.requestScreenCapture(false)) {
        log("录屏授权未通过，无法截屏");
        yolov8s.release();
        return;
    }
    let bitmap = images.captureScreen();
    log("captureScreen ok, " + bitmap.getWidth() + "x" + bitmap.getHeight());

    let t0 = Date.now();
    // 只取 pinglun 类传 ["pinglun"]；传 [] 表示不过滤、全部返回
    let result = yolov8s.detectBitmap(bitmap, []);
    log("yolo dets=" + result.length + " 耗时ms=" + (Date.now() - t0));
    result.forEach(function (item) {
        // item: { name, label, classId, confidence, left, top, right,
        //         bottom, width, height, center:{x,y} }，label 是 name 别名
        log(item.name + " classId=" + item.classId +
            " confidence=" + item.confidence +
            " [" + item.left + "," + item.top + "," +
            item.right + "," + item.bottom + "]" +
            " center=(" + Math.round(item.center.x) +
            "," + Math.round(item.center.y) + ")");
    });
    if (result.length === 0) {
        // dets=0 时看原始输出诊断：shape/逐通道范围/top 分数，
        // 先确认类别数与预处理口径，再动阈值。
        // 实例方法与全局 yolov8Api.getLastRawStats()（最近实例）等价
        log("rawStats:\n" + yolov8s.getLastRawStats());
    }
    bitmap.recycle();

    yolov8s.release();
}

main();
