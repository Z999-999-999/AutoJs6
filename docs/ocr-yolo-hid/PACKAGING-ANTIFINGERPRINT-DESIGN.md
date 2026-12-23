# 打包减少特征（随机化）设计

状态：**路线 A（R8 混淆模板）已实现**（2026-12-23 biao 拍板；
包名/签名/版本号为手动身份字段，不随机）。打包页「减少特征」
开关（默认关，project.json `antifingerprint.obfuscatedTemplate`）
选用混淆模板，见 PACKAGING.md §11。本文其余评估（随机身份、
每次打包随机类名、资源/assets/native 改名）仍为未实现的设计
记录。

目标界定：降低打包出的独立 APK 被静态特征识别为「AutoJs6 打包应用」
的概率（包名、组件类名、资源/资产路径、native 库名、签名证书、
字符串等）。这只是特征面收敛，**不是**反逆向/加固：脚本源码仍在包内、
运行时行为不变，动态分析照样能看出来。不要对使用者承诺「防检测」。

## 1. 现状核查（2026-12-23，分支 feature/ocr-yolo-hid）

### 1.1 现有打包可设置项

打包页/项目编辑页（`ProjectConfigActivity` / `BuildActivity`，
选项模型 `ProjectConfigOptions` / `ProjectConfigFields`）已可设置，
并写入 `project.json`（模型 `ProjectConfig`）：

| 设置项 | project.json | 说明 |
|---|---|---|
| 应用名 | `name` | manifest label 同步改写 |
| 包名 | `packageName` | manifest package + provider authorities 同步改写 |
| 版本 | `versionName` / `versionCode` | |
| 图标 | `icon` | 项目内图标文件 |
| 主脚本/项目类型 | `main` / `projectType` | |
| 功能勾选 | `features`（OCR/YOLO/HID + HID preset） | 见 PACKAGING.md §2/§9 |
| ABI | `abis` | arm64-v8a 等 |
| 依赖库 | `libs` | 打包页列出的可选库 |
| 权限 | `permissions` | 按勾选校验，多权限即失败 |
| 签名方案 | `signatureScheme` | V1/V2/V3 组合，默认 V1+V2 |
| 签名密钥 | keystore 管理页 | 可自建/导入；不选则用内置默认 keystore |
| 语言/排除目录/服务开关 | `locales` / `excludeDirs` / 无障碍·通知监听开关 | |
| 启动配置 | `launchConfig` | 启动页行为等 |

builder（`RemoteApkManifestEditor`，本体同进程与外置插件共用）已能在
打包时改写二进制 manifest：包名、应用名、版本、权限增删、provider
authorities、按裁剪删除组件声明。**改组件类名（android:name）目前
没有现成通道**，但 manifest 编辑器本身是可扩展的落点。

### 1.2 inrt 模板混淆状态：未混淆

- `app/build.gradle.kts` 的 release/debug 两个 buildType 都是
  `isMinifyEnabled = false`（proguardFiles 已声明但不生效），
  `isShrinkResources` 未开启。inrt 模板与本体同此配置。
- 结果：dex 里类名全明文（`org.autojs.autojs.*`、
  `org.autojs.feature.*`），manifest 组件名全明文。主 manifest
  （app/src/main）声明约 15 个 activity、13 个 service、6 个
  receiver、4 个 provider，名字如
  `org.autojs.autojs.inrt.SplashActivity`、
  `org.autojs.autojs.core.accessibility.AccessibilityServiceUsher`、
  输入法/无障碍/HID 组件在各 feature 模块 manifest 里同样明文。
- 无 mapping 文件（没混淆就没有）。资源名（res/ 下文件名、
  resources.arsc 条目名）同样是上游原名。
- native 库名明文：`libautojs_ncnn.so`、`libautojs6_file_ops.so`、
  `libautojs6_image_copy.so`、`libautojs6_pty.so` 等。
- assets 路径明文：`assets/project/`（脚本与 project.json）、
  OCR 模型 `assets/models/ocr/`、本体侧 `assets/runtime-kit/`。
- 签名：不自选 keystore 时用内置 `default_key_store.bks`，
  所有默认打包应用**共用同一张证书**，这是最强的关联特征之一。

### 1.3 为什么上游关混淆（推断，需实现时验证）

脚本引擎大量靠反射与类名约定：Rhino 互操作
（`RuntimeJavaInterop`、`AndroidClassLoader`、`StardustClassAliases`
类名别名表）、插件契约（同签名 + 类名/接口约定）、布局动态膨胀
（`DynamicLayoutInflater` 按类名实例化控件）、Gson 序列化字段、
JNI 注册名。开 R8 全量混淆大概率要维护一份很长的 keep 规则，
且每次上游同步都要回归——这是二期工程，不是开关一开就完。

## 2. 逐项评估

收益 = 特征收敛程度；风险 = 打包后跑不起来/功能悄悄坏的概率。

