# OCR / YOLO / HID 完成度与真机调试清单

> 更新：2026-12-22。口径：**代码/文档已写 ≠ 已验证**。未标注「已验证」的
> 一律按未验证处理；真机项在拿到手机与 Ubuntu 主控后逐项勾选并回填结果
> （设备型号、Android 版本、数据、结论）。
> 相关：[ARCHITECTURE.md](ARCHITECTURE.md) · [SCRIPT-API-SPEC.md](SCRIPT-API-SPEC.md) ·
> [IMPLEMENTATION-PLAN.md](IMPLEMENTATION-PLAN.md) · [PACKAGING.md](PACKAGING.md) ·
> [PHASE0-CHECKLIST.md](PHASE0-CHECKLIST.md)

## 0. 2026-12-22 更新（取代下文旧口径）

- HID `network`（WS 远程）与 `usb`（USB 直连）均已真机真注入验证：
  WS click/swipe 落点生效；USB init/上下滑/点击全通，自动校准后
  五点落点偏差 <1 像素。`ble` 仍未真机配对（等 biao 在场）。
- 主控后台单进程（面板+USB+WS）已部署局域网 8770，多设备独立
  会话；三通道状态/连接时长/心跳/断线可见。开机自启 unit 模板
  已入仓（`hid-host/hid-host.service`），服务器部署待执行。
- 双模式输入法已内置并真机验证（正常简单拼音 / 脚本模式
  `ime.inputText` 直输不弹窗）；调试服务已源码同进程内置
  （端口 8347 真机验证）；终端仍为外部插件（未内置，未装时
  抽屉入口引导到插件中心）。
- 打包：8 模板矩阵 CI 8/8 全绿、包体已回填 PACKAGING.md §7；
  本体内置全功能模板，打包独立 APK 不再报模板不可用。
- 插件中心下载已切到 Z999-999-999 的 62 个 fork（索引/矩阵从
  fork 获取，索引内下载/图标/说明地址在解析时重写到 fork；
  官方索引 303 个最新版资产与 fork Release 逐一核对齐全）。
- WS token 持久化 bug 已修（状态加载顺序导致重启换 token、
  旧 token 401），含回归单测。
- YOLO 仍为 FP32 权重 CPU 约 2.85s/帧；提速选项（Vulkan、
  线程数、FP16/INT8 权重、减小输入尺寸）待真机对比后拍板。

## 1. 完成度总览

图例：✅ 已完成并验证 · 🟡 已写未验证 · ⬜ 未开始

