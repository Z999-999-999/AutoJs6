// OCR 示例：截屏 -> PP-OCRv6 small (NCNN) 识别全部文字并打印坐标
// 打包时需要勾选：OCR（模型已内置进 assets，无需自备模型文件）
// 运行前：把要识别的界面切到前台；首次运行会弹录屏授权，点允许。

function main() {
    if (!features.isAvailable("ocr")) {
        log("OCR 未勾选打包：请在打包页勾选 OCR 后重新打包");
        return;
    }

    let paddleOcr = ocr.newOcr();

    // 真机验证过的默认口径：CPU 后端（Vulkan 为 opt-in）、FP16 关、
    // maxSideLen 768。自备模型时加 "modelsDir": "/sdcard/models/" 覆盖内置模型。
    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",
        "modelTier": "small",   // tiny | small | medium
        "numThread": 2,
        "padding": 32,
        "maxSideLen": 768,      // 长边缩放，0 表示不缩放
        "backend": "cpu",       // cpu | vulkan
        "useFp16": false
    });
    if (!ok) {
        log("OCR 初始化失败: " + paddleOcr.getErrorMsg());
        return;
    }

    if (!images.requestScreenCapture(false)) {
        log("录屏授权未通过，无法截屏");
        paddleOcr.releaseAll();
        return;
    }
    let img = images.captureScreen();
    log("captureScreen ok, " + img.getWidth() + "x" + img.getHeight());

    let t0 = Date.now();
    // timeout 毫秒（默认 20000）；extra 可传 { region:{x,y,width,height},
    // minConfidence:0.8 } 只识别区域/过滤低置信度，见 SCRIPT-API-SPEC §2.3
    let result = paddleOcr.ocrImage(img, 20 * 1000, {});
    log("ocr lines=" + result.length + " 耗时ms=" + (Date.now() - t0));
    result.forEach(function (item) {
        // item: { label, confidence, x, y, width, height, center:{x,y} }
        // x/y 为左上角，center 可直接用于点击
        log(item.label + " confidence=" + item.confidence +
            " x=" + item.x + " y=" + item.y +
            " width=" + item.width + " height=" + item.height +
            " center=(" + item.center.x + "," + item.center.y + ")");
    });
    img.recycle();

    paddleOcr.releaseAll();
}

main();
