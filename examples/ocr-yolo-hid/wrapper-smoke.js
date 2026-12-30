// Wrapper 冒烟脚本（真机，无需模型文件）
// 验证 PLAN.md §7.1 的五处未知：实例方法可调用、NativeObject config、
// getDefaultConfig 返回 JS 对象、captureScreen 结果可入参、结果为真数组。
// 打包勾选：OCR + YOLO（本体开发全开时直接跑）

function main() {
    log("features ocr=" + features.isAvailable("ocr") +
        " yolo=" + features.isAvailable("yolo") +
        " hid=" + features.isAvailable("hid") +
        " hidTransports=" + features.hidTransports());

    // ---- YOLO 实例面 ----
    let yolov8s = yolov8Api.newYolov8();
    log("yolo instance: " + yolov8s + " initialized=" + yolov8s.isInitialized());

    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.25, 0.35, "ALL", 0, ["aixin", "pinglun", "2", "3", "4", "share"]
    );
    log("config typeof=" + typeof config + " json=" + JSON.stringify(config));
    config["num_thread"] = 2; // 规格示例的改法应被 init 认

    // 模型文件不存在：应返回 false + 可读错误，而不是抛异常/找不到方法
    let ok = yolov8s.initYoloModel(
        config, "/sdcard/nope.ncnn.param", "/sdcard/nope.ncnn.bin"
    );
    log("initYoloModel(missing files) ok=" + ok + " err=" + yolov8s.getErrorMsg());

    // ---- OCR 实例面 ----
    let paddleOcr = ocr.newOcr();
    log("ocr instance: " + paddleOcr + " initialized=" + paddleOcr.isInitialized());
    ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",
        "modelTier": "small",
        "numThread": 2,
        "padding": 32,
        "maxSideLen": 768,
        "backend": "cpu",
        "useFp16": false,
        "modelsDir": "/sdcard/nope-ocr-models/"
    });
    log("initOcr(missing dir) ok=" + ok + " err=" + paddleOcr.getErrorMsg());

    // ---- Bitmap 来源：captureScreen 结果直接入参（未初始化应返回 []）----
    try {
        let img = images.captureScreen();
        let yoloResult = yolov8s.detectBitmap(img, ["pinglun"]);
        log("detectBitmap isArray=" + Array.isArray(yoloResult) +
            " length=" + yoloResult.length + " err=" + yolov8s.getErrorMsg());
        // err 应为 "not initialized" 类；若为 YOLO_INVALID_IMAGE，
        // 说明 bitmapOf 没认出 captureScreen 的返回类型，需回传其类名。
        let ocrResult = paddleOcr.ocrImage(img, 20 * 1000, {});
        log("ocrImage isArray=" + Array.isArray(ocrResult) +
            " length=" + ocrResult.length + " err=" + paddleOcr.getErrorMsg());
        ocrResult.forEach(function (item) { log(item.label); }); // 空数组不执行
        img.recycle();
    } catch (e) {
        log("captureScreen smoke skipped/failed: " + e);
    }

    // ---- 释放幂等 + getErrorMsg 归一 ----
    log("yolov8Api.getLastRawStats typeof=" +
        typeof yolov8Api.getLastRawStats +
        " value=[" + yolov8Api.getLastRawStats() + "]");
    log("release yolo=" + yolov8s.release() + " again=" + yolov8s.release());
    log("releaseAll ocr=" + paddleOcr.releaseAll());
    // 故意不释放第二个实例：脚本停止后应被自动兜底释放（无崩溃即过）
    let leaked = yolov8Api.newYolov8();
    log("leaked instance created (auto-release on stop): " + leaked);
}

main();
