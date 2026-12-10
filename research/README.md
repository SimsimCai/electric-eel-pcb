# 安卓一句话生成嘉立创 PCB · P0 可行性记录

**2026-12-10 · 混合功能和规模**　Koog 直接用官方商城查到有源器件，完成五件开关＋状态灯和十二件三路滤波板。两者已通过离线重放及独立原生复验。重复 RC 的压力实验另测到 24 个位号通过、28 个未布通。[当前项目入口](../README.md) · [分档与工程](general-avd/README.md) · [手机下单](general-avd/手机下单.md)

**2026-12-10 · 商城查料与估价**　安卓已用立创官方接口实测中文搜料、同型号多厂家和规格书元数据。聊天在板图旁显示本版的元件成本、数量档和裸板待报价状态。已验算同一会话从 LED 改成 MOSFET 前后的两次估价，也复核了历史双输出 RC 工程。[官方搜索与离线重放](official-catalog/README.md) · [三块板的价格与复现步骤](official-catalog/成本.md)

**2026-12-10**　同一版 Android 应用已从聊天首页生成双输出 RC、红 LED、低边 MOSFET 三块板。三份安卓导出均经过 AVD 飞行模式重放、Mac 专业版关闭重开、逐脚比对、原生 DRC 和独立 CAM 核对。实时检索使用公开聚合索引，可用于生成的目录有 11 个料号，单板上限 8 个位号。官方完整库覆盖和真机仍待测。[三个工程、打样包和复现记录](p1-avd/README.md) · [前序厂家模型实验](p1-probes/README.md)

**2026-12-09**　Android 聊天入口已支持从嘉立创本地器件目录选料，并为各物理引脚指定网络。双输出、八元件的 RC 板已在 AVD 生成，经过飞行模式重放、Mac 专业版重开、原生 DRC 和独立 CAM 核对。下文的固定四元件数据保留为首轮基线。[双输出实验、工程与复现命令](catalog-avd/README.md)

截至 2026-12-09，固定 RC 小板已在 Android 模拟器上通过两条路径：飞行模式离线重放，以及 Koog 在 AVD 内直接调 DeepSeek、按实测值修复并导出。两条路径均经过独立 Mac 专业版复验，真实手机仍待验证。[Koog 在线实验、工程与复现步骤](koog-avd/README.md)

[可编辑工程 ZIP](p0/RC-P0.eprj3.zip) · [Gerber＋Excellon ZIP](p0/RC-P0-gerber.zip) · [仿真与布线原始记录](p0/模拟器实验记录.zip) · [复现步骤](复现.md)

## 手机端 Agent 放在哪里

手机需要一个小型工具调度器。它持有用户的约束、当前设计版本、检查结果和剩余修复次数。云模型负责解释需求、在白名单中选择拓扑与料号，并根据数值失败项提出修改。Kotlin 或页面内的固定逻辑校验工具参数并执行调用，JS Worker 和 WASM 完成 EDA 运算。手机可以在模型调用结束后断网，继续执行这轮设计。

| 环节 | 正式方案中的职责 | 首轮离线实验的证据 |
| --- | --- | --- |
| 一句话 → 结构化约束与选型 | 手机收集源阻抗、负载、容差；向模型提供允许的拓扑、料号和脚号，接收结构化工具调用 | 宿主用真实 DeepSeek API 录制了两次调用。本例把拓扑限制为分压加并联电容，模型只选 R、C 数值 |
| 应用设计 → 运行工具 | 手机生成设计快照。依次调用仿真、布局布线、板级检查，模型只能选择已注册工具 | 模拟器实际执行。四颗元件的位置有固定规则，铜线由本机路由器生成 |
| 失败 → 修复 → 复验 | 将失败版本、指标、实测值和容差发给模型。新设计使旧结果失效；最多两轮，仍失败就保留诊断 | 模拟器离线重放一次真实修复，重跑仿真、布线、检查和导出。版本错配会阻止输出 |
| 导出 | 所有必需结果通过且属于当前版本才开放工程与打样包；保留原始数据供独立复核 | 两个 Android 系统保存操作均已验证。实验记录保留 `UNVERIFIED`，桌面 DRC 和真机状态单独记账 |