| 领域 | 项 | 状态 | 备注 |
|---|---|---|---|
| 决策 | 单机版、AutoJs6 二开、单 APK 内置、可勾选 | ✅ | 已定版，不做双包 |
| 决策 | OCR PP-OCRv6 small + NCNN、arm64 | ✅ | 真机定版：BGR、FP16 默认关（`useFp16` 可开）、后端默认 cpu、Vulkan opt-in 待真机验证 |
| 决策 | YOLO 首版复用现有 YOLOv8s NCNN 权重（param+bin），YOLO11 预留、YOLO26 后续 | ✅ | 权重精度（FP16/FP32）未确认 |
| 决策 | HID 形态：BLE + Ubuntu 主机 USB 直连（OTG/AOA 模拟键鼠）+ WebSocket 远程，三档实际实现 | ✅ | WS/USB/蓝牙共用同一 `hidEvent` 接口、只改 `transport` 变量；2026-12-21 晚 biao 新增蓝牙实现，默认 transports 含 ble |
| 仓库 | fork 同步上游 6.8.1、`feature/ocr-yolo-hid` 分支、首批文档/schema/示例/类型声明 | ✅ | 已提交 |
| 文档 | 架构蓝图、脚本 API 规范、实施计划、Phase 0 清单、YOLO 核查/草案 | 🟡 | 随实现同步修订 |
| 文档 | 打包说明 PACKAGING.md（8 模板/权限/模型/包体估算） | 🟡 | 包体为估算，待实测回填 |
| 配置 | `schemas/project-features.schema.json` | 🟡 | 解析器单测已覆盖字段/枚举/回退（`ProjectFeaturesTest`，CI 门禁） |
| 代码 | `modules/feature-api`：FeatureRegistry / FEATURE_NOT_INCLUDED 桩 | ✅ | CI 构建与单测已覆盖（见各轮 CI 记录） |
| 代码 | `ProjectFeatures.kt`：project.json features 解析、模板 id、权限导出、合并预勾选 | 🟡 | 纯 JVM 逻辑，单测已补并接入 CI（`:modules:feature-api:testDebugUnitTest`） |
| 代码 | `FeatureScanner.kt`：脚本扫描预勾选（忽略注释/字符串、transport 推断） | 🟡 | 纯 JVM 逻辑，单测已补并接入 CI（`FeatureScannerTest`） |
| 代码 | `modules/feature-yolo`：YoloConfig / YoloDecoder（解码+NMS） | ✅ | 真机抖音 6 类检出已验证（§4）；golden 图片对照未做 |
| 代码 | `modules/feature-hid`：HidTransport 抽象与类型 | 🟡 | ble/usb/network 三实现见下行 |
| 代码 | `feature-ncnn` 共用运行时封装 | ✅ | NCNN 真链接（`libautojs_ncnn.so` 11.3MB）+ `NcnnNativeExecutor` 单线程收敛，真机已跑 |
| 代码 | `feature-ocr` PP-OCRv6 NCNN 实现 | ✅ | det/rec/keys + 模型打包进 assets，真机识别完美（conf 多为 0.99+） |
| 代码 | YOLO NCNN JNI 推理接入 | ✅ | 现有 YOLOv8s 权重真机检出 5/6 类（约 2.85s/帧，CPU FP32） |
| 代码 | HID 安卓端 transport 实现（ble/GATT、usb/AOA、network/WS） | 🟡 | 三档代码与单测已写；WS 已真机 dry-run 通，usb AOA 激活与 ble 配对未真机验证（等 biao 在场） |
| 代码 | Ubuntu 主控程序（AOA 模拟键鼠 + WS/USB 直连服务端） | 🟡 | WS 与 USB(NDJSON) 共用同一执行器/协议 + 主控后台最小版（扫描/状态分类/激活/重置/测试注入/日志，无鉴权），单测见 hid-host/tests；真机落点待测 |
| 代码 | 脚本 API 桥接（ocr/yolov8Api/hidEvent/features 注册） | 🟡 | 本体真机已用（OCR/YOLO/HID-WS）；inrt 打包内同代码路径待模板实测 |
| 打包 | inrt 8 模板 flavor/条件依赖裁剪 | 🟡 | `-Pfeature.*` 条件依赖已落地；CI 门禁校验 none 模板无 NCNN 库、全勾模板含 `libautojs_ncnn.so`，其余 6 组合待矩阵构建 |
| 打包 | 打包 UI 勾选 + 扫描预勾选 + 模型内嵌/外置 | 🟡 | 打包页已接预检（`FeaturePackagingPrecheck`：project.json 勾选 vs 脚本扫描，缺勾选/配置问题打包前提示、弹窗内 OCR/YOLO/HID 勾选控件预勾合并建议可手动调整、「应用勾选并继续」手术式写回 project.json、单测入 CI）；模型注入待接 |
| 打包 | Manifest 权限按勾选裁剪与校验 | 🟡 | `-Pfeature.hid.transports` 驱动 manifest 片段注入/蓝牙权限 remove + 运行时 `HID_TRANSPORT_NOT_INCLUDED` 门禁与 `features.hidTransports()`；待 CI 与真机模板实测（§2.5） |
| 测试 | 单元测试（解析/扫描/解码） | 🟡 | 解析/扫描单测已补并接入 CI；解码单测（feature-ocr）同轮接入 CI |
| 测试 | 真机调试（§2 清单） | 🟡 | OCR/YOLO/HID-WS dry-run 已真机验证；HID-USB 真机 AOA 激活待 biao 在场（手机/服务器不在身边，防丢 ADB） |

## 2. 真机调试清单

每项记录：设备/系统版本、构建（模板 id + commit）、步骤、实测数据、结论。
失败项开 issue 并链接回本表，不口头「应该可以」。

