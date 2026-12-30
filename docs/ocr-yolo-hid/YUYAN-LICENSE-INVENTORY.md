# 语燕词库与许可来源清单

> 内部清单，供 biao / 发布方决定，**不构成法律意见**，不下法律结论。
> 核实口径：以语燕仓库（分支 `feat/slim-apk`，含保存分支 `feat/self-built-librime-ime` 内容）内的 LICENSE / NOTICE / README / native/README 原文为准；2026-12-30 账号一验收合入，存疑标注保留、未定性。构建时下载的依赖，仓库内无许可证原文的，标注其通行许可证并注明需以对应版本原文复核。查不到出处的标注「存疑」。
> 标注：【可再分发】= 按现有声明可随产品分发；【需声明】= 可分发但须保留/附带版权与许可证声明；【存疑待 biao 定】= 出处或授权范围未明，需 biao 决定核查路径或路线。

---

## 一、总览表

| # | 组件 | 出处 | 许可证 | 标注 |
|---|---|---|---|---|
| 1 | 语燕上层代码（imesdk / app 壳） | gurecn/YuyanIme-android（Fork：Z999-999-999/YuyanIme-android） | BSD-3-Clause（仓库 LICENSE 原文，Copyright (c) 2026, 王莹） | 【需声明】 |
| 2 | 随仓词库 .bin（pinyin / t9 / 双拼 prism / english） | 语燕仓库 `imesdk/src/main/assets/rime/build/*.bin`，原始词库来源仓库未声明 | 仓库未单独声明；README 双授权仅排除闭源 .so，未排除词库 | 【存疑待 biao 定】 |
| 3 | schema YAML（pinyin/t9/双拼/english/default） | 随仓 `assets/rime/build/*.yaml`；自编译适配中我方自写/改写部分 | 随仓部分同 #2 口径；自写部分为自有 | 【存疑待 biao 定】（随仓部分） |
| 4 | OpenCC 数据（STCharacters/STPhrases/s2t/emoji/others） | 随仓 `assets/rime/opencc/`，文件内无出处声明 | 未声明（OpenCC 本体 Apache-2.0，数据文件需单独确认） | 【存疑待 biao 定】 |
| 5 | librime 1.11.2 | github.com/rime/librime，构建脚本 clone 指定 tag | BSD-3-Clause（语燕 NOTICE 附全文，Copyright (c) 2014, RIME Developers） | 【需声明】 |
| 6 | librime 一字段 patch | 自有改动 `native/patches/librime-1.11.2-yuyan-table-metadata.patch` | 对 BSD-3 代码的修改，随 librime 声明 | 【需声明】 |
| 7 | 自写 JNI 胶水层 | 自有 `native/jni/yuyanime_jni.cc`、`yuyan_features.h` | 自有代码（未使用 Trime GPL-3.0 代码，native/README 明示） | 【可再分发】 |
| 8 | Boost 1.85.0（regex/filesystem/system/atomic，静态链接） | archives.boost.io 官方发布包，脚本校验 SHA-256 | Boost Software License 1.0（通行口径，仓库内无原文，发布前复核） | 【需声明】 |
| 9 | glog / yaml-cpp / leveldb / marisa-trie / OpenCC（librime deps 子模块，静态链接） | librime 仓库 `deps/` 子模块，随构建脚本 clone | 宽松许可证（native/README 口径：BSD/MIT/Boost 等）；逐个版本原文仓库内未附 | 【需声明】（逐项复核） |
| 10 | org.tukaani:xz 1.10（词库 XZ 压缩/解压） | Maven 依赖，`gradle/libs.versions.toml` | Public Domain（版本目录注释与 native 侧记录一致） | 【可再分发】 |
| 11 | AndroidX / Material / Kotlin 等上层依赖 | Maven 依赖，见 `imesdk/build.gradle` 与版本目录 | 通行 Apache-2.0（Splitties 需单独复核）；仓库内无原文 | 【需声明】（逐项复核） |
| 12 | 主题/资源（drawable 图标、layout、values、主题配色） | 语燕仓库 `imesdk/src/main/res/`，无单独出处声明 | 随仓库 BSD-3-Clause 口径；图标若源自第三方图库则未声明 | 【需声明】，图标出处【存疑待 biao 定】 |
| 13 | 官方预编译 so（libyuyanime.so / libyuyanwriting.so 闭源版） | 语燕官方分发，**本方案已移除、包内不包含** | 不适用 BSD，商业授权（README/NOTICE 明示） | 不包含，无需处理 |
| 14 | 手写/笔画模型与代码 | 语燕仓库，**已移除**（28 个文件删除+构建排除） | 随仓库口径 | 不包含（远程分支树残留见 §四） |
| 15 | 剪枝工具 prune_pinyin_dict | 自有 `native/tools/prune_pinyin_dict.cc` | 自有代码（链接 librime 构建 host 工具，不随包分发） | 【可再分发】 |

