# 电鳗 · 2026-12-23 产品验收

**体验路径**　安装调试签名的电鳗 APK，在首页点「挑战 100 位号 → 离线重算样板」。等待本机仿真和布线，点「接线与调试」查看测点，或保存工程和打样包。联网模式先在「模型设置」填写本次会话的凭据，再点「开始设计」。联网模型可能失败，失败时查看未通过的指标，已有百位号测量的回合可从历史继续修复。

[19 秒模拟器录屏](demo-offline.mp4)展示无 Key 重算。以下[实时设计报告](verification/acceptance.md)和[机器记录](verification/acceptance.json)来自另一份百炼设计。工程验收报告由开发端脚本生成。用户在 Android 上设计和导出无需安装桌面 EDA。

## 100 个实物位号

| 阶段 | 本轮证据与结论 |
| --- | --- |
| 出题 | 五工位共用 5 V 输入，包含两档低通、红灯与去耦、交流耦合和带通。模型选料前冻结[测量点、阈值、接口和总数](../../experiments/p0/monitor-100.json)，不给网表或布局。相同功能可以分组重复，按实际焊装位号计数。 |
| 模型 | [百炼实时回合](bailian-live.zip)返回 qwen3.7-plus。依次查料、提交分组网表和请求导出。本回合首份网表通过，到导出请求为 187.516 秒。此前三次百炼尝试均未导出，部分版本的 OpenAI 和 DeepSeek 也未通过百位号任务。 |
| 电路 | 25 个三针接口、40 个电阻、30 个电容和 5 个红灯。ngspice 标称 75/75，8 组联合容差均通过。逐个移除 75 颗非接口器件并忽略总数，每次至少一项电气指标失败。容差未穷举各器件的独立变化。 |
| PCB | 双层 128 × 105 mm，32 网，225 脚，247 过孔。实际铜层连通与板检错误均为 0。移除一条走线检出 8 项错误。 |
| 独立复核 | 嘉立创专业版 CLI 在副本上重开工程。原理图、PCB、目标网表及器件身份一致，原生 DRC 为 0，编辑可保存，断线反测检出故障。原回合标记 UNVERIFIED 保留，后续独立复核见 [checks.json](checks.json)。 |
| 导出 | 可编辑 .eprj3 工程 ZIP 和 10 个 Gerber / Excellon 文件。Gerbonara 对照原生导出，双面铜、双面阻焊、顶层锡膏、板框和钻孔七项最大差 0.00004 mm。两份钻孔文件均出现 G90 头部顺序警告。顶层丝印的笔画数不同，需目检。 |
| 复算 | [独立样板](independent-replay.zip)来自另一个仅获题目与器件资料的设计任务。最终引擎分别重算两份输入，原生工程内容和读数保持一致，制造文件仅生成时间不同。[版号映射](recomputed.json)记录了引擎变更造成的摘要变化。 |
| 实物 | 尚未在实体手机验证，未生产、焊接或做台架测量。API 37 模拟器上的 5 V 手工输入仅用于检查诊断提示。 |

## 工程使用与布局