### 2.1 AOA / USB HID 支持

- [ ] 手机型号与 Android 版本登记；USB OTG 供电/充电共存方式确认
- [ ] Ubuntu 主机识别手机（AOA 模式切换成功），主控程序可下发键鼠事件
- [ ] 键盘：普通键、修饰键组合、Home/Back/Recents 等系统键行为
- [ ] 鼠标/触控：点击、双击、长按、滑动、多点触摸（Digitizer 绝对坐标）
- [ ] 坐标映射：屏幕分辨率/旋转/刘海下归一化坐标换算正确
- [ ] 插拔恢复：拔线重插、锁屏唤醒、主控重启后自动恢复连接
- [ ] 异常释放：脚本停止/主控崩溃时所有触点与按键释放（stopAll）

### 2.2 ADB 共存

- [ ] AOA 占用 USB 时 ADB（USB 调试）是否可用；不可用时的替代
      （无线 ADB / 分时切换）流程定版并写文档
- [ ] 开发者调试流程：装包、看日志、传模型文件在 AOA 连接下可完成
- [ ] USB 授权弹窗行为：首次/每次、记住授权、不同 ROM 差异

### 2.3 NCNN 精度与耗时（OCR / YOLO）

- [x] YOLO：现有 YOLOv8s 权重实为 6 类 `aixin/pinglun/2/3/4/share`
      （点赞/评论/收藏/转发/关注/分享），抖音视频页检出 5 个
      （0.918–0.957，letterbox+RGB 默认最佳，约 2.85s/帧）；
      golden 图片对照与权重精度确认未做
- [x] OCR：PP-OCRv6 small（BGR、FP16 默认关）抖音界面识别完美，
      conf 多为 0.99+；与官方 ONNX 逐项对照未做
- [ ] 耗时：OCR det/rec、YOLO 单帧，CPU（线程数 1/2/4、绑核 ALL/BIG/LITTLE）
      与 Vulkan 分别测，定 Auto 策略阈值；记录冷启动（模型加载）耗时
- [ ] 内存与发热：连续推理 10 分钟内存占用、降频情况
- [ ] 截图链路：无障碍截图/MediaProjection 帧到推理输入的转换耗时

### 2.4 Digitizer 落点精度

- [ ] 九宫格落点测试：目标点 vs 实际落点误差（像素），含屏幕四角/边缘
- [ ] 滑动轨迹跟随：快速滑动、折线轨迹的采样与插值平滑度
- [ ] 多点触摸：双指缩放/旋转场景下 pointer id 稳定性
- [ ] 与无障碍点击对照：同一脚本两种输入后端的落点/时序差异
- [ ] 若走相对鼠标模式：校准流程与漂移量（Digitizer 绝对坐标为优先方案）

### 2.5 打包实测（8 模板）

- [ ] 8 种组合模板均可构建、安装、启动；`templateId` 与勾选一致
- [ ] 都不勾：三接口抛 `FEATURE_NOT_INCLUDED`，无蓝牙权限，包体最小
- [ ] 只勾 YOLO：含模型（内嵌）离线检出；无 OCR 模型、无蓝牙权限
- [ ] 只勾 HID+usb：无蓝牙权限；勾 ble 时蓝牙权限出现、配对注入待真机
- [ ] 全勾：OCR/YOLO/HID 示例离线运行
- [ ] 模型外置模式：缺失/损坏模型时错误提示明确，不崩溃
- [ ] 实测包体回填 PACKAGING.md §7，替换估算并设 CI 增量门禁
- [ ] 预勾选：示例脚本扫描结果与人工勾选一致（ocr/yolo/hid 各一）

### 2.6 模型校验

- [ ] param/bin 配对校验：错配、截断、空文件均被拦截并报错
- [ ] 输入尺寸与脚本 `inputSize=640`、类别数与 `labels` 长度一致性校验
- [ ] OCR det/rec/keys 同档位成组校验，混搭档位被拦截
- [ ] 内嵌模型哈希清单：打包写入、运行时校验、篡改可检出
- [ ] 外置模型路径（`/sdcard/model.ncnn.param` 等）权限与 scoped storage 兼容

