// 综合示例：OCR 找文字 -> HID 点击其中心；找不到退到 YOLO 找图标点击
// 打包时需要勾选：OCR + YOLO + HID
// 运行前：目标界面切到前台；YOLO 权重放 MODEL_DIR（见 yolo.js）；
//         HID 主控已启动，centerUrl 改成你的主控地址（见 hid.js）。

const TARGET_TEXT = "关注";            // OCR 要找的文字，改成你的目标
const MODEL_DIR = "/sdcard/脚本/";
const LABELS = ["aixin", "pinglun", "2", "3", "4", "share"];

function ocrFind(img, text) {
    let paddleOcr = ocr.newOcr();
    let ok = paddleOcr.initOcr({
        "type": "paddleOcrNcnnV6",
        "modelTier": "small",
        "numThread": 2,
        "padding": 32,
        "maxSideLen": 768,
        "backend": "cpu",
        "useFp16": false
    });
    if (!ok) {
        log("OCR 初始化失败: " + paddleOcr.getErrorMsg());
        return null;
    }
    let lines = paddleOcr.ocrImage(img, 20 * 1000, {});
    paddleOcr.releaseAll();
    for (let i = 0; i < lines.length; i++) {
        if (lines[i].label.indexOf(text) >= 0) {
            return {
                x: Math.round(lines[i].x + lines[i].width / 2),
                y: Math.round(lines[i].y + lines[i].height / 2),
                label: lines[i].label
            };
        }
    }
    return null;
}

function yoloFind(img, name) {
    let yolov8s = yolov8Api.newYolov8();
    let config = yolov8s.getDefaultConfig(
        "yolov8s-640", 640, 0.25, 0.35, "ALL", 0, LABELS
    );
    let ok = yolov8s.initYoloModel(
        config,
        MODEL_DIR + "model.ncnn.param",
        MODEL_DIR + "model.ncnn.bin"
    );
    if (!ok) {
        log("YOLO 初始化失败: " + yolov8s.getErrorMsg());
        return null;
    }
    let dets = yolov8s.detectBitmap(img, [name]);
    yolov8s.release();
    if (dets.length === 0) return null;
    let d = dets[0];
    return {
        x: Math.round((d.left + d.right) / 2),
        y: Math.round((d.top + d.bottom) / 2),
        label: d.name + " conf=" + d.confidence
    };
}

function main() {
    let missing = ["ocr", "yolo", "hid"].filter(function (f) {
        return !features.isAvailable(f);
    });
    if (missing.length > 0) {
        log("未勾选打包: " + missing.join(",") + "，请在打包页勾选后重新打包");
        return;
    }

    if (!images.requestScreenCapture(false)) {
        log("录屏授权未通过，无法截屏");
        return;
    }
    let img = images.captureScreen();

    let target = ocrFind(img, TARGET_TEXT);
    if (target) {
        log("OCR 找到「" + target.label + "」center=(" + target.x + "," + target.y + ")");
    } else {
        log("OCR 未找到「" + TARGET_TEXT + "」，退到 YOLO 找 aixin 图标");
        target = yoloFind(img, "aixin");
        if (target) {
            log("YOLO 找到 " + target.label + " center=(" + target.x + "," + target.y + ")");
        }
    }
    img.recycle();

    if (!target) {
        log("目标未找到，不点击");
        return;
    }

    // 只改 transport 切换通道，动作代码不变（见 hid.js 三种配置）
    let ok = hidEvent.init({
        "transport": "network",
        "centerUrl": "ws://192.168.1.10:8765", // 改成你的主控地址
        "token": "", // 填面板显示的 WS token（关了 token 才可空）
        "timeout": 15000
    });
    if (!ok) {
        log("HID 初始化失败: " + hidEvent.getErrorMsg());
        return;
    }
    hidEvent.clickPoint(target.x, target.y);
    log("HID clicked (" + target.x + "," + target.y + ")");
    hidEvent.close();
}

main();