---

## 二、逐项说明

### 1. 语燕上层代码 【需声明】

- 出处：gurecn/YuyanIme-android，本地 Fork Z999-999-999/YuyanIme-android，基线 master `58da776`。
- 许可证：BSD-3-Clause。仓库 LICENSE 原文版权行 `Copyright (c) 2026, 王莹`；README「许可证与授权声明」明示：源码永久免费开源（含商用，无需公开你的项目源码），分发时需保留版权声明与免责声明。
- 再分发条件：保留版权声明、条件列表与免责声明；二进制分发须在文档/随附材料中 reproduced 上述声明；不得用版权方/贡献者名义背书。
- 需保留声明文件：`LICENSE` 全文（或等效的第三方声明页条目，含版权行）。
- 我方改动（功能修复、硬编码包名属性化、手写/笔画移除、词库 XZ 打包等）在同一仓库分支上，声明义务不变。

### 2. 随仓词库 .bin 【存疑待 biao 定】（最高优先级）

- 出处：语燕仓库 `imesdk/src/main/assets/rime/build/`，包括 `pinyin.table.bin`（剪枝前 68,623,824 字节）、`pinyin.prism.bin`、`t9_pinyin.prism.bin`、7 个 `double_pinyin_*.prism.bin`、`english.table.bin`、`english.prism.bin`。均为编译产物，仓库内无 schema/dict 源码、无词库来源说明。
- 已核实事实：
  - README 双授权的限制**仅针对闭源预编译 .so**，明文写「上述限制仅针对我们分发的闭源 `.so`」；NOTICE 只声明 librime 与 .so 不适用 BSD 两项，未对词库 .bin 做单独保留或排除。
  - README「鸣谢」列有雾凇拼音（iDvel/rime-ice）与白霜拼音（gaboolic/rime-frost），两者均为 GPL-3.0；但仓库未声明 .bin 是否源于这两个项目、作者自建或混合。
- 存疑点：若 .bin 实质源于 GPL-3.0 词库，上游作者无权以 BSD 重新授权，随闭源/商用产品分发存在 copyleft（对应源码开放）义务问题；若源于作者自有词库，则仓库 BSD 声明覆盖它，保留版权声明即可分发。英文词库、双拼/九键 prism 是否与 pinyin 词库同一来源、同一授权，同样未明。
- 我方对词库的修改：XZ 构建时压缩打包（首次安装解压，内容不变）与词频剪枝（见 §三）。修改行为是否在授权范围内、修改后是否需同许可证开源，随上述存疑一并待定。
- 备选路线（既有核查记录，供 biao 定）：① 向作者 gurecn@163.com 邮件确认词库来源与授权范围（草稿已备，未发送）；② 换 CC-BY-4.0 的万象拼音词库重新 deploy（需署名+注明修改，代价是重新生成 prism/table、剪枝与真机复测，九键需单独适配评估）；③ 不建议不问直接发布。
- 需保留声明文件：待定性后决定（BSD 口径则保留语燕 LICENSE；CC-BY 口径则署名+修改注明；GPL 口径则涉及源码开放义务）。

### 3. schema YAML 【存疑待 biao 定】（随仓部分）