### 2.7 WebSocket 远程

- [x] 同局域网 dry-run 联调：`transport=network` 连接主控，
      click/swipe/home 指令到达并生成 HID 报告（未真注入）
- [ ] 手机与主控不同局域网下 WS 连接、断线重连、心跳与超时
- [ ] 指令时延与抖动对点击/滑动的影响；轨迹下发（整段轨迹 vs 逐点）
- [ ] 鉴权：当前测试阶段按 biao 决策不做鉴权/TLS，后续搬 SaaS
      云控后台时再统一加（主控后台同口径）

## 3. 下一步顺序（已定）

1. ~~代码先行：YOLO → OCR → HID~~ 已完成：YOLO 6 类 + OCR 真机双通，
   HID-WS dry-run 联调通，HID-USB 代码+单测完成。
2. 打包链路收尾：模型注入待接（预检 + 勾选控件已落地）；
   8 模板矩阵构建与包体实测回填。
3. 真机 AOA 激活与落点验证：等 biao 在场或明确指令后按 §2.1/§2.4
   逐项实测（远程激活可能丢 ADB 且无人恢复，禁止无人值守激活）。

## 4. 真机记录（2026-12-21）

- NCNN 真链接已确认（`f87bb12`，`libautojs_ncnn.so` 11.3MB 无 stub）。
  HONOR RMO-AN00 首跑：YOLO init 274ms、detect 约 2.4s/帧（CPU，
  FP32 权重 640 输入）；OCR init 报 `OCR_MODEL_NOT_INCLUDED`
  （PP-OCRv6 small 未进 `assets/models/ocr/small/`；构建时自动下载
  打包已随后落地，见下）。
- **二次 init 卡死**：同进程第二次运行脚本时 `initYoloModel`
  CPU ~100% 不返回。修复：所有 native 调用收敛到进程级常驻单线程
  执行器 `NcnnNativeExecutor`（脚本线程每轮销毁、OpenMP 线程池绑
  首次进入的线程，跨线程重入可自旋；`set_cpu_powersave` 亦为进程
  全局非线程安全），加超时毒化防重入（超时后后续 NCNN 调用快速
  失败并提示重启 App，不再堆积自旋线程），`set_cpu_powersave`
  只在模式变化时调用，native load 分阶段日志（load_param /
  load_model / loaded + 耗时）便于 logcat 定位。待真机复测：
  同进程连续 init/release 两次 + 脚本连跑两次 + 抖音 4 类检出。
- **OCR 模型打包**：`app/build.gradle.kts` 的 `PackageOcrModelsTask`
  按勾选注入 assets（本体 app 恒含、inrt 仅 `-Pfeature.ocr=true`）：
  PP-OCRv6 small 无官方 NCNN 版，采用社区转换版
  `qefro/pp-OCRv5-6-ncnn`（apache-2.0，钉 revision
  `aa770c1e01b22010522bfaebe3f9bc4d239984fc`），构建时下载到 Gradle
  user home、逐文件 SHA256 校验（二进制不入仓），确定性适配引擎
  约定（blob `input/output`→`in0/out0`、rec 去末层 Softmax 变
  logits、keys 去首行 blank 与末行空格类）后写入
  `assets/models/ocr/small/{det,rec}.ncnn.{param,bin}` + `keys.txt`
  + `model.json`（来源/revision/原始与打包后 SHA256/许可证）。
  `-Pautojs.ocr.fetch=false` 可关下载（离线且无缓存时明确报错，
  不静默缺模型）。待 CI 验 artifact 内五文件、真机复测 OCR init +
  识别（通道顺序 RGB/BGR、det 阈值、FP16 NaN 仍待真机确认）。
- **二次 init 修复 CI 已绿**：`9facb83` Android CI run 50771294232
  build + Packaged app source gates 成功（coverage 失败仍为 fork 缺
  上游文档仓库，忽略）。可真机复测二次 init + 抖音 4 类检出。
