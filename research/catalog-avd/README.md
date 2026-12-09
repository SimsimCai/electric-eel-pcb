# 从一句话生成双输出 RC 板

2026-12-09，Android 首页收到一条需求 “Scale a common 0-5 V signal to two separate 0-3 V low-pass outputs with cutoff frequencies of 100 Hz and 80 Hz respectively”。用户只给输入输出和截止频率。Koog 1.4.0 调用 DeepSeek（请求的模型 ID 为 `deepseek-flash`，接口回执未给出更细的权重版本），先冻结指标，再查料、指定物理引脚网络、按失败项修正，最后在 AVD 中完成导出。此例验证了八个实物位号、两路独立输出的一块 32.54 × 16 mm 双层板。[模型调用、设计快照、SPICE 网表、波形与铜线检查](live.zip)

**交付文件**　[嘉立创专业版可编辑工程](RC-P0.eprj3.zip) · [Android 生成的 Gerber 与 Excellon](RC-P0-gerber.zip) · [Mac 专业版独立导出的 CAM 对照包](native-cam.zip)

## 这些器件从哪里来

首块四元件板使用从嘉立创专业版库加入未布线样板的 10 kΩ、15 kΩ、270 nF 和三针排针。本次又在 Mac 上通过专业版 CLI 的 `eda.lib_Device.search` 查到四个料号，取回符号、封装、物理脚号和器件关联，连同原四项一起打包。手机运行时按类别、数值范围或商城料号查询这八项。检索结果供模型使用，程序按选中的料号实例化。每块板允许重复使用同一个料号，板上所有器件连同连接器合计最多八颗。目录随 APK 更新，实时库存未测。[采集脚本](../../experiments/p0/collect_catalog.py) · [实测器件索引](../../experiments/p0/page/catalog.json)

| 实际位号 | 商城料号 | 用途 |
| --- | --- | --- |
| R1、R3 | C25804 | 10 kΩ，各路分压上臂 |
| R2、R4 | C22809 | 15 kΩ，各路分压下臂 |
| C1 | C3872443 | 270 nF，100 Hz 输出 |
| C2 | C597414 | 330 nF，80 Hz 输出 |
| J1、J2 | C49257 | 三针排针，每个排针引出共用输入、地和本路输出 |

目录还包括 22 kΩ（C126297）、100 nF（C2174064）及 470 nF（C694187）。电阻、电容使用 ngspice 原生线性 R、C 模型。50 Ω 信号源和每路 1 MΩ 负载只存在于测试台。本次实测为标称器件值，未覆盖制造容差、温度和电容直流偏压。

## 程序验收

| 检查项 | 实测结果 |
| --- | --- |
| 真实模型修复 | 首次提交的 `out1` 只连到 J1.3，程序返回悬空引脚。第二次提交已连通，100 nF 与 270 nF 分别测得 264.66 Hz 与 98.46 Hz，均超差。模型第三次提交改选 270 nF 与 330 nF，两路通过，正好使用两次修复。[回合摘要](results.json) |
| DC / AC | 0 V 输入时两路均为 0 V。5 V 输入时两路均为 2.97012 V（目标 3 V ±5%）。相对低频增益下降 3.01 dB 时分别为 98.18267 Hz、80.42512 Hz（目标各 ±10%）。[原始波形](live.zip) |
| 板级检查 | AVD 中完成布线，检查项为零错误，人为断一条走线后出现两项错误。另一个真实回合在悬空网络修复中提交了十颗器件，系统拒绝导出，回执中无原生或 CAM 包。[拦截回执](blocked-eight-part-limit.zip) |
| Mac 专业版 4.1.126 | 独立解压，关闭并重开。两张图均通过格式校验。按位号和物理脚号分组的四组网络、18 个引脚与设计完全一致，八个器件的商城料号、厂家型号及关联 ID 均一致。原生 DRC 返回空数组。在副本保存原理图文字并删除输入网铜段，再次重开，文字保留，原生 DRC 检出断路。[对照结果](comparison.json) · [原生 DRC](drc.json) · [编辑及断线](edited-copy.json) |
| 独立 CAM | Gerbonara 1.6.3 对照 Android 与专业版输出。两面铜、板框、两面阻焊、顶层钢网、全部八个镀孔在 0.01 mm 内吻合。六个排针孔约 1.100 mm，两个过孔 0.300 mm。原生总钻孔文件包含全部八孔，原生另附的过孔文件是它的子集。解析器对双方钻孔文件均提示 G90 位于头部之后。顶层丝印字形存在差异，左右连接器附近的位号较挤。[数值](cam.json) · [Android 顶面](android-top.svg) · [专业版顶面](native-top.svg) |
| AVD 离线重放 | Android 17、API 37、arm64、WebView 145.0.7632.218。飞行模式开启、Wi-Fi 关闭，系统报告网络不可达。在无互联网权限的 debug APK 中，仅输入已保存的目标、检索条件和最终器件及引脚。重新计算的设计版本、全部 DC/AC 采样、铜线检查和工程包内每个文件均一致。十个 CAM 文件仅生成时间不同。[重放输入](inputs.json) · [比对结果](offline-comparison.json) · [原始离线输出](offline.zip) |

本轮实测环境是 AVD 与 Mac。云端模型对同一需求仍可能用尽两次修复，复现固定设计请用离线输入。本轮未在实体手机运行、未制板或测量实物。LED、MOSFET、任意集成电路和第二家模型的实际选料仿真仍待测。

## 复现

在仓库根目录运行。需要项目已缓存的 npm 与 Gradle 依赖、Android SDK、可用 AVD、Mac 专业版 CLI 和装有 Gerbonara 1.6.3 的 Python。下面的输出目录须为新目录。联网测试在终端隐藏输入 DeepSeek 凭据。离线复现可直接使用归档中的 `live.zip`，无需模型凭据。

~~~sh
node experiments/p0/bundle.mjs
gradle --offline -p experiments/android assembleOnline assembleDebug
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/debug/RcOfflineProbe-debug.apk
python3 experiments/p0/check_chat_avd.py --catalog /private/tmp/eel-live-new
python3 experiments/p0/replay_catalog_avd.py research/catalog-avd/live.zip /private/tmp/eel-offline-new
python3 experiments/p0/verify_native.py research/catalog-avd/live.zip /private/tmp/eel-native-new
python3 experiments/p0/verify_cam.py research/catalog-avd/RC-P0-gerber.zip /private/tmp/eel-native-new/native-cam.zip
~~~

归档设计版本为 `bbc2311ce8668f48299b1e5f4f1565f5a0ca61e672aeb19b11919182d89e40da`，包含 EDA 引擎指纹。独立复核使用 ZIP 中取出的工程。官方 CLI 只在开发期采集库定义和事后验收时使用。