- 出处：随仓 `assets/rime/build/*.schema.yaml`、`default.yaml` 及 `assets/rime/installation.yaml`、`user.yaml`；自编译适配过程中我方自写/改写的 schema 部分为自有。
- 随仓 YAML 与词库同源同批分发，授权口径与 #2 一并待定；自写部分无第三方权利问题。

### 4. OpenCC 数据 【存疑待 biao 定】

- 出处：随仓 `assets/rime/opencc/`：`STCharacters.txt`、`STPhrases.txt`（简繁转换表）、`s2t.json`、`emoji.json`、`emoji.txt`、`others.txt`。文件内无出处/许可证声明。
- OpenCC 本体（代码）为 Apache-2.0（见 #9，静态链接进自编译 so）；但这批数据文件是否即 OpenCC 官方数据、是否经语燕作者改动，仓库未声明，数据授权需单独确认。emoji 对照表来源同样未明。
- 需保留声明文件：待确认后决定；若确认为 OpenCC 官方数据，按 Apache-2.0 附声明。

### 5. librime 1.11.2 【需声明】

- 出处：github.com/rime/librime，`native/scripts/build-native.sh` 以 `--branch 1.11.2 --recurse-submodules` clone，静态链接进自编译 `libyuyanime.so`（产物同名替代官方 so，Kotlin 接口不变）。
- 许可证：BSD-3-Clause。语燕仓库 NOTICE 附有全文，版权行 `Copyright (c) 2014, RIME Developers`。
- 再分发条件：同 BSD-3 三条件（保留声明、二进制附声明、不得背书）。
- 需保留声明文件：NOTICE 中 librime 段全文（或等效第三方声明条目）。

### 6. librime 一字段 patch 【需声明】

- 内容：`native/patches/librime-1.11.2-yuyan-table-metadata.patch`，给 `table::Metadata` 增加一个 int32 字段，匹配语燕随包 `.table.bin` 格式；构建脚本以等效方式应用。这是 librime 的唯一改动。
- 性质：对 BSD-3 代码的修改，随 librime 声明一并保留即可；patch 文件本身随仓库分发，无额外限制。

### 7. 自写 JNI 胶水层 【可再分发】

- 出处：自有实现 `native/jni/yuyanime_jni.cc` + `yuyan_features.h`，实现 26 个 external fun（核心输入、九键拼音选择、联想、常用语含双拼注入、算式、删用户词、无痕模式）。
- native/README 明示：未使用 Trime（GPL-3.0）代码，仅接口与官方 so 对齐。无第三方权利负担，随自有代码口径分发。

### 8. Boost 1.85.0 【需声明】

- 出处：构建脚本从 archives.boost.io 下载官方发布包并校验 SHA-256，静态链接 regex/filesystem/system/atomic 四个库。
- 许可证：Boost Software License 1.0（通行口径；仓库内未附原文，发布前以 1.85.0 发布包内 LICENSE 原文复核）。
- 再分发条件：BSL-1.0 允许商用闭源，源码再分发需保留声明；二进制分发无强制声明要求，惯例仍建议在第三方声明中列出。

### 9. librime 依赖：glog / yaml-cpp / leveldb / marisa-trie / OpenCC 【需声明，逐项复核】

- 出处：librime 仓库 `deps/` 子模块，随构建脚本 clone 后静态链接。版本由 librime 1.11.2 的子模块指针决定，本地仓库未记录各依赖的具体版本号。
- 许可证：native/README 概括为「宽松许可证（BSD/MIT/Boost 等），可商用闭源，保留版权声明即可」。逐项通行口径（发布前须以子模块内 LICENSE 原文逐个复核，本文不作为定论）：glog 为 BSD-3-Clause、yaml-cpp 为 MIT、leveldb 为 BSD-3-Clause、marisa-trie 为 BSD-2-Clause/LGPL 双授权（取 BSD 分支）、OpenCC 为 Apache-2.0。
- 需保留声明文件：各依赖版权声明汇总进第三方声明；Apache-2.0 组件（OpenCC）另需附许可证文本及 NOTICE（如有）。

### 10. org.tukaani:xz 1.10 【可再分发】