| # | 项目 | 收益 | 风险 | 工作量 | 说明 |
|---|---|---|---|---|---|
| 1 | 随机包名 | 高 | 低 | 小 | 已有改包名通道；生成合规随机包名（2–4 段小写字母）填入即可。注意：换包名=新应用，覆盖升级/数据保留失效，须提示 |
| 2 | 随机应用名/图标 | 中 | 低 | 小 | 已可手填；随机只是省事。图标随机生成（色块+字母）收益低，建议只提供「未设置时提醒」 |
| 3 | 随机签名证书 | 高 | 低–中 | 小–中 | 每项目/每次打包生成新 keystore（随机 DN、随机密码、存项目目录或本体 keystore 库）。风险：同项目多次打包换证书则无法覆盖安装升级，必须按项目持久化、明确提示 |
| 4 | 版本号随机 | 低 | 低 | 小 | versionCode/Name 随机基线；注意升级判定，默认关 |
| 5 | 组件类名随机（activity/service/receiver/provider/Application） | 高 | **高** | 大 | 见 §3 专节。只改 manifest 不改 dex 必崩；同步改 dex 类名要字节码重写 |
| 6 | 全量 R8 混淆（构建期） | 高 | 高 | 大 | 模板构建期开 minify + keep 规则。类名变短随机，但所有打包应用共用同一套混淆名，仍可被指纹（结构/字符串）。且上游同步回归成本长期存在 |
| 7 | 资源名随机（res 文件名/arsc 条目） | 中 | 中–高 | 大 | 需改 resources.arsc + dex 中 R 类引用 + 布局 XML 引用，打包时工具链（aapt2 链接期改名或 arsc 重写）复杂；`getIdentifier` 按名查找会坏 |
| 8 | assets 目录名随机（project/models 等） | 中 | 中 | 中 | 改注入路径 + 运行时解析路径同步改；脚本相对路径语义（models/ 随包）不能变，只能改内部落点。OCR 模型路径是代码常量，需参数化 |
| 9 | native 库改名 | 中 | 中–高 | 中 | 文件名可改，但 `System.loadLibrary("autojs_ncnn")` 等字符串在 dex 里、JNI 注册名 `Java_org_autojs_...` 在 .so 里；只改文件名必崩，要同步改 dex 字符串（长度变化涉及 dex 重排）或改加载方式（按路径 System.load + 改名副本） |
| 10 | 字符串加密/混淆 | 中 | 高 | 大 | dex 字符串池重写 + 运行时解密注入，侵入性最强，收益与风险不成比，不推荐 |
| 11 | 权限/组件裁剪收敛 | 中 | 低 | 已有 | 功能勾选裁剪已在做（未勾删权限/组件/模型/库），继续保持 |
| 12 | meta-data/uses-feature 清理 | 低 | 低 | 小 | 模板残留的插件 meta-data、DYNAMIC_RECEIVER 权限名等打包时清理/改名（权限名含包名部分已有处理） |

## 3. 组件类名随机化专节（biao 点名项）

### 3.1 原理约束

manifest 里 `android:name` 必须与 dex 中类全名一致，系统按名反射
实例化。**只改 manifest 一处，启动即 ClassNotFound 崩溃**。
随机化必须 manifest + dex 同步改名，且所有按字符串引用类名的地方
一起改：

- dex 内部引用：类定义、方法/字段签名、注解、泛型签名——字节码
  重写工具（如基于 dexlib2 的类名映射重写）可机械完成；
- 字符串常量中的类名：反射 `Class.forName("...")`、组件名硬编码
  （如启动 Splash/Log 页、IME 设置页跳转、无障碍服务声明名、
  HID 配件 receiver 名）、插件契约类名、布局 XML 里的自定义
  View 类名（在二进制 XML 里，不在 dex）；
- JNI：`Java_org_autojs_...` 导出符号在 .so 里，改 Java 侧
  native 方法所属类名必须同步改 .so 符号或改 RegisterNatives
  动态注册（需重编 native）；
- 序列化：Gson 字段名、Parcelable CREATOR、Room 实体类名
  （数据库 schema 校验）、kotlinx/Serializable 描述符；
- 系统声明类组件：IME 服务（系统输入法列表按组件名记录，改名后
  用户需重新启用/设默认）、无障碍服务（同理重新授权）、
  FileProvider authorities（已随包名改）、通知监听、开机 receiver；
- 脚本可见面：脚本用 `importClass`/Java 互操作按类名引用
  `org.autojs.*` 的写法会失效——这是兼容性破坏，必须默认关并明示。

### 3.2 两条实现路线

**路线 A：构建期 R8 混淆模板（推荐先评估）**
CI 构建 inrt 模板时开 `isMinifyEnabled`，维护 keep 规则保住
反射/JNI/插件契约/脚本 API 面。优点：工具链成熟、manifest 自动
同步、顺带缩包。缺点：所有打包应用混淆名相同（仍是指纹，只是
不直观）；keep 规则维护与上游同步回归长期成本；脚本类名引用面
需逐项核对。随机性可通过每次构建换混淆字典/种子获得「每批不同」，
但本体只内置一个模板，做不到「每次打包不同」。

