// OCR 示例：PP-OCRv6 small + NCNN
// 打包时需要勾选：OCR

function main() {
    let paddleOcr = ocr.newOcr();

    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",
        "modelTier": "small",
        "numThread": 2,
        "padding": 32,
        "maxSideLen": 640,
        "backend": "auto"
    });
    if (!ok) {
        log("OCR初始化失败: " + paddleOcr.getErrorMsg());
        return;
    }

    let img = images.captureScreen();
    let result = paddleOcr.ocrImage(img, 20 * 1000, {});
    result.forEach(function (item) {
        log(item.label + " confidence=" + item.confidence +
            " x=" + item.x + " y=" + item.y +
            " width=" + item.width + " height=" + item.height);
    });
    img.recycle();

    paddleOcr.releaseAll();
}

main();
