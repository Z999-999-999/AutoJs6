# 内置双模式输入法（ime）

AutoJs6 内置一个双模式输入法，解决 HID 点击输入框时系统键盘弹窗
遮挡画面、中文输入只能靠剪贴板的问题。

## 两种模式

| 模式 | 行为 |
|---|---|
| 正常模式 | 内置语燕键盘：26 键全拼 / 九键 / 双拼、候选联想、剪贴板历史、常用语、主题等，与独立输入法无异。平时打字用。 |
| 脚本模式 | 点任何输入框都不弹键盘、不遮挡画面；脚本通过 `ime` 接口直接输入。脚本停止/异常自动恢复正常模式。 |

正常模式是语燕输入法（librime 引擎，离线词库）：全拼 / 九键 /
全部双拼方案、联想、常用语、无痕模式、悬浮/单手键盘、智能英文、
剪贴板历史都在键盘内可用，设置在抽屉「输入法」里深链语燕设置页。
词库经词频剪枝（≥4 字只保留真实词频词条，生僻长词可能缺失）。

## 首次设置（只需一次）

1. 打开抽屉「输入法」（打包 APK 在设置页「输入法」）。
2. 点「① 去系统设置开启输入法」，开启 AutoJs6 输入法。
3. 点「② 选择默认输入法」，选 AutoJs6 输入法。

之后跑脚本不用再去系统设置切换：脚本自己切脚本模式，结束自动
恢复，也不会忘记切回来。抽屉开关可手动切脚本模式，副标题显示
当前状态（未开启 / 未设为默认 / 正常模式 / 脚本模式）。

## 脚本 API

全部方法返回 `boolean`（`getErrorMsg()` 返回 `string | null`），
失败原因用 `ime.getErrorMsg()` 查询。完整规范见
[SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) §5。

| 方法 | 参数 | 说明 |
|---|---|---|
| `ime.setScriptMode(enabled)` | `enabled: boolean` | `true` 脚本模式（不弹键盘），`false` 正常模式；脚本停止/异常自动恢复。未设为默认输入法时开启返回 `false`，`getErrorMsg()` 给 `IME_NOT_DEFAULT`；关闭始终成功。先查 `isDefaultIme()` 并检查返回值 |
| `ime.isScriptMode()` | 无 | 当前是否脚本模式 |
| `ime.isDefaultIme()` | 无 | AutoJs6 输入法是否为系统默认输入法 |
| `ime.inputText(text)` | `text: string` | 直接输入到焦点输入框（commitText，不走剪贴板） |
| `ime.pressEnter()` | 无 | 发送：优先编辑器动作（发送/搜索/完成），回退回车键 |
| `ime.pressDelete()` | 无 | 删除一字（别名 `pressBackspace()`） |
| `ime.pressBackspace()` | 无 | `pressDelete()` 别名 |
| `ime.pressKey(keyCode)` | `keyCode: number` | 通用按键（Android KeyEvent keyCode，如 66 回车、67 删除；不是 HID usage id） |
| `ime.clearText()` | 无 | 清空焦点输入框（前后双向删除） |
| `ime.getErrorMsg()` | 无 | 最近一次失败原因，无错误为 `null` |

```js
if (!ime.isDefaultIme()) { /* 先按上文首次设置 */ }
if (!ime.setScriptMode(true)) { log(ime.getErrorMsg()); exit(); } // 未设默认返回 false
// ... 用 HID / 无障碍点击目标输入框 ...
ime.inputText("哈哈哈");         // 直接输入（commitText，不走剪贴板）
ime.pressEnter();               // 发送
ime.setScriptMode(false);       // 恢复正常模式（脚本停止也会自动恢复）
```

失败返回 `false`，`getErrorMsg()` 给可读原因（稳定前缀）：

- `IME_NOT_DEFAULT`：还没开启/设为默认，按上文首次设置做一次。
- `IME_NO_INPUT_FOCUS`：没有焦点输入框，先点击目标输入框。
- `IME_INPUT_FAILED`：输入连接拒绝（输入框可能已失焦）。
- `IME_PROVIDER_MISSING`：构建接线错误（正常包不会出现）。

完整示例见 `examples/ocr-yolo-hid/ime.js`（输入 + 回车发送）。

## 打包关系

输入法**默认内置、不做勾选**：本体和打包独立 APK 都带
（`modules/feature-ime` + `modules/feature-yuyan` 常驻依赖），
脚本 `ime` 全局永远存在。语燕增量约 14 MiB（剪枝词库 XZ 约
6.6 MiB + librime .so 约 4.3 MiB + 其余词库/代码，arm64）。

输入法名称随应用名：本体在系统输入法列表里叫「AutoJs6 输入法」，
打包独立 APK 叫「<项目名> 输入法」（project.json 的 `name`，打包时
改写 manifest 里 IME 服务的 label；错误提示与设置页文案同样随
应用名）。

## 引擎与词库来源

正常模式键盘 vendor 自语燕输入法（`Z999-999-999/YuyanIme-android`
`feat/slim-apk`，`modules/feature-yuyan`，包名保持 `com.yuyan.*`，
宿主包名不变；原 Trime 内置键盘已于 2026-12-29 移除）。librime
1.11.2 自编译四 ABI（arm64-v8a/armeabi-v7a/x86/x86_64）.so（上游预编译 .so 有包名校验不能用），
词库词频剪枝后 XZ 打包、首次安装解压。细节与再生步骤见
`modules/feature-yuyan/README.md` 与 `payload/README.md`。
剪贴板历史由输入法记录，公开发行前需在宿主隐私政策声明；
词库再分发权利待维护者确认。
