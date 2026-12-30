# 双模式输入法（ime）

默认内置、无需勾选（本体和打包 APK 都有，打包应用输入法名随项目名）。
解决 HID 点击输入框时系统键盘弹窗遮挡、中文只能靠剪贴板的问题。

| 模式 | 行为 |
|---|---|
| 正常模式 | 内置语燕键盘：26 键全拼 / 九键 / 双拼、候选联想、剪贴板历史、常用语、主题等 |
| 脚本模式 | 点输入框不弹键盘，脚本 `ime.inputText` 直输；脚本结束自动恢复正常模式并收起键盘 |

首次设置（只需一次）：抽屉「输入法」→ 开启 AutoJs6 输入法 → 设为默认。
安卓不允许 App 自动切换默认输入法，必须手动设一次并一直用它；
`ime.isDefaultIme()` 可启动前检查。

## 快速开始（完整可运行）

```javascript
// 输入法示例：脚本模式不弹键盘，直接输入中文并发送
// 打包时不需要勾选：输入法默认内置（本体和打包 APK 都有）
// 前置条件（只需一次）：抽屉「输入法」里按引导开启 AutoJs6 输入法
// 并设为默认输入法。之后跑脚本不用再切输入法，脚本结束自动恢复
// 正常模式（语燕键盘），不会忘记切回来。ime.* 接口不变。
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
```

## 函数列表

| 函数 | 说明 |
|---|---|
| `ime.isDefaultIme()` | 是否默认输入法 |
| `ime.setScriptMode(enabled)` | 开/关脚本模式 |
| `ime.isScriptMode()` | 当前是否脚本模式 |
| `ime.inputText(text)` | 直接输入文字 |
| `ime.pressEnter()` | 发送/回车 |
| `ime.pressDelete()` / `ime.pressBackspace()` | 删除一字 |
| `ime.pressKey(keyCode)` | 通用按键 |
| `ime.clearText()` | 清空输入框 |
| `ime.getErrorMsg()` | 最近一次错误 |

### ime.isDefaultIme()

```javascript
let ok = ime.isDefaultIme();
```

无参数。

**返回值**：`boolean` AutoJs6 输入法是否为系统默认

**示例**：

```javascript
if (!ime.isDefaultIme()) { log("请先开启并设为默认输入法"); exit(); }
```

**注意事项**：脚本开头先查，未设默认输入类方法报 `IME_NOT_DEFAULT`。

### ime.setScriptMode(enabled)

```javascript
let ok = ime.setScriptMode(enabled);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| enabled | boolean | 是 | - | `true` 脚本模式不弹键盘，`false` 正常模式 |

**返回值**：`boolean`；未设默认时开启返回 `false`+`IME_NOT_DEFAULT`，关闭始终成功

**示例**：

```javascript
ime.setScriptMode(true);
// ... 点击输入框、输入 ...
ime.setScriptMode(false);
```

**注意事项**：脚本停止/异常自动恢复正常模式。

### ime.isScriptMode()

```javascript
let ok = ime.isScriptMode();
```

无参数。

**返回值**：`boolean` 当前是否脚本模式

**示例**：

```javascript
log(ime.isScriptMode());
```

### ime.inputText(text)

```javascript
let ok = ime.inputText(text);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| text | string | 是 | - | 要输入的文字，支持中文 |

**返回值**：`boolean` 直接 commitText 到焦点输入框，不走剪贴板不弹键盘

**示例**：

```javascript
hidEvent.clickPoint(540, 2200); sleep(800);
ime.inputText("哈哈哈");
```

**注意事项**：无焦点输入框返回 `false`+`IME_NO_INPUT_FOCUS`，先点击目标输入框。

### ime.pressEnter()

```javascript
let ok = ime.pressEnter();
```

无参数。

**返回值**：`boolean` 优先编辑器动作（发送/搜索/完成），回退回车键

**示例**：

```javascript
ime.pressEnter(); // 发送评论
```

### ime.pressDelete() / ime.pressBackspace()

```javascript
let ok = ime.pressDelete();
```

无参数。

**返回值**：`boolean` 删除一字（KEYCODE_DEL），两者别名

**示例**：

```javascript
ime.pressDelete();
```

### ime.pressKey(keyCode)

```javascript
let ok = ime.pressKey(keyCode);
```

| 参数 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| keyCode | number | 是 | - | Android KeyEvent 码，如 66 回车、67 删除 |

**返回值**：`boolean` 发送按下+抬起一对事件

**示例**：

```javascript
ime.pressKey(66);
```

**注意事项**：与 HID `keyPress` 的 usage id 不同，不要混用。

### ime.clearText()

```javascript
let ok = ime.clearText();
```

无参数。

**返回值**：`boolean` 清空焦点输入框（前后双向删除）

**示例**：

```javascript
ime.clearText();
```

### ime.getErrorMsg()

```javascript
let msg = ime.getErrorMsg();
```

无参数。

**返回值**：`string | null` 最近一次失败原因

**示例**：

```javascript
if (!ok) log(ime.getErrorMsg());
```

## 错误码

`IME_NOT_DEFAULT`（未开启/未设为默认）、`IME_NO_INPUT_FOCUS`
（无焦点输入框）、`IME_INPUT_FAILED`（输入连接拒绝，可能已失焦）、
`IME_PROVIDER_MISSING`（构建接线错误）。