参考 [DeepPCB 论文](https://arxiv.org/abs/2612.22897)按任务定义检查项的方法。本表是电鳗五工位板的专项评估，未运行其 14 道 KiCad 任务，不计官方得分。用 `node experiments/p0/verify_layout.mjs` 读取两份原始归档，可重建[逐工位数据](layout.json)。

| 检查项 | 百炼实时设计 | 独立样板 |
| --- | ---: | ---: |
| 接口脚序与冻结要求相符 | 25/25 | 25/25 |
| 同一工位的接口跨几排 | 5 | 2 |
| 工位内最远两个输出脚的距离，五组均值 | 101.84 mm | 92.48 mm |
| 最分散工位的跨度 | 119.62 mm | 110.00 mm |
| 走线中心线总长，忽略垂直孔深 | 3947.04 mm | 3979.01 mm |
| 过孔 | 247 | 247 |
| 丝印文本中独立位号 / 其他文字 | 100 / 0 | 100 / 0 |

工位跨度按各组五个 J*.3 的最大平面直线距离计算。独立样板的接口更集中，总走线长 31.97 mm。原题未要求工位集中，现把它作为优化目标。过孔数量只作对照。百炼版的 hp3 网络连接 J18.3、C18.2 和 R28.1，独立样板的编号不同。功能标识、极性、插拔净空、探针可达性、回流路径和去耦距离仍需复核。

## 同版同题

高通隔直的源阻抗 50 Ω，负载 1 MΩ，直流 5 V。固定输出绝对值 ≤1 mV、10 Hz 增益 ≤0.12、1 kHz 增益 ≥0.95。每家各跑一次，均用同一调试 APK、目录和测试台。调试包摘要见基准记录，公开预览版另行构建签名。时间截至模型发出导出请求，未含最终布线及写盘。未取得账单成本，未做无工具对照。

| 回执模型 | 首次仿真 | 修复次数 | 最终仿真 | 板检错误 | 用时 |
| --- | ---: | ---: | ---: | ---: | ---: |
| deepseek-flash | 2/3 | 1 | 3/3 | 0 | 5.259 s |
| gpt-6-luna | 3/3 | 0 | 3/3 | 0 | 20.327 s |
| qwen3.7-plus | 3/3 | 0 | 3/3 | 0 | 59.091 s |

三家最终版号相同，直流 0 V，两处增益 0.06209 和 0.98249。独立复核重开其中一份工程。首轮 2/3、修复后 3/3 仅描述这三次测试。[基准记录](benchmark.json)另列开发期间自由文本和百位号调用。自由文本曾出现错误的节点、悬空引脚和额外添加的上限。OpenAI 有一版满足读数并导出，但测量计划与原题不完全一致，严格验收失败。普通聊天仍需核对模型提取的需求。Claude、豆包与本轮商城实时报价未完成实测。

## 风险拦截与改版

- [五项单故障注入](faults.json)覆盖 LED 反接、容差越限、封装脚数不符、铜线开路与跨网短路。检出 5/5，正常对照 10 次，误拦 0 次。使用应用的仿真与板检逻辑。
- [报价校验探针](../../experiments/p0/BoardOrderProbe.kt)对 7 份存档各运行 11 个反例，均按预期原因拒绝。模拟器中破坏打样包后，手动导出工程、打样包及进入报价均[遭拦截](blocked.png)，复原后恢复正常。
- 电鳗历史工程支持同值同焊盘 C2 换料。三路板 256/512 组超限，保留原版。五接口板从 C597414 换为 C599915，8 组均通过，原生文件仅变更器件身份，板框、接口、走线和其余网络保留。反向替换恢复原工程内容。任意外部 .eprj3 导入改版尚未实现。
- 已核验 12 个料号。大板采用双层通道布线，尚不适合细间距 MOSFET。小板保留 tscircuit 0.0.3315，试验 0.0.3386 未解决 28 位号压力例。Gerber 导出升级至 0.0.132，通过三块板的丝印锚点回归。

## 报价与订单

在离线样板的应用内[官方移动页](https://m.jlc.com/pcbm/?pcb_source=pc2mobile&clientType=WEB)手动输入 128 × 105 mm、双层 FR-4、1.6 mm、5 片。未登录[试算合计 ¥66.29](quote.png)，板费 ¥36.29、工程费 ¥20、品质赔付费 ¥10，快递费未显示。页面未取得制造文件，价格未绑定本版 Gerber。选择本版制造包需要另行确认。本轮未登录、上传、下单或付款。待取得[嘉立创开放平台](https://www.jlc.com/portal/q7i64392.html)相应权限后再验证接口报价和用户明确确认后的订单回执。

## 复现

按[安装说明](../../README.md#安装与运行)准备 Android 和已锁版本的依赖。以下命令从仓库根目录运行，使用新的临时目录。联网测试会使用对应模型服务。独立复核另需已配置的 lceda-pro 和含 Gerbonara 1.6.3 的 Python 环境。

~~~sh
run=$(mktemp -d)
python3 -B experiments/p0/check_guides_avd.py "$run/demo" --hundred
python3 -B experiments/p0/check_guides_avd.py "$run/swap"
node experiments/p0/verify_substitution.mjs
node experiments/p0/verify_faults.mjs
node experiments/p0/verify_silk.mjs
for service in deepseek openai bailian; do
  python3 -B experiments/p0/check_chat_avd.py "$run/$service" --provider "$service" --measurements frozen
done
archive=research/100-avd/bailian-live.zip
python3 -B experiments/p0/verify_native.py "$archive" "$run/native"
unzip -p "$archive" '*/RC-P0-gerber.zip' > "$run/gerber.zip"
python3 -B experiments/p0/verify_cam.py "$run/gerber.zip" "$run/native/native-cam.zip" > "$run/native/cam.json"
node experiments/p0/verify_utility.mjs "$archive" > "$run/utility.json"
python3 -B experiments/p0/acceptance_report.py "$archive" "$run/report" --native "$run/native" --utility "$run/utility.json"
~~~
