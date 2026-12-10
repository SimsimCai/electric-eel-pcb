# 电鳗 · 安卓许愿式画板

用一句话描述一个小电路，在 Android 聊天里看板图、仿真读数和元件估价，也可以继续要求修改。通过检查的回合可分别保存嘉立创 EDA 专业版工程 ZIP 和 Gerber＋Excellon 裸板打样 ZIP。

例如，“让一个 3.3 V 控制脚打开 5 V、1 kΩ 的负载，打开时亮一颗约 3 mA 的红灯”。这次实际使用了五个元件：排针、MOSFET、红灯、负载电阻和限流电阻。模拟器里模型首次接反了灯，收到工作点测量后纠正接线。灯电流达到 3.151 mA，负载电流达到 4.999 mA。[可编辑工程](research/general-avd/mixed.eprj3.zip) · [打样包](research/general-avd/mixed-gerber.zip) · [运行与验收](research/general-avd/README.md)

## 能做什么

| 在聊天里描述用途 | 可以检查什么 |
| --- | --- |
| 给一个 5 V 设备加红色工作指示灯 | 灯的极性、电流、电阻功耗 |
| 让控制器的 3.3 V 信号控制 5 V 小电流电阻负载 | 导通压降、关断漏电、GPIO 倒灌 |
| 给同一个开关加状态灯 | 开关和灯在两个工作状态的电流；负载通电、指示灯接反也会被发现 |
| 把一根 0–5 V 信号线分成三路约 0–3 V 的平滑输出 | 每路的电压、滤波截止频率和八组联合容差；三个接口均计入用量 |

聊天版每块双层板最多 **20 个实物位号，含接口**。可选目录含 12 个已核过的料号，同种料可多次使用。商城能返回更多候选，进入设计还需要匹配符号、封装、物理脚号和适用模型。带商城 Key 时，在线关键词检索走立创官方服务，无关键词的无源类别可使用本地目录。[器件目录](experiments/p0/page/catalog.json) · [20 位号聊天案例、工程和独立验收](research/20-avd/README.md)

## 安装与运行

已测环境为 Android 17 / API 37 arm64 AVD、WebView 145、Android Studio 随附的 JetBrains Runtime 25.0.3 与 Gradle 9.3.1。项目使用系统 Gradle。构建时需要网络取得已锁版本的依赖和校验过的厂家模型。以下命令在仓库根目录执行。[环境和工具安装说明](research/复现.md)

~~~sh
pnpm --dir experiments/p0 install --ignore-scripts --config.auto-install-peers=false --config.node-linker=hoisted --frozen-lockfile
node experiments/p0/bundle.mjs
gradle -p experiments/android assembleOnline assembleDebug
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/debug/RcOfflineProbe-debug.apk
adb -s emulator-5554 shell am start -n lab.rcprobe.online/lab.rcprobe.LiveActivity
~~~

通过侧栏的“模型设置”配置模型。联网版用 Koog 1.4.0 调用云模型，实际验收使用 DeepSeek 的 `deepseek-flash`，温度 0，关闭思考。该服务未返回可固定的底层权重版本。OpenAI 适配保留，尚无第二家实测回执。选填立创商城 Key 后可以查询官方候选及价格。仿真、布线、检查与导出在安卓本机运行。

## 可运行的验收案例

下列脚本在 AVD 的真实聊天首页输入需求，保存工具调用、测量、板图与工程。每次选一个尚未存在的输出目录；脚本以隐藏输入读取所需凭据。使用 `--cost` 时需要已开通官方查料的商城 Key。

| 案例 | 从仓库根目录运行 | 预期结果 |
| --- | --- | --- |
| 红色指示灯 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-led --active led` | 灯电流 2.7–3.3 mA |
| 低边开关 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-switch --active mosfet` | 负载约 5 mA，导通压降 ≤0.1 V，关断漏电和 GPIO 倒灌 ≤1 µA |
| 带状态灯的开关 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-indicator --active switch_led --cost` | 两条支路一起开关；核对官方搜索命中和每个 BOM 位号 |
| 三路信号调理 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-three --catalog --three-channels --cost` | 三路约 3 V，截止分别为 100、80、100 Hz，各允许 ±10% |
| 五路信号调理 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-five --twenty filter` | 20 个位号，五路约 3 V、100 Hz，各有三针接口 |
| 五接口混合监测板 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-mixed20 --twenty mixed --cost` | 三路滤波输出、两路真实红灯，检查十项读数及实际 BOM |
| 高通隔直 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-highpass --measurements free` | 直流输出绝对值 ≤1 mV，10 Hz 增益 ≤0.12，1 kHz 增益 ≥0.95 |

联网模型重新生成时可能选不同方案，最多两次修复。归档的工具输入可以在飞行模式重放。[固定输入与独立重开步骤](research/general-avd/README.md) · [原始三例及参考输出](research/p1-avd/README.md)

## 参赛材料

AI Agent 赛道。主题为 **#嘉立创EDA AI生态热身赛**。[目标验收表](research/general-avd/验收表.md) · [安卓模拟器操作录屏](research/general-avd/demo.mp4) · [视频简介](research/general-avd/视频简介.md) · [手机打样与订单 API 调研](research/general-avd/手机下单.md)