- 出处：Maven 依赖，用于词库资产构建时 XZ 压缩与运行时解压。
- 许可证：Public Domain（`gradle/libs.versions.toml` 注释明示）。无声明义务，惯例可列入第三方清单致谢。

### 11. AndroidX / Material / Kotlin 等上层依赖 【需声明，逐项复核】

- 出处：Maven 依赖，清单见 `imesdk/build.gradle` 与 `gradle/libs.versions.toml`：AndroidX（appcompat 1.8.0、recyclerview 1.2.1、constraintlayout 2.2.2、emoji2 1.6.0、preference 1.2.1、navigation 2.9.8、exifinterface 1.4.2、room 2.7.0）、Material 1.14.0、Flexbox 3.0.0、Kotlin coroutines 1.11.0 / serialization-json 1.10.0、Splitties 3.0.0。
- 许可证：AndroidX/Material/Kotlin/Flexbox 通行 Apache-2.0；Splitties 许可证仓库内无记录，需单独复核。仓库内均未附各依赖许可证原文。
- 再分发条件：Apache-2.0 允许商用闭源，须附许可证文本、保留版权与 NOTICE 声明、注明修改（如有）。
- 宿主 AutoJs6 合并后，其自身依赖声明与本清单需合并去重，由发布方整体核对（宿主许可证兼容性不在本清单范围）。

### 12. 主题/资源 【需声明】，图标出处【存疑待 biao 定】

- 出处：语燕仓库 `imesdk/src/main/res/`（drawable 图标、layout、values/values-night 主题配色、xml、anim、menu、navigation），无字体文件，无单独出处声明。
- 随仓库 BSD-3-Clause 口径分发、保留声明；但 drawable 中大量 `ic_*` 图标若源自第三方图标库（如 Material Icons，Apache-2.0），仓库未注明，图标原始出处存疑，建议发布前抽查或整体按「语燕仓库资源」口径声明并保留 LICENSE。
- 「语燕」名称与图标在宿主内的呈现方式（商标/改名）为独立待定项，见 §五。

### 13. 官方预编译 so（已移除，不包含）

- 官方 `libyuyanime.so`（带包名校验）与 `libyuyanwriting.so` 为闭源预编译二进制，不适用 BSD，需商业授权（README/NOTICE 明示）。
- 本方案按 README 建议自行改造上游 librime 自编译替代，官方 so 已从仓库与包内移除；官方 so 亦已移除。自编译 so 已补齐四 ABI（arm64-v8a/armeabi-v7a/x86/x86_64，2026-12-29），经 payload 以 base64+SHA-256 校验入仓（`modules/feature-yuyan/payload/`），构建时解码放置。
- 结论：分发物中不包含官方 so，无商业授权问题；发布前建议再核一遍最终 APK 内 so 来源（仅自编译 arm64 一份）。

### 14. 手写/笔画（已移除，不包含）

- 手写/五笔画代码与模型已移除：28 个文件删除，build.gradle 另加 java/assets/jniLibs 构建排除作保险，APK 内无手写类与资产（已构建验证）。
- 注意：远程分支树中 28 个已删文件残留（snapshot 推送不支持删除，biao 已决定接受残留+构建排除）。残留文件本身随仓库 BSD 口径，无新增权利问题；但对外公开仓库时会被看到，是否彻底删除由 biao 另行决定。

### 15. 剪枝工具 【可再分发】

- 自有 host 工具 `native/tools/prune_pinyin_dict.cc`，链接 librime 构建，仅用于生成剪枝词库，不随 APK 分发。

---

## 三、词库剪枝后保留 778,028 条的来源口径

