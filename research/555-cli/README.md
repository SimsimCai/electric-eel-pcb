# 官方 CLI 练习 · 555 充电呼吸灯

2026-12-10 在 macOS 27.2.1（arm64，26B131）用嘉立创 EDA 专业版 4.1.126.e878aa07 完成。练习取自主办方的入门提示词。开发时先查官方器件库，报名提交后补齐练习板和复验记录。这里记录桌面 CLI 的能力；安卓聊天画板的证据见项目验收表。[活动原文](https://activity.jlc-bbs.com/activity-detail/26120400562) · [项目验收表](../general-avd/验收表.md)

| 文件 | 用法 |
| --- | --- |
| [可编辑工程](Eel-555.eprj3.zip) | 解压整个目录，用专业版打开根目录的 `Eel-555.eprj3`。原理图和 PCB 分别在 `sch/`、`pcb/`。 |
| [裸板制造包](Eel-555-Gerber.zip) | 包含两层铜、板框、阻焊、丝印、顶层锡膏及独立的 PTH、NPTH 钻孔。PTH 已含过孔与金属化槽。 |
| [BOM](BOM.csv) | 按商城料号合并，含封装、用量与位号。外接电池不计入板载 BOM。 |
| [验收数值](results.json) · [原始日志与波形](evidence.zip) | 原生双方网表、DRC、飞线、负例、格式报告、SPICE 网表及可用表格软件打开的瞬态数据。 |

## 电路和测量范围

J1 为 5 V USB-C 输入，CC1、CC2 各接一只 5.1 kΩ 下拉。U1 为 MCP73831T-2ACI/OT，R3 为 10 kΩ，恒流阶段的标称设定约 100 mA，充电终止电压标称 4.2 V。J2 的 1 脚接电池正极，2 脚接负极，选用允许以 100 mA 充电的单节带保护锂电池。插入 USB 时 Q1 关断灯电源，拔出 USB 后由电池供灯。充电芯片选型、引脚及设定值依据数据手册核对。充电曲线、温升、终止行为和电池保护均待实物验证。[Microchip MCP73831](https://www.microchip.com/en-us/product/MCP73831)

TLC555 的 TRIG 与 THRES 同接定时电容，输出经 100 kΩ 电阻给 22 µF 电容往返充放电。另一组 47 kΩ 与 10 µF 平滑输出，控制 BSS138。330 Ω 源极电阻限制 LED 电流。仿真从重开后的原理图网表取引脚，使用 Würth 对应料号的 LED 子电路，TLC555 使用带迟滞的行为模型，两只 MOS 使用标称简化模型。电池作为测量台理想电压源；U1 未建充电动态模型。计时采用标称电容量，实际亮度曲线与 MLCC 偏压、器件离散性有关。[TI TLC555 阈值说明](https://www.ti.com/product/TLC555) · [Würth 模型库](https://github.com/WurthElektronik/LTspice-Library)

## 验收结果

| 检查 | 实测结果 |
| --- | --- |
| 解压重开、编辑 | 新目录打开工程，原理图及 PCB 的格式校验均为 0 错误。副本原理图增加文字、PCB 删除走线后关闭，再打开均保留编辑。 |
| 网络与映射 | 20 个位号、16 个商城料号、65 个物理脚号、13 个已连接网络。8 个有意悬空的脚单独核对，含 USB 数据脚、STAT 和 DISCH。设计表、原理图和 PCB 差异为 0。 |
| 板级与负例 | 最终工程原生 DRC 为 0，飞线为 0。负例删除 CC1 的 4 段铜线，重开后出现 3 条飞线和 CC1 连接错误，原理图接线保持一致。[历次布局和间距修正](iterations.json) |
| 独立 CAM | Gerbonara 1.6.3 核对 46 × 32 mm 闭合板框、上下层 205 段铜线的两端与线宽，误差上限为 0.01 mm。23 个过孔、2 个电池座孔、4 个 USB 外壳金属化槽及 2 个非金属化定位孔全部对上。 |
| 仿真 | 本地 ngspice 45.2（eecircuit-engine 1.9.0）每组运行 18 秒。去启动段后，3.0、3.7、4.2 V 三档各核对 3 个完整周期。3.7 V 电池加 5 V USB 时，灯支路峰值低于 1 µA。 |

| 电池电压 | LED 峰值 | 周期 | 渐亮 10–90% | 渐暗 90–10% |
| --- | ---: | ---: | ---: | ---: |
| 3.0 V | 3.26 mA | 3.05 s | 0.59 s | 0.23 s |
| 3.7 V | 5.18 mA | 3.05 s | 0.68 s | 0.31 s |
| 4.2 V | 6.57 mA | 3.05 s | 0.72 s | 0.36 s |

原生格式校验报告对原理图页使用客户端默认画布给出一个警告。两处跨文件引用给出信息提示，重开时已通过实际页面与 PCB 的网表验证。Gerbonara 对两份钻孔文件中位于表头之后的 `G90` 发出提示，读取的孔位分别与原生板图对上。全流程仅做软件验证。

## 复现

以下命令从仓库根目录运行。本次环境还包括 Node 24.22.3、Python 3.12.13。专业版须已安装、CLI 可连接并能查询公开器件库。复用仓库已有的依赖与厂商模型打包步骤。已有 Gerbonara 1.6.3 虚拟环境时，直接将其 Python 路径赋给 `CAM_PY` 即可。[项目环境说明](../复现.md)

```sh
lceda-pro doctor
(cd experiments/p0 && pnpm install --frozen-lockfile && node bundle.mjs)
WORK=$(mktemp -d)
python3 -m venv "$WORK/cam-env"
"$WORK/cam-env/bin/pip" install 'gerbonara==1.6.3'
CAM_PY="$WORK/cam-env/bin/python"
LAB=research/555-cli
```

**直接复核已交付的工程**。两次解压各自独立，断线试验只修改第二份。在 `good/` 查看原生 DRC、网表、飞线和仿真日志，在 `cut/` 查看断线结果。

```sh
mkdir -p "$WORK/good/project" "$WORK/cut/project"
unzip -q "$LAB/Eel-555.eprj3.zip" -d "$WORK/good/project"
unzip -q "$LAB/Eel-555.eprj3.zip" -d "$WORK/cut/project"
python3 "$LAB/build.py" audit "$WORK/good"
node "$LAB/transient.mjs" "$WORK/good"
python3 "$LAB/build.py" cut "$WORK/cut"
python3 "$LAB/build.py" audit "$WORK/cut"
mkdir "$WORK/reference"
cp "$LAB/Eel-555.eprj3.zip" "$WORK/reference/"
unzip -q "$LAB/evidence.zip" 'build/*' -d "$WORK/reference/"
cp "$WORK/reference/build/"*.json "$WORK/reference/"
"$CAM_PY" "$LAB/verify.py" "$WORK/reference" "$WORK/good" "$WORK/cut" "$WORK/verified"
```

**从器件表重新生成**。第一步移除既有 CLI 骨架中的四个样板器件。随后按官方符号的物理脚号接线，同步到 PCB，固定 VBUS 布线，再由原生路由器处理其余网络。打包时补齐客户端格式校验需要的视图默认值，并将默认页指向项目内实际页面。

```sh
for step in init sch place route pack; do
  python3 "$LAB/build.py" "$step" "$WORK/new" || exit 1
done
```

要验收新生成的板，将上一段直接复核命令里的工程 ZIP 改为 `$WORK/new/Eel-555.eprj3.zip`，对两个新建的空目录分别解压，在 `verify.py` 的第一个路径参数传入 `$WORK/new`。路由器每次可能生成不同走线；以当次重开、DRC、飞线、波形和 CAM 核对结果为准。检查脚本遇到失败会以非零状态退出。