**路线 B：打包时字节码重写（每次打包随机）**
builder 解包模板后，用 dexlib2 类重写器按随机映射表改类名，
同步改 manifest 组件名、二进制布局 XML 类名、字符串常量中的
类名引用，再重打包签名。优点：每次打包类名都不同。缺点：dex
重写是高风险手术（多 dex、方法数、校验和、注解/签名/调试信息），
字符串引用找不全就会运行时崩；打包耗时与内存上升；IME/无障碍
等系统组件改名带来的重新授权问题仍在。工作量大且需完整真机
回归矩阵（启动、脚本、OCR/YOLO/HID/IME、无障碍、悬浮窗、
开机自启、通知监听）。

**折中路线 C：只随机化「门面」组件**
只改少数最显眼组件（如 SplashActivity、LogActivity、Application
子类）的类名——但它们同样在 dex 里，仍需 dex 重写，只是映射表小、
引用面可控（启动入口、log 页跳转）。收益打折（其余组件仍明文），
风险中等。可作为 B 的试点。

### 3.3 结论

组件类名随机**不建议一期做**。先做低风险高收益项（包名/证书），
二期评估路线 A（R8 混淆模板，顺带缩包），路线 B/C 视 biao
对「每次打包不同」的实际需求再定。

## 4. 推荐设置项（打包页形态）

打包页新增折叠区「减少特征（随机化）」，与「功能勾选」同级；
配置写入 `project.json` 的 `antifingerprint` 对象（手写同样生效，
旧 builder 忽略未知字段不破坏）：

```json
"antifingerprint": {
  "randomPackageName": false,
  "randomSigningKey": false,
  "randomVersion": false,
  "renameComponents": "off"
}
```

| 开关 | 默认 | 行为 |
|---|---|---|
| 随机包名 | 关 | 每次打包生成新包名并回写 project.json（回写后下次沿用，不再随机，除非再点「重新随机」）；打包前明示新包名 |
| 随机签名证书 | 关 | 首次打包为项目生成专属 keystore 存项目目录（或本体 keystore 库并回写引用），后续沿用；明示「换证书无法覆盖升级旧包」 |
| 随机版本号 | 关 | versionCode 随机基线递增、versionName 随机三段；仅展示用 |
| 组件类名随机 | 关（预留） | off / facade（门面）/ full（全量），二期实现；开启时强提示脚本类名引用、IME/无障碍需重新授权 |
| 资源/assets/native 改名 | 不做开关 | 评估后收益风险比差，见 §2，不进一期 |

默认值全关的理由：随机化改变应用身份（包名/证书），默认开启会让
「打包→安装→覆盖升级」的常规流程悄悄断裂；由使用者按分发场景
显式开启。另提供「一键随机身份」按钮：同时生成包名+证书+版本号
并回写，适合一次性分发。

## 5. 分期

- **一期（低风险）**：随机包名、随机签名证书（按项目持久化）、
  随机版本号、一键随机身份、meta-data/残留权限名清理。
  全部复用现有改名/签名通道，工作量小。
- **二期（中风险）**：评估并试点 R8 混淆 inrt 模板（路线 A）：
  keep 规则清单、脚本 API 面核对、8 模板矩阵 + 真机回归、
  包体变化实测。或门面组件改名试点（路线 C），二选一先行。
- **三期（高风险，按需）**：打包时全量类名随机（路线 B）、
  assets 落点随机、native 库改名。每一项单独开关、单独验收，
  不打包上线。

## 6. 验收方式

每期都按同一套验收，不以「打包成功」为通过：

1. 静态核对：产出 APK 的 manifest 包名/组件名、证书指纹、
   assets/lib 清单与设置一致；两次打包（随机开）身份互不相同，
   同项目复打（持久化项）身份一致可覆盖安装。
2. 真机矩阵：都不勾/只勾单项/全勾各打包安装启动；脚本冒烟
   （toast/log）、OCR/YOLO 检出、HID 连接、IME 输入与脚本模式、
   无障碍开启、悬浮窗、开机自启（勾选时）逐项过。
3. 回归：随机全关时产出与现状一致（包名/证书/组件名不变），
   旧 project.json（无 antifingerprint 字段）打包行为不变。
4. CI：新增单测覆盖随机生成合规性（包名格式、证书生成与复用、
   配置解析容错），8 模板矩阵保持绿。

## 7. 等 biao 拍板

1. 一期三件套（随机包名+随机证书+随机版本号，一键随机身份）
   是否开工？
2. 组件类名随机走哪条：二期 R8 混淆模板（每批相同、顺带缩包）
   还是打包时每次随机（工作量大、风险高）？或先只做门面组件？
3. 随机证书存项目目录（随项目走、换机可用）还是本体 keystore 库
   （集中管理）？