- **二次 init 复测通过、抖音 dets=0**（2026-12-21 18:23-18:28，
  `9facb83` 包）：re-init 45-50ms、脚本连跑两次无卡死；但已确认截到
  抖音视频界面（点赞/评论/收藏/关注图标都在）时 4 类检出为 0，
  conf 降到 0.01 仍为 0、detect 约 2.6s/帧，不是阈值问题。
  代码核查：letterbox（灰 114、RGB/255、CHW）、输入/输出 blob
  `in0/out0`、输出方向归一（`[4+nc,anchors]` 与转置两种）、
  cxcywh 解码、native 拷贝按 cstep 均无表面错误。嫌疑排序：
  ① 模型按闭源插件的拉伸整屏（640×640 直接 resize）训练/导出，
  竖屏 letterbox 后图标缩小且位置偏移；② 通道序 BGR；
  ③ 导出剥离 sigmoid（分数为 logits）；④ 输出布局误读。
  诊断补丁：每次 detect 记录 raw output 统计（shape、输入平面
  范围、逐通道 min/max/mean、top-5 原始分数与框、NaN/Inf 计数）
  到 logcat `AutoJsYolo` 并经脚本 `getLastRawStats()` 暴露；
  config 新增 `preprocess=letterbox|stretch`、
  `channelOrder=rgb|bgr`（默认不变）；类分数明显越出 0..1 时
  自动 sigmoid。复测矩阵：默认 → stretch → bgr → stretch+bgr，
  每档 log `getLastRawStats()`，一轮定因。OCR 打包 `8ae59d3`
  CI 结果确认后与 YOLO 一起复测。

- **YOLO 诊断补丁 CI 已绿**：`b8dd4b3` Android CI run 50793776848
  build + Packaged app source gates 成功（2026-12-21 20:10 CST；
  coverage 失败仍为 fork 缺上游文档仓库，忽略）。可真机复测抖音
  4 类检出（四档预处理矩阵 + `getLastRawStats()`）。
- **OCR 真机乱码修复**（2026-12-21 20:13，`8ae59d3` 包：init 成功、
  出多行，单字如「是/我/十」正确、长行大面积乱码）：字典/CTC
  对齐核查无误（keys 首行 blank + 字典 + 末行空格类 = 18710 类，
  与官方 blank+18708 字典+space 一致，适配后 +2 校验成立）。
  与官方 inference.yml / 参考 NCNN 管线（Avafly/PaddleOCR-ncnn-CPP
  + qefro config）逐项对照后修正：① 通道序 RGB→**BGR**（官方
  `img_mode: BGR`，det/rec 均然）；② **FP16 默认关**（新增
  `useFp16` 配置，默认 false；参考管线 fp16=false 且文档警告
  部分设备 FP16 出 NaN；后端默认 auto→**cpu**，Vulkan 改 opt-in
  待真机验证）；③ det 默认值对齐参考配置：`maxSideLen`
  640→768、`detThreshold` 0.3→0.2、`boxThreshold` 0.6→0.45、
  `unclipRatio` 1.5→1.4，且 unclip 距离改按**框面积**（原按连通域
  前景像素数，长细行填充率低导致扩框不足、裁掉笔画）；④
  `recMaxWidth` 640→1600，长行不再横向挤压（参考管线不封顶）。
  另加 logcat `AutoJsOcr` 每框诊断（crop/rec 尺寸、shape、keys
  数、置信度、token 数、文本）与 assets 模型 manifest 变化时
  重新解包（防升级后旧 keys/模型残留）。待 CI 绿后与 YOLO
  诊断矩阵一起真机复测 OCR。

- **YOLO 诊断方法真机未找到**（2026-12-21 20:29，`b8dd4b3` 包）：
  init/detect 正常（约 2.6s/帧、dets=0），但脚本
  `yolov8s.getLastRawStats()` 抛 TypeError 找不到函数，四档矩阵
  未跑。源码核查：该方法自 `b8dd4b3` 已在 `YoloScriptInstance`
  上、release `isMinifyEnabled=false`，同轮旧反射方法
  （init/detect/getErrorMsg）可用——最像真机装的是旧包/错
  artifact。修复：`yolov8Api` 全局新增 KSP 绑定的
  `getLastRawStats()`（委托最近创建的实例）作为第二条可达
  路线，实例类/方法加 `@Keep`，反射单测守两条路线，示例脚本
  先 log 两个 `typeof` 再取值。复测时须同时核对 APK
  版本/提交与两个 typeof；OCR 乱码修复 `1bad548` 与本修复
  一起 CI 绿后真机复测（抖音 4 类矩阵 + OCR）。

