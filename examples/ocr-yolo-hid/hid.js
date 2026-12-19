// HID 示例：蓝牙 HID 点击、滑动、多点触摸、系统键
// 打包时需要勾选：HID

function main() {
    let ok = hidEvent.init({
        "transport": "ble",
        "deviceName": "",
        "timeout": 15000
    });
    if (!ok) {
        log("HID初始化失败: " + hidEvent.getErrorMsg());
        return;
    }

    hidEvent.clickPoint(500, 800);
    sleep(500);
    hidEvent.doubleClickPoint(500, 800);
    sleep(500);
    hidEvent.press(500, 800, 2000);
    sleep(500);
    hidEvent.swipe(300, 1200, 300, 400, 500);
    sleep(500);

    hidEvent.multiTouch([
        { "action": 0, "x": 250, "y": 1800, "pointer": 1, "delay": 100 },
        { "action": 2, "x": 300, "y": 1200, "pointer": 1, "delay": 100 },
        { "action": 1, "x": 300, "y": 1200, "pointer": 1, "delay": 100 }
    ], 1000);

    hidEvent.home();
    hidEvent.close();
}

main();