- **来源**：剪枝对象是随仓 `pinyin.table.bin`（原始 1,923,512 条，68,623,824 字节），即 §二.2 的存疑词库。剪枝是删减型修改，不引入新词条；保留的 778,028 条全部源自原随仓词库，其权利口径与原词库完全一致——原词库定性前，剪枝版同样【存疑待 biao 定】，剪枝本身不改变权利状态。
- **剪枝规则**（`native/tools/prune_pinyin_dict.cc` 头注释为据，2026-12-29 实测）：
  - 背景：原词库 1,333,733 条权重恰为默认值 ln(100)=4.605170（批量导入、无词频信息），常用词/成语/专名绝大多数带真实词频（权重 > 默认值，约 200 个日常词抽样全部如此）。
  - 1~3 字词条全部保留（单字生僻字、双/三字常用词零损失）；
  - ≥4 字词条只保留权重 > ln(100)（有真实词频）或权重 < 0（负权重为多音字特殊读音标记，如「阿房宫」，必须保留）。
  - 结果：保留 778,028 条（40.4%），剪掉 1,145,484 条（59.6%）；bin 68,623,824 → 20,556,660 字节，APK 内 XZ 19.42MiB → 6.58MiB。
- **可复现性**：工具入仓（`native/tools/prune_pinyin_dict.cc`），对原 bin 可逐字节复现剪枝 bin（SHA-256 `b47c0ab52a448aec910dddd144b01b3bbd0dfbfa30b05021579e635c5e56a5f7`，见接入说明）。剪枝后同步更新了 `RimeDataInstaller.EXPECTED_LENGTHS` 期望长度与词库版本号（20261229）。
- **分发注意**：剪枝 bin 为二进制，无法随 snapshot 推送，远程 `feat/slim-apk` 分支该文件仍是剪枝前版本；接入方须用工具重新生成（校验 SHA）或取交接 bin 覆盖，否则期望长度对不上、引擎不启动（接入说明已写明）。
- **其余词库未剪枝**：t9/双拼 prism、english table/prism、OpenCC 数据均原样随包（仅 XZ 压缩打包），权利口径同 §二.2 / §二.4。

---

## 四、需保留的声明文件汇总（发布包内）

| 声明 | 覆盖组件 | 放置建议 |
|---|---|---|
| 语燕 LICENSE 全文（BSD-3，含 Copyright (c) 2026, 王莹） | 上层代码、主题/资源、（词库若定性为 BSD 则含词库） | 应用内「开源许可证」页或随包声明文件 |
| NOTICE 中 librime 段全文（BSD-3，Copyright (c) 2014, RIME Developers） | librime + 一字段 patch | 同上 |
| Boost BSL-1.0 文本（复核后） | Boost 静态库 | 同上（惯例列出） |
| glog/yaml-cpp/leveldb/marisa-trie/OpenCC 各自声明（逐项复核后汇总） | librime 依赖 | 同上；OpenCC 按 Apache-2.0 附许可证文本 |
| Apache-2.0 文本 + 各依赖版权/NOTICE | AndroidX/Material/Kotlin/Flexbox 等 | 同上，与宿主声明合并 |
| xz Public Domain 说明（可选致谢） | org.tukaani:xz | 同上 |
| 词库/OpenCC 数据声明 | 随仓 .bin 与 opencc 数据 | **待定性后补**，形式随结论（BSD 声明 / CC-BY 署名 / 其他） |

---

## 五、存疑项汇总（待 biao 定）

1. **随仓词库 .bin 原始来源与授权**（含剪枝版 778,028 条、t9/双拼 prism、english 词库）：向作者邮件确认 / 换万象 CC-BY-4.0 词库 / 其他路线。邮件草稿已备、未发送，对外联系需 biao 或田中确认。
2. **OpenCC 数据文件出处与授权**（STCharacters/STPhrases/emoji/others）：是否官方数据、是否需单独声明。
3. **随仓 schema YAML** 授权口径（随词库一并定性）。
4. **图标资源原始出处**：是否源自第三方图标库、是否需补声明。
5. **「语燕」名称/图标**在宿主 AutoJs6 内的呈现方式（商标口径）。
6. **逐项复核类**（不阻塞定性、发布前完成）：Boost 与 librime 各依赖、Splitties 的许可证原文核对与声明汇总；最终 APK 内 so 来源复核（确认四 ABI 均为自编译、无官方 so 残留）。
7. **远程分支 28 个已删文件残留**：已决定接受残留+构建排除；仓库若对外公开，是否彻底删除另行决定。

> 关联文档：[IME.md](IME.md)、`modules/feature-yuyan/README.md` 与 `modules/feature-yuyan/payload/README.md`。