- **YOLO+OCR 真机双通**（2026-12-21 21:13–21:25，`cc09793` 包，
  HONOR RMO-AN00）：OCR 乱码已修复，抖音界面识别完美（多为
  conf 0.99+，recognize 约 1.7s）。YOLO dets=0 定因为标签类数
  不符：rawStats shape=[8400,10,1] 即 4 坐标 + **6 类**，模型
  实际为 6 类 `aixin/pinglun/2/3/4/share`（点赞/评论/收藏/
  转发/关注/分享），此前 4 类标签导致方向判定失败。改 6 类
  标签后抖音视频页 dets=5（评论 0.957、点赞 0.954、收藏
  0.952、转发 0.924、关注 0.918，坐标与右侧图标列吻合；
  share 本帧未检出），letterbox+RGB（默认）最佳，detect 约
  2.85s/帧（CPU，FP32 权重）。脚本传 labels 必须与模型类数
  一致；后续推进勾选打包收尾与文档，HID 真机落点待测。

- **HID USB 直连 transport 代码完成（未真机激活）**（2026-12-21 晚）：
  按 biao 决策只做 USB 直连 + WS 远程、不做蓝牙。安卓端新增
  `UsbHidTransport`（NDJSON 分帧、与 WS 相同的 HidJson 命令/id/ACK、
  hello 强要求、断线失败 pending）+ `UsbAccessoryChannelOpener`
  （按 manufacturer=`hid-host`/model=`aoa-hid` 找 accessory、权限
  弹窗等待；只开已有 accessory 流，绝不主动切 accessory 模式）；
  主机端新增 `usb_channel.py` + `cli.py serve-usb`（bulk 端点收
  NDJSON、与 WS 共用同一 `CommandExecutor`、EOF 自动 stopAll，
  `--dry-run` 走 stdin/stdout 已冒烟）；bridge 的 `*ByUsb` 别名
  路由到 usb transport；usb manifest 片段去掉误导的 usb.host
  feature（手机在 accessory 模式不是 USB host）。主机单测
  42/42（含主控后台 `backend.py`/`serve-backend`：扫描/状态分类
  （普通/配件/HID/adb，WS 为独立进程如实标注）/激活确认门禁/
  重置/测试注入/`/api/logs` 环形日志 + HTTP API 回环，biao 2026-12-21 决定暂不做
  鉴权、后续可能搬 SaaS 云控），安卓单测随 CI。**真机 AOA 激活未做**：手机/服务器不在
  biao 身边，切 accessory 可能丢 ADB，须 biao 在场或明确指令后
  按 §2.1 清单实测（授权弹窗、hello、落点、拔线恢复、ADB 共存）。

- **打包勾选控件 + 蓝牙 HID transport 代码完成（未真机配对）**
  （2026-12-21 23:22 biao 新增）：打包页预检对话框 OCR/YOLO/HID
  勾选控件已推送（deee971，CI 确认中）。蓝牙选 GATT 客户端路线
  （手机作 BLE HID 外设无法注入自身）：安卓端 `BleHidTransport`
  （NUS 服务 6e400001…、NDJSON 按 MTU 分片、与 usb/network 同一
  HidJson 协议/hello/ACK）+ `BleGattChannelOpener`（按名/MAC 扫描、
  权限与配对错误码 HID_BLE_*）；主控端 `ble_channel.py` +
  `cli.py serve-ble`（可选 bless/BlueZ，--dry-run 无硬件冒烟通），
  主控单测 48/48 本地。默认 transports 改为 ble+usb+network
  （ProjectFeatures/parser/scanner/文档同步）。**真机蓝牙配对/注入
  未做**，与 AOA 激活同等 biao 在场后实测。
