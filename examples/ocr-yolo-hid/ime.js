// 输入法示例：脚本模式不弹键盘，直接输入中文并发送
// 打包时不需要勾选：输入法默认内置（本体和打包 APK 都有）
// 前置条件（只需一次）：抽屉「输入法」里按引导开启 AutoJs6 输入法
// 并设为默认输入法。之后跑脚本不用再切输入法，脚本结束自动恢复
// 正常模式（内置语燕键盘，ime.* 接口不变），不会忘记切回来。
// 未设为默认时 setScriptMode(true) 返回 false，getErrorMsg() 给
// IME_NOT_DEFAULT；关闭始终成功，务必检查返回值。
//
// 典型场景：HID 点击评论输入框（脚本模式下不弹键盘遮挡画面）
//   -> ime.inputText("哈哈哈") -> ime.pressEnter() 发送

function main() {
    if (!ime.isDefaultIme()) {
        log("AutoJs6 输入法还不是默认输入法，请先在抽屉「输入法」里开启并设为默认");
        return;
    }

    // 开启脚本模式：之后点任何输入框都不弹键盘
    if (!ime.setScriptMode(true)) {
        log("开启脚本模式失败: " + ime.getErrorMsg());
        return;
    }
    log("脚本模式: " + ime.isScriptMode());

    try {
        // TODO: 在这里用 HID / 无障碍点击目标输入框，例如：
        // hidEvent.init();
        // hidEvent.clickPoint(540, 2200);
        // sleep(800);
        toast("请在 5 秒内点击目标输入框");
        sleep(5000);

        // 直接输入中文（不走剪贴板、不弹键盘）
        if (!ime.inputText("哈哈哈")) {
            log("输入失败: " + ime.getErrorMsg());
            return;
        }
        sleep(500);

        // 发送：优先输入框的编辑器动作（发送/搜索/完成），
        // 没有编辑器动作时回退为回车键
        if (!ime.pressEnter()) {
            log("发送失败: " + ime.getErrorMsg());
            return;
        }
        log("已输入并发送");

        // 其他接口：
        // ime.pressDelete();      // 删除一个字（别名 pressBackspace）
        // ime.pressKey(66);       // 通用按键，66 = 回车，67 = 删除
        // ime.clearText();        // 清空输入框
    } finally {
        // 恢复正常模式（脚本停止/异常时运行时也会自动恢复，
        // 这里显式恢复只是更早把键盘还给用户）
        ime.setScriptMode(false);
    }
}

main();