后续联调已在同一模拟器上执行。联网版使用单独的包名和 Kotlin Agent，复用离线版的仿真、布线和导出函数。用户输入凭据，模型在线选择参数，程序对当前版本放行。两个用例均限于固定拓扑的 RC 板。[实时调用与参数修复记录](koog-avd/README.md)

### 模型适配与框架选择

首轮联网测试用 DeepSeek。模型提供商、模型 ID 和凭据由 Kotlin 调度器配置。每家适配器负责把同一组 EDA 工具的参数、调用 ID 和结果转换成该服务的格式；思考模式、强制工具选择等参数按模型能力设置。设计版本、修复次数和导出条件由本机程序判断。验证第二家模型时，复用同一份 RC 需求和 330 nF 失败用例，记录实际模型 ID、工具调用及复验结果；达到相同电气指标即可。

截至 2026-12-09，Koog 有 4,691 个 GitHub Star，ADK Kotlin 有 322 个。9 月 11 日至 12 月 9 日，两者分别发布 2 个和 9 个正式版。Koog 在 Kotlin 提供统一的模型调用接口，已在本项目中实测 DeepSeek。ADK Kotlin 作为有 Android OpenAI 兼容模块的备选，尚未集成。[Koog 发布记录](https://github.com/JetBrains/koog/releases) · [Koog 客户端能力表](https://docs.koog.ai/prompts/llm-clients/) · [ADK Kotlin 发布记录](https://github.com/google/adk-kotlin/releases) · [ADK Kotlin 2.0.0 模块](https://github.com/google/adk-kotlin/tree/v2.0.0)

## 选型对比

| 模块与版本 | 许可 | 运行环境、实测边界及判断 |
| --- | --- | --- |
| Kotlin、AndroidX WebKit 1.15.0 | AndroidX 为 Apache-2.0 | **继续。** 本机实测 · 模拟器。WebViewAssetLoader 从 APK 的 HTTPS 本地源加载 JS，模块 Worker 和内嵌 WASM 可用。APK 未声明 INTERNET 权限。Gradle、Node、esbuild、首次下载依赖都在构建机。只实测了文末列出的 WebView 版本。[AndroidX 文档](https://developer.android.com/reference/androidx/webkit/WebViewAssetLoader) |
| tscircuit 0.0.3315 的浏览器 Worker；生成数据自报 @tscircuit/core 0.0.2506；外层包声明 capacity-autorouter 0.0.1165 | MIT | **继续使用固定 Worker。** 本机实测 · 模拟器。启用 `auto-local`，禁用 CDN 和 parts engine。独立打包文件按 SHA-256 锁定；未单独验收新版本 core 的 npm 入口或动态模块加载。[core](https://github.com/tscircuit/core) · [board 路由文档](https://docs.tscircuit.com/elements/board) |
| circuit-json 0.0.567；@tscircuit/checks 0.0.286 | ISC；MIT | **继续。** 本机实测 · 模拟器。把布线后的实际铜段、焊盘中心、层和通孔连通关系与设计脚表核对，并运行铜间距等检查。自写连通检查限于本例的中心落线和直线段；曾有安卓探针通过而原生间距检查失败。[Circuit JSON](https://github.com/tscircuit/circuit-json) · [checks](https://github.com/tscircuit/checks) |
| circuit-json-to-spice 0.0.53 | MIT，发布包内 LICENSE | **缩范围。** 文档与发布源码核查。README 列 R、C、BJT，源码另有 LED、MOSFET 和内嵌子电路分支。通用 LED 与通用 MOS 模型无法代表指定料号；子电路取第一个 .SUBCKT 作入口，按声明脚序生成调用，通过端口映射找节点，缺失映射可能落到 0。厂商方言、包含文件和多个入口未在安卓验证。本轮用从同一快照生成的 R/C 白名单网表。[转换器](https://github.com/tscircuit/circuit-json-to-spice) |
| eecircuit-engine 1.9.0（ngspice WASM） | 封装 MIT；内嵌引擎另有第三方许可 | **继续。** 本机实测 · 模拟器。在本地模块 Worker 运行 DC 扫描及小信号 AC，返回全部采样点。WASM 随模块打入 APK，外部模型和加密模型未测。[EEcircuit-engine](https://github.com/eelab-dev/EEcircuit-engine) |
| 专业版 CLI 4.1.126.e878aa07 和小范围原生写入器 | 官方客户端及器件库依其使用条款 | **继续受控样板。** 模拟器写入，Mac 官方客户端复验。空骨架可按格式文档生成，但从零重建库索引、符号及封装关联的路线尚无整板重开证据。受控样板复用四颗器件的定义和索引，实测从零个电气连线写成完整工程。新增料号、任意角度、多页、多板均待测。[格式与 CLI](https://prodocs.lceda.cn/cn/api/guide/cli.html) |
| circuit-json-to-gerber 0.0.128；JSZip 3.10.1 | MIT；MIT 或 GPL-3.0-or-later | **继续。** 本机实测 · 模拟器。从同一 Circuit JSON 出铜、板框、阻焊、钢网、丝印、钻孔。按原生封装补上阻焊扩展、钢网和丝印几何；直接采用默认焊盘几何会漏掉制造差异。NPTH 分文件另在宿主做了反例。[Gerber 导出器](https://github.com/tscircuit/circuit-json-to-gerber) |
| Gerbonara 1.6.3 | Apache-2.0 | **继续用于桌面复核。** Python 独立解析两套 Gerber 和 Excellon，按对象比对几何、渲染预览。几何比对覆盖项目列出的层，不代替原生电气检查。[Gerbonara 文档](https://gerbolyze.gitlab.io/gerbonara/) |

designElectronics 的移动 Demo 和 KiCad Android 的本机 MCP 可用作输入交互对照。两者到可编辑 .eprj3 的转换均未实测；本轮优先验证直接写入原生工程的风险。[designElectronics](https://github.com/rORrEtboLt/designElectronics) · [KiCad Android](https://github.com/deveshrai/kicad-android)

## RC 验收表

输入为 0–5 V，源阻抗 50 Ω，负载 1 MΩ 纯阻。验收区间为零输入时绝对输出 ≤1 mV，满量程 2.85–3.15 V，截止频率 90–110 Hz，以低频增益下降 3.01 dB 为基准。电源、源电阻和负载均只在仿真测试台；板上 J1 的 1、2、3 脚分别为 IN、GND、OUT。

| 项目 | 结果 | 证据级别 |
| --- | --- | --- |
| DC、AC 标称 | 10 kΩ / 15 kΩ、270 nF；零输入 0 V，满量程 2.97610 V，截止 98.5299 Hz | 本机实测 · 模拟器 ngspice |
| 容差 | 两个 R 各 ±1%、C ±5%，固定源与负载。8 个角点给出 2.95220–2.99991 V、92.9267–104.7646 Hz | 宿主解析计算，未含 X7R 偏压、温漂、寄生或实物测量 |
| 改容值与 AI 修复 | 注入 330 nF 后 DC 保持、截止变为 80.6154 Hz；把实测失败交给模型，选回 270 nF，重新运行得到 98.5299 Hz | 真实 API 录制 + 模拟器离线复验 1 轮 |
| 模型及历史结果失效 | 删除 C1 的必需模型会中止该网表生成。另将真实修复记录的失败版本替换为全零，两份交付 ZIP 均未生成，只有诊断可保存 | 本机实测 · 模拟器。[版本错配反例](logs/stale-replay.json) |
| 板级断线 | 原设计 6 条 PCB trace；去掉其中一条，板级探针报 1 处错误。独立专业版副本删掉 IN 上一段铜线，重开后 DRC 报 2 个断连对象，原理图脚表保持一致 | 本机实测 · 模拟器和 Mac。[断线日志](logs/edited-copy.json) |
| 可编辑性及网络 | 独立解压，官方专业版关闭并重开。原理图加文字、PCB 删线均能保存并在再次打开后读回。4 个位号、9 个物理脚、3 个网络，设计、原理图、PCB 三方分组完全一致 | 本机实测 · Mac。[脚表差异](logs/comparison.json) |
| 原生规则 | 首版 2 处铜间距为 5.8 mil、5.5 mil，小于所用原生规则的 6 mil；调整路由间距至 0.30 mm 后重新布线，最终 DRC 返回空列表。格式检查零错误，原理图有 1 条缺省 CANVAS 警告 | 本机实测 · Mac。[首版 DRC](logs/first-drc.json) · [最终 DRC](logs/drc.json) · [格式日志](logs/schema.json) |
| 打样文件 | 24 × 16 mm 板框、双面铜、双面阻焊、顶层钢网及 3 个 PTH 与专业版几何对照通过；最大被测坐标差 0.0000065 mm。顶层丝印使用不同字体和圆弧离散方式，预览留存。板上无 NPTH、无过孔 | 本机实测 · Mac 独立解析。[CAM 对比](logs/cam.json) · [安卓预览](p0/安卓出图预览.svg) · [专业版预览](p0/专业版出图预览.svg) |
| 真机与硬件 | Android 17 / API 37、WebView 145.0.7632.218 的 arm64 模拟器已通过离线及联网用例。真实手机、焊接测量均未测 | 待测 |

专业版的 3 组脚分别为 `{J1.1,R1.1}`、`{J1.2,R2.2,C1.2}`、`{J1.3,R1.2,R2.1,C1.1}`。编号顺序和自动网络名不会影响比较。仿真临时激励和 1 MΩ 负载均未出现在原理图、PCB 的器件列表里。[原理图网表](logs/schematic-netlist.json) · [PCB 网表](logs/pcb-netlist.json)

## 器件与下一轮

| 位号 | 料号、型号及额定值 | 符号、封装及模型 |
| --- | --- | --- |
| R1、R2 | C25804 / 0603WAF1002T5E，C22809 / 0603WAF1502T5E；10 kΩ、15 kΩ，均为 ±1%、100 mW、75 V | 对应电阻符号与 0603 双焊盘，1→1、2→2；SPICE 原生 R |
| C1 | C3872443 / CC0805JRX7R7BB274，270 nF、±5%、16 V、X7R | 无极性电容符号、0805，1→1、2→2；SPICE 原生 C。330 nF 是同封装的仿真扰动，未列为可导出物料 |
| J1 | C49257 / 2.54-1*3P针，1×3、2.54 mm、3 A | 三针符号、带镀孔封装，1→1、2→2、3→3；连接边界，测试台在对应电气节点激励与测量 |

1. 在一台真实手机上分别运行离线和 Koog 联网用例，记录机型、WebView、系统保存和同一套独立桌面验收。第二家模型复用 RC 用例验证工具调用与修复。
2. 真机 P0 通过后才增 LED 和 MOSFET 两例。LED 锁定料号、极性与 I–V 模型，检查约 3 mA 和电阻功耗。MOSFET 先核对数据表在适用栅压下的导通规格及厂商模型 D/G/S 脚序，再测 3.3 V 驱动时的压降和关断漏电。每例独立重开、比脚、跑原生 DRC。
3. 三例可复现后再做交互 UI。主办方报名立项和提交截止为 **2027-02-12**。报名前完成官方 CLI Skill 的指定练习；本次 RC 操作属于自建实验。正式公开交付准备中文 README、目标验收表、三个可运行案例、含异常处理的演示、至少一家实测模型及复现方法，并保留真实连续的提交记录。[主办方规则](https://oshwhub.com/activities/ai-hardware-tool-ecosystem)
