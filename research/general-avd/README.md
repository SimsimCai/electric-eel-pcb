# 混合功能、容差和规模测试

2026-12-10，Android 17 / API 37 arm64 AVD。两条新需求均从聊天首页发起。通过后由嘉立创 EDA 专业版 4.1.126 在 Mac 独立解压并重开；测试副本保存原理图编辑、删除铜线再跑 DRC。Gerbonara 1.6.3 比对双面铜、板框、阻焊、顶层钢网、镀孔。原版 DRC 零错误，副本断线被检出。未做实物测量。

| 需求 | 实测结果 | 交付 |
| --- | --- | --- |
| 用一个 GPIO 控制负载，并用红灯指示开关状态 | 5 位号，2 个型号的厂家子电路。Koog 在安卓查询官方服务，首次接反后修复；灯电流 3.151 mA，导通时负载 4.999 mA，MOSFET 压降 1.179 mV。两个控制状态分别执行工作点仿真。 | [工程](mixed.eprj3.zip) · [制造包](mixed-gerber.zip) · [真实回合](mixed-live.zip) · [原生、CAM、离线及估价](mixed-checks.json) |
| 一路信号分成 100、80、100 Hz 三个平滑输出 | 12 位号，27 个物理脚、5 个网络。50 Ω 信号源，每路接 1 MΩ 负载，满量程约 2.964 V。通过各路标称及八组联合角点。 | [工程](triple.eprj3.zip) · [制造包](triple-gerber.zip) · [真实回合](triple-live.zip) · [原生、CAM、离线及估价](triple-checks.json) |

**两种拦截。** 第一次混合设计试验耗尽两次修复，负载已经导通而红灯电流接近零，应用只保留预览。改进反馈后，下一次真实回合先指出反向偏置以及实际脚号，再次仿真通过。旧双路 RC 使用 C597414（330 nF ±10%），标称 80.43 Hz，但八组联合角点最高 90.24 Hz，超过 88 Hz。新料 C599915（330 nF ±5%）同一支路为 75.85–85.50 Hz。[混合板被拦截的回合](mixed-held.zip) · [旧 RC 反例](rc-old-tolerance.json)

## 规模如何测

每一路用两个电阻、一个电容和一个三针接口。相邻通道交替请求 100 Hz 和 80 Hz，所有通道共用信号源。每档从新进程开始，测试专用离线入口放宽位号限制。这里的耗时为单次 AVD 启动到读出回执的墙钟时间，包含仿真和导出。

| 位号 | 本机结果 |
| ---: | --- |
| 8、12、16、20、24 | 全部通过本机仿真、铜线检查和断线反例，均产出两个 ZIP，五档均通过专业版原生 DRC 与独立 CAM 对照。 |
| 28、32、36、40 | 仿真通过，当前放置规则下路由器未产出铜线，导出被拦截。 |
| 48 | 有输出的电气验收先失败，未进入布线。 |

本系列截止于 24 个位号的完整正例和相邻的 28 个位号负例，每档相差一个四件通道。结果取决于通道连接、固定 16 mm 板高、布线器和源阻抗；不同电路可以在更小规模先失败。正式聊天上限为 12。[逐档耗时、网络数与失败原因](scale.json) · [24 位号原始工程、制造文件与测量](scale-24.zip)

在通用摆放路径上另测了并联滤波、串接分压和带灯混合板。12 件出现过安卓未检出的焊盘到过孔间距问题，16 件三块均通过原生 DRC，20 件混合板再次出现间距问题。聊天上限和下一档的放宽条件见[小板位号限额评估](位号限额评估.md)。

在最终版关闭压力测试开关后再次重放，12 位号通过，16 位号触发正式上限。旧料的 8 位号板单独触发电气超差，界面能区分两个原因。[正式限额与容差回执](public-gate.json)

八组容差测试同时将接输入的电阻、其他电阻、电容这三组分别推至各自料号的正负容差端点，并对每一组重新运行 DC 和 AC。它验证这些联合偏差，未穷举每颗元件的独立偏差、温度或直流偏压。LED/MOSFET 使用 25 °C 厂家典型模型；上述负载是电阻。

## 用同一组测量指标判不同接法

在 AVD 的应用 WebView 中直接调用随 APK 打包的 ngspice Worker。给三张小网表相同的输入、负载和判定规则：50 Ω 信号源，1 MΩ 负载，5 V 直流输入时输出绝对值 ≤1 mV，10 Hz 的输出幅度 ≤输入的 12%，1 kHz 的输出幅度 ≥输入的 95%。每张网表均成功完成仿真。判定器只比较三个数值，无需知道连接方式。[统一指标、完整网表与 Android 测量回执](measurement-contract.json)

| 元件连接 | 5 V 直流输出 | 10 Hz | 1 kHz | 判定 |
| --- | ---: | ---: | ---: | --- |
| 100 nF 串联，1 kΩ 接地 | 0 V | 0.63% | 52.41% | 高频幅度不够 |
| 100 nF 串联，15 kΩ 接地 | 0 V | 9.25% | 99.09% | 三项通过 |
| 同样的 15 kΩ 和 100 nF，电阻串联、电容接地 | 4.926 V | 98.09% | 10.51% | 三项均不达标 |

本实验验证本地仿真和通用数值比较。三份对照网表由实验提供。聊天中自动生成和冻结这种测量规格、让模型从零提出高通方案、布板并导出，仍待集成。[现有聊天回归，包括未通过的回合](regression.json)

## 复现

按[根目录说明](../../README.md)安装 APK。联网案例由模型从零提出连接。复现归档时，两份 `*-live.zip` 对应开发提交 `e89ec7d` 构建的 EDA 资产；设计哈希包含引擎指纹。用该提交的 APK 和当前重放脚本做严格比较。若使用更新的 APK，请用同版本新生成的回执作基准。

~~~sh
python3 experiments/p0/replay_catalog_avd.py research/general-avd/mixed-live.zip /tmp/replay-mixed
python3 experiments/p0/replay_catalog_avd.py research/general-avd/triple-live.zip /tmp/replay-triple
python3 experiments/p0/check_scale_avd.py /tmp/eel-scale 2 3 4 5 6 7 8 9 10 12
python3 experiments/p0/check_scale_avd.py /tmp/eel-old-cap 2 --old-cap
python3 experiments/p0/verify_native.py research/general-avd/triple-live.zip /tmp/eel-triple-native
python3 experiments/p0/verify_cam.py research/general-avd/triple-gerber.zip /tmp/eel-triple-native/native-cam.zip
~~~

第三条命令按通道数测试，需已安装离线调试包。最后两条命令分别要求 Mac 专业版 CLI 和安装了 Gerbonara 的 Python。桌面仅做独立复验。
