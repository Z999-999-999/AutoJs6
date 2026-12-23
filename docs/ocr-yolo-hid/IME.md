# 内置双模式输入法（ime）

AutoJs6 内置一个双模式输入法，解决 HID 点击输入框时系统键盘弹窗
遮挡画面、中文输入只能靠剪贴板的问题。

## 两种模式

| 模式 | 行为 |
|---|---|
| 正常模式 | 简单拼音键盘：拼音串输入 + 候选字/词选择，英文/数字/符号页，删除/空格/回车。平时打字用。 |
| 脚本模式 | 点任何输入框都不弹键盘、不遮挡画面；脚本通过 `ime` 接口直接输入。脚本停止/异常自动恢复正常模式。 |

正常模式定位是「能简单打字」：全拼输入、候选按词频排序、支持
拼音前缀补全（如 `niha` 出「你好」）、空格选首选。不做云输入、
学习、模糊音、双拼等复杂功能；需要强输入法时仍可切回系统输入法。
候选栏右侧有「剪贴板」面板入口和「⌄」收起按钮：输入完点 ⌄
折叠隐藏键盘（未上屏的拼音串按原样上屏），再点输入框自动重新
弹出。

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
| `ime.setScriptMode(enabled)` | `enabled: boolean` | `true` 脚本模式（不弹键盘），`false` 正常模式；脚本停止/异常自动恢复。注意：未设为默认输入法时也返回 `true`（只置标志），先查 `isDefaultIme()` |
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
ime.setScriptMode(true);        // 开启脚本模式（不弹键盘）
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
（`modules/feature-ime` 常驻依赖），脚本 `ime` 全局永远存在。
包体增量约 0.2 MiB（主要是拼音词表 asset，压缩后约 208 KiB）。

输入法名称随应用名：本体在系统输入法列表里叫「AutoJs6 输入法」，
打包独立 APK 叫「<项目名> 输入法」（project.json 的 `name`，打包时
改写 manifest 里 IME 服务的 label；错误提示与设置页文案同样随
应用名）。

## 拼音词表来源

自研轻量实现，未引入 Trime/Fcitx5 等重型引擎（集成复杂度与包体
不划算，简单打字够用）。词表 asset
`modules/feature-ime/src/main/assets/pinyin_dict.txt` 由开源数据生成：

- 词频：jieba 词典（MIT，github.com/fxsjy/jieba），取词频最高的
  约 2.6 万个 2–4 字词；
- 汉字读音：pinyin-data（MIT，github.com/mozillazg/pinyin-data），
  单字按全部读音索引，词按首读音拼接全拼索引。

候选按词频排序，查询为精确全拼优先 + 前缀补全，无分词引擎。
