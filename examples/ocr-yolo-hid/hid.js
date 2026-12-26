// HID 示例：点击/双击/长按/滑动/多点触摸/系统键
// 打包时需要勾选：HID
// 三条通道共用同一套 hidEvent 接口，只改下面 transport 一个变量，
// 后面的动作代码完全不用动：
//   "network" 手机经 WebSocket 连主控（主控: python3 cli.py serve-backend --host 0.0.0.0 --port 8770，
//             WS 通道内置面板进程 :8765，token 看面板「WS 远程连接」区）
//   "usb"     Ubuntu 主机 USB 直连（主控: python3 cli.py serve-usb，手机点授权弹窗）
//   "ble"     手机作 GATT 客户端连 BLE HID 盒/主控（主控: python3 cli.py serve-ble）
// 注意：USB 切 accessory 模式可能断 ADB，手机不在手边时不要激活；
//       蓝牙首次配对同理，等人在场再做。

const TRANSPORT = "network"; // ble | usb | network，只改这一行切换通道

function hidConfig() {
    if (TRANSPORT === "network") {
        return {
            "transport": "network",
            "centerUrl": "ws://192.168.1.10:8765", // 改成你的主控地址
            "token": "", // 填面板显示的 WS token（面板默认生成并持久化；关了 token 才可空）
            "timeout": 15000
        };
    }
    if (TRANSPORT === "usb") {
        return { "transport": "usb", "timeout": 15000 };
    }
    return {
        "transport": "ble",
        "deviceName": "autojs-hid-ble", // 广播名或 MAC 地址，空表示默认名
        "timeout": 15000
    };
}

function main() {
    if (!features.isAvailable("hid")) {
        log("HID 未勾选打包：请在打包页勾选 HID 后重新打包");
        return;
    }

    let ok = hidEvent.init(hidConfig());
    if (!ok) {
        log("HID 初始化失败: " + hidEvent.getErrorMsg());
        return;
    }
    log("HID connected, transport=" + TRANSPORT +
        " isConnected=" + hidEvent.isConnected() +
        " transports=" + features.hidTransports());
    // 坐标微调（像素偏移，持久化）：落点系统性偏了再开，(0,0) 清除
    // hidEvent.setOffset(0, 0);

    // 坐标为屏幕像素坐标，按你的分辨率调整
    hidEvent.clickPoint(500, 800);
    sleep(500);
    hidEvent.doubleClickPoint(500, 800);
    sleep(500);
    hidEvent.press(500, 800, 2000);          // 长按 2 秒
    sleep(500);
    hidEvent.swipe(300, 1200, 300, 400, 500); // 上滑，500ms
    sleep(500);

    // 多点触摸：action 0 按下 / 2 移动 / 1 弹起，pointer 从 1 起
    hidEvent.multiTouch([
        { "action": 0, "x": 250, "y": 1800, "pointer": 1, "delay": 100 },
        { "action": 2, "x": 300, "y": 1200, "pointer": 1, "delay": 100 },
        { "action": 1, "x": 300, "y": 1200, "pointer": 1, "delay": 100 }
    ], 1000);
    sleep(500);

    // 单指按下/移动/抬起（须配对；异常时 hidEvent.stopAll() 释放全部）
    // hidEvent.touchDown(300, 1200); hidEvent.touchMove(300, 800);
    // hidEvent.touchUp(300, 800);

    hidEvent.home();
    // hidEvent.back();
    // hidEvent.recents();
    // hidEvent.openNotification();
    // 键盘：modifier 如 ""/"ctrl"/"ctrl+shift"；keyPress 的 keyCode 是
    // HID usage id（4=a），keyPressChar 直接传字符
    // hidEvent.keyPressChar("", "a");
    // hidEvent.keyPress("ctrl", 4);

    hidEvent.close(); // 先 stopAll 释放全部触摸点/按键再断开
}

main();
