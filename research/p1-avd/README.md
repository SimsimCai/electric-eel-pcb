# 安卓聊天生成三块小板的验证记录

2026-12-10，三条自然语言需求在同一版 Android 应用的首页发起。Koog 1.4.0 调用 DeepSeek，选择器件并给出各物理脚的网络。AVD 运行 ngspice、布线、铜线检查和两个导出器。Mac 在导出后独立解压、关闭并重开工程，保存原理图和 PCB 的测试编辑，并重新导出制造文件。三个案例都通过了这套验收。

## 样板和测量

| 需求 | AVD 本机实测 | 独立交付物 |
| --- | --- | --- |
| 共用 0–5 V 输入，两路约 0–3 V，低通分别约 100 Hz、80 Hz | 8 个位号。50 Ω 信号源、每路 1 MΩ 负载。零输入均为 0 V，满量程均为 2.97012 V。截止 98.1827、80.4251 Hz。初次测得 264.66、98.46 Hz，模型将 100、270 nF 改选为 270、330 nF，复测通过。 | [RC 工程](rc/rc.eprj3.zip) · [Gerber＋钻孔](rc/rc-gerber.zip) · [调用和采样](rc/live.zip) |
| 5 V 红色 LED，约 3 mA | 3 个位号。Würth 150060RS75000，物理脚 1 为 K、2 为 A，串联 1 kΩ。25 °C 典型模型得到 3.15187 mA、1.84813 V，电阻耗散 9.934 mW。验收区间 2.7–3.3 mA，电阻额定 100 mW。 | [LED 工程](led/led.eprj3.zip) · [Gerber＋钻孔](led/led-gerber.zip) · [调用和采样](led/live.zip) |
| 3.3 V GPIO 控制 5 V、1 kΩ 电阻负载 | 3 个位号。TI CSD13381F4，物理脚 1/2/3 为 G/S/D，实物负载接在 5 V 与 D 之间。25 °C、GPIO 为 3.3 V 时负载电流 4.99928 mA、导通压降 0.72297 mV。GPIO 为 0 V 时负载和总供电电流均约 0.801 nA。两工作点的最大 GPIO 倒灌为 5.68 pA。本例导通压降上限 0.1 V，各项漏电和倒灌上限 1 µA。 | [MOSFET 工程](mosfet/mosfet.eprj3.zip) · [Gerber＋钻孔](mosfet/mosfet-gerber.zip) · [调用和采样](mosfet/live.zip) |

每个工程 ZIP 独立解压后，打开根目录的 `RC-P0.eprj3`。该内部索引名沿用实验骨架。实际位号、器件、连线和 PCB 来自对应回合。理想电源、GPIO 驱动源和电流探针只出现在测试台网表中。

## 在线查料的覆盖范围

