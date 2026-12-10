# 20 位号安卓聊天画板验收

2026-12-10，正式聊天入口支持一块双层板最多 20 个实物位号。相同料号装两颗计两件，每个连接器计一件，仿真用的理想源和负载不占位号。当前可直接画板的目录有 12 个经核对的料号。21 件经正常设计入口被拒，当次未运行仿真，也未生成工程包。

## 从聊天首页实际生成的三块板

| 一句话需求 | 本机仿真与修正 | 可编辑工程及制造包 | 原始记录 |
| --- | --- | --- | --- |
| 五路信号调理，每路各带三针接口，20 件 | 5 V 输入时目标 3 V，截止目标 100 Hz。首轮输出 2.457 V，第一次改板后截止仍只有 79.68 Hz。第二次改板后五路均为 2.952 V、97.39 Hz，八组联合容差角点也通过。 | [嘉立创工程](filter.eprj3.zip) · [Gerber 和钻孔](filter-gerber.zip) | [聊天及工具回执](filter-live.zip) · [仿真、原生、CAM 与断网对照](filter-checks.json) |
| 五接口监测板，三路滤波、两路带红灯，20 件 | 模型修正了红灯反向偏置。最终三路滤波直流输出均为 2.942 V，两路红灯均为 1.851 V；对应的 1 kHz 增益为 0.0470 与 0.0193。十项指标全部通过，BOM 有五个接口、两颗红灯。 | [嘉立创工程](mixed.eprj3.zip) · [Gerber 和钻孔](mixed-gerber.zip) | [聊天及工具回执](mixed-live.zip) · [器件费用、仿真及独立核对](mixed-checks.json) |
| 一路信号隔直，衰减 10 Hz、保留 1 kHz，3 件 | 先锁定直流 ±1 mV、10 Hz 增益 ≤0.12、1 kHz 增益 ≥0.95。模型自行选料接线。首轮 10 Hz 增益 0.2011 超限，换电容后，直流为 0 V、两个增益分别为 0.0621 和 0.9825。 | [嘉立创工程](highpass.eprj3.zip) · [Gerber 和钻孔](highpass-gerber.zip) | [聊天及工具回执](highpass-live.zip) · [冻结目标和各轮实测](highpass-checks.json) |

混合板按立创查询时返回的批量档折算，7 个料号合计每板人民币 3.9128 元。明细保留数量、价格档和查询时间，裸板加工费单列待报价。[报价明细](mixed-checks.json)

## 复验范围

- 设计端使用 Android 17 / API 37 arm64 AVD、WebView 145.0.7632.218。Koog 1.4.0 调用 DeepSeek 的 `deepseek-flash`，温度 0，关闭思考。每个请求最多改两次，高通案例从原句开始，未提供高通模板或初始接线。失败样本包括需求中的红灯缺失和模型选料超出位号预算。[缺件拦截](missing-device-held.json) · [超限拦截](over-budget-held.json)
- 两块 20 位号板均在最终安装版上关闭网络并重放。检查了设计、物理连接、板图、SPICE 网表与波形、断线反例、原生工程内所有文件和制造层。开发期间引擎指纹有更新，记录同时保留联网设计与重放版本号。制造文件比较时忽略创建时间。混合板另有同一引擎版本的离线核对。[固定工具输入](mixed-offline-inputs.json)
- 桌面采用 Mac 上的嘉立创 EDA 专业版 4.1.126 独立解压重开，并按位号与物理脚号核对原理图和 PCB 网表，复核 BOM、原生 DRC、编辑保存和断线反例。Gerbonara 1.6.3 比对上下铜、板框、上下阻焊、顶层钢网和镀孔共七项。顶层丝印另记图元数，两端字形和圆弧拆分不同，未判定逐笔等价。未下单或实测成板。
- 固定器件和接线，分别在 12、16、20 位号跑并联滤波、串接分压、滤波加红灯，共九块。九块本机检查及原生 DRC 均为零错误，七项制造几何全部通过。旧缺陷样本中的两个异网过孔到焊盘间距分别为 0.10001 mm 和 0.14774 mm，均低于 0.1524 mm。修复后在布线时预留 0.20 mm，同时消除了双端导出对极短铜线的分段差异。[分档输入、旧违规、独立检查及复现脚本](limits-regression.zip)

## 复现

从仓库根目录运行。先按[安装说明](../../README.md)构建并安装在线及离线 APK，配置模型及商城凭证。以下命令分别复现真实聊天、断网重放、桌面重开和制造几何比较。输出目录须使用新路径。

```sh
python3 experiments/p0/check_chat_avd.py /tmp/eel-five --twenty filter
python3 experiments/p0/check_chat_avd.py /tmp/eel-mixed20 --twenty mixed --cost
python3 experiments/p0/check_chat_avd.py /tmp/eel-hp --measurements free
python3 experiments/p0/replay_catalog_avd.py research/20-avd/mixed-live.zip /tmp/eel-offline --compare-builds
python3 experiments/p0/verify_native.py research/20-avd/mixed-live.zip /tmp/eel-native
python3 experiments/p0/verify_cam.py research/20-avd/mixed-gerber.zip /tmp/eel-native/native-cam.zip
```

联网重跑可能得到不同选料或失败结果。用于核对已归档结果时，离线重放命令会比较最终设计和各项输出。高通最终安装版对应应用源码提交 `b57e022`。
