// YOLO 示例：现有 YOLOv8s NCNN 权重，脚本端传参
// 打包时需要勾选：YOLO

function main() {
    let yolov8s = yolov8Api.newYolov8();

    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.25, 0.35, "ALL", 0,
        ["aixin", "pinglun"]
    );

    let ok = yolov8s.initYoloModel(
        config,
        "/sdcard/model.ncnn.param",
        "/sdcard/model.ncnn.bin"
    );
    if (!ok) {
        log("初始化yolov8s失败: " + yolov8s.getErrorMsg());
        return;
    }

    let bitmap = images.captureScreen();
    // 只取 pinglun 类；传 [] 或不传表示不过滤
    let result = yolov8s.detectBitmap(bitmap, ["pinglun"]);
    // dets=0 时看原始输出诊断：shape/逐通道范围/top 分数。
    // 若模型是按拉伸整屏或 BGR 导出，改 config 后重新 init 再测：
    //   config["preprocess"] = "stretch";  // 或保持 "letterbox"
    //   config["channelOrder"] = "bgr";    // 或保持 "rgb"
    log("typeof instance getLastRawStats=" + typeof yolov8s.getLastRawStats +
        " global=" + typeof yolov8Api.getLastRawStats);
    log(typeof yolov8s.getLastRawStats === "function"
        ? yolov8s.getLastRawStats()
        : yolov8Api.getLastRawStats());
    result.forEach(function (item) {
        log(item.name + " confidence=" + item.confidence +
            " left=" + item.left + " top=" + item.top +
            " right=" + item.right + " bottom=" + item.bottom);
    });
    bitmap.recycle();

    yolov8s.release();
}

main();