AVD 上的 Kotlin 工具向 tscircuit 的公开 JLCSearch 索引发 HTTPS 请求。LED 案例用 `red LED` 得到八个候选，再按 `150060RS75000` 查到 C3030991。MOSFET 按 `CSD13381F4` 得到两个候选，其中 C179868 有匹配的本地定义。程序记录关键词和返回的商城料号、型号、封装，用料号和厂家型号匹配 APK 内已核过的定义。无关键词的无源器件查询使用本地目录。[检索覆盖与逐脚核对](../p1-probes/检索.md) · [公开索引说明](https://github.com/tscircuit/docs/blob/main/docs/web-apis/jlcsearch-api.md)

**继续**用公开索引发现候选。**限制**可进入设计的范围为当前 11 个料号、每板最多 8 个实物位号，连接器计入。新有源料号需要可用的原生符号、封装、脚序和对应模型。官方全库覆盖、实时库存及任意料号自动仿真仍待验证。立创商城官方 Agent 要求专属 Key，国际商城正式接口要求签名，本轮只核对了官方文档。[器件目录](../../experiments/p0/page/catalog.json) · [厂家模型与 TI 方言适配](../p1-probes/README.md) · [立创商城官方 Agent](https://www.szlcsc.com/lc_agent.html) · [国际商城 API](https://www.lcsc.com/docs/openapi/index.html)

## 独立验收

| 项目 | 双输出 RC | LED | MOSFET |
| --- | --- | --- | --- |
| 原生网表 | 18 脚、4 组网络 [结果](rc/comparison.json) | 7 脚、3 组网络 [结果](led/comparison.json) | 8 脚、4 组网络 [结果](mosfet/comparison.json) |
| 专业版关闭重开、原理图与 PCB 编辑、原生 DRC、断线反例、独立 CAM 原件 | [桌面日志及制造包](rc/desktop.zip) | [桌面日志及制造包](led/desktop.zip) | [桌面日志及制造包](mosfet/desktop.zip) |
| Gerbonara 所比几何的最大差值，单位 mm | 0.000040 [解析](rc/cam.json) · [安卓顶面](rc/android-top.svg) · [原生顶面](rc/native-top.svg) | 0.0000065 [解析](led/cam.json) · [安卓顶面](led/android-top.svg) · [原生顶面](led/native-top.svg) | 0.0000115 [解析](mosfet/cam.json) · [安卓顶面](mosfet/android-top.svg) · [原生顶面](mosfet/native-top.svg) |
| AVD 飞行模式重放 | [比较](rc/offline.json) | [比较](led/offline.json) | [比较](mosfet/offline.json) |

嘉立创专业版 4.1.126.e878aa07 实测三块板的原生 DRC 均返回空数组。网表比较按位号和物理脚号分组，并核对商城料号、厂家型号和实例关联。对解压副本保存原理图文字、删除 IN 的铜段，再次重开，文字保留且原生 DRC 检出断连。Android 端独立移除一条走线，三例分别得到两项错误。

Gerbonara 1.6.3 比较了双面铜、板框、双面阻焊、顶层钢网和 PTH 孔。两块有源板各有三个排针镀孔，RC 另有三个排针孔和两个过孔。三例均无 NPTH。顶层丝印采用不同字体和圆弧离散方法，另附顶面图供目视检查。RC 下排位号已移出排针外框。双方的 Excellon 文件都触发一条 G90 位于头部之后的解析提示，孔位、孔径和数量对照通过。

## 反例和修复

- **LED 极性**。另一真实回合首先接反 LED，仅测得约 5 pA 的反向电流。Koog 将读数返回给模型，模型交换物理脚的网络，重新仿真为 3.152 mA。最终工程使用修复后的设计版本。[完整调用及两份设计](counterexamples/led-repair.zip)
- **MOSFET 布线**。初版的 0.25 mm 走线用在 0.35 mm 脚距上，得到 0.10 mm 线间距。仿真虽通过，板级回执含六项报告，包含引擎与独立检查报告的重复项；该轮交付 ZIP 数为零。对这款封装使用 0.16 mm 线宽、0.17 mm 检查间距后，重新布线并通过原生规则。[被拦截的完整回执](counterexamples/mos-clearance.zip)
- **GPIO 倒灌**。另一版多加一颗从 5 V 到 GPIO 的 1 kΩ 电阻。只看漏极时，约 0.801 nA 的关断负载电流掩盖了 GPIO 吸收的 5 mA。用 AVD 保存的电源支路采样复验，新增判据拒绝该设计。该反例还用宿主脚本确认移除 MOSFET 模型时立即失败。[原始快照与采样](counterexamples/mos-backfeed.zip) · [回归输出](counterexamples/mos-backfeed.json)

## 复现

实测设备为 Android 17 / API 37、arm64 的 AVD，WebView 145.0.7632.218。构建机为 arm64 Mac。联网 APK 22,328,002 字节，离线 APK 15,074,004 字节。Koog 请求的模型 ID 是 `deepseek-flash`，温度为 0，关闭思考。云端未回传可锁定的底层权重版本，重新调用模型可能选到不同器件或接线。离线重放从已保存的工具实参开始。[基础环境及依赖版本](../复现.md)

从仓库根目录运行。首次构建联网获取按哈希校验的模型和固定依赖。联网脚本隐式读取测试密钥或交互式无回显提示，结果目录需要是新路径。

~~~sh
pnpm --dir experiments/p0 install --ignore-scripts --config.auto-install-peers=false --config.node-linker=hoisted --frozen-lockfile
node experiments/p0/bundle.mjs
gradle -p experiments/android assembleOnline assembleDebug
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/debug/RcOfflineProbe-debug.apk
python3 experiments/p0/check_chat_avd.py /tmp/board-led --active led
python3 experiments/p0/check_chat_avd.py /tmp/board-mos --active mosfet
python3 experiments/p0/check_chat_avd.py /tmp/board-rc --catalog
~~~

以下以 LED 为例。另外两份归档分别把 `led` 换成 `mosfet` 或 `rc`。离线 APK 无 INTERNET 权限，脚本打开飞行模式、关闭 Wi-Fi、确认系统无外部路由，重放已保存的检索结果和模型选中的连接，再在本地重新仿真、布线、导出。验收比较原始测量列、铜线连接、原生工程所有成员，并对制造文件忽略创建时间后逐项比较。Mac 端要求 `lceda-pro` 在 PATH 中，CAM 比对使用装有 Gerbonara 1.6.3 的 Python。

~~~sh
python3 experiments/p0/replay_catalog_avd.py research/p1-avd/led/live.zip /tmp/led-offline
python3 experiments/p0/verify_native.py research/p1-avd/led/live.zip /tmp/led-native
python3 experiments/p0/verify_cam.py research/p1-avd/led/led-gerber.zip /tmp/led-native/native-cam.zip /tmp/led-native
node experiments/p0/verify_backfeed.mjs research/p1-avd/counterexamples/mos-backfeed.zip
~~~

真机、实物测量、温度角点、GPIO 上电时序与开关瞬态均待测。这轮验证保留 OpenAI 适配，实际模型调用只覆盖 DeepSeek。下一步优先在一台真实手机复跑三例和系统文件保存，再录制包含失败、修复和复验的参赛演示。
