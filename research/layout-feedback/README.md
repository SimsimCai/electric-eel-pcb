# 电鳗 beta.2 · 在手机上重排、重布与择优

安装 [Android 预览版](https://github.com/SimsimCai/electric-eel-pcb/releases/tag/v0.1.0-beta.2)，点「挑战 100 位号 → 离线重算样板 → 布局对比」。下图来自模拟器上的独立样板。所有结果均为本地重算，无模型调用。

<img src="selection.png" width="320" alt="手机中对照原版、接口对齐与接口朝内的实测结果">

## 三次完整复算

每组跨度取该组最远两个输出脚中心的直线距离。线长按顶层和底层的连续走线段累加，不计过孔垂直距离。表中时间为一次模拟器测量，包含原版及候选布线、板检与选择，不含电气复测和原生复核。

| 输入与报告 | 最大跨度 mm | 各组跨度均值 mm | 总线长 mm | 过孔 | 择优耗时 | 归档 |
|---|---:|---:|---:|---:|---:|---|
| [百炼方案 100 件](bailian/acceptance.md) | 119.62 → 19.93 | 101.84 → 19.93 | 3947.04 → 3836.90 | 247 → 245 | 1519 ms | [ZIP](bailian/run.zip) · [JSON](bailian/acceptance.json) |
| [独立样板 100 件](independent/acceptance.md) | 110.00 → 19.93 | 92.48 → 19.93 | 3979.01 → 3545.70 | 247 → 245 | 1589 ms | [ZIP](independent/run.zip) · [JSON](independent/acceptance.json) |
| [七路 RC 28 件](rc28/acceptance.md) | 82.97 → 27.02 | 82.97 → 27.02 | 964.46 → 935.94 | 69 → 69 | 669 ms | [ZIP](rc28/run.zip) · [JSON](rc28/acceptance.json) |

两份百位号板沿用[原始设计](../100-avd/README.md)，增加工位分组，保持 128 × 105 mm、32 网和 225 脚。各 75 项测量通过。七路 RC 板将七个输出视为一组，126 × 32 mm、9 网、63 脚，七路均达标。三块板的入选版本均复跑标称仿真和 8 组联合容差，容差结果与同回合原版一致。仿真使用集总电路模型，未提取布线寄生参数。

## 为什么选接口对齐

参考 [DeepPCB](https://arxiv.org/abs/2612.22897) 按任务定义判据、测量和独立复核的方法。以下为电鳗的自定义指标，未运行 DeepPCB 官方任务，也没有官方分数。

1. **固定条件**　保持板框、器件、脚序、网络和原电气要求。测量合同可用 `portGroups` 指定输出分组，`fixedPortNets` 锁住含这些网络的接口初始坐标。指定任意坐标、共享支路的联合移动和禁布区仍待实现。
2. **针对分散的接口重排**　先布原版，测量各网线长和每组跨度。从接口剔除共用网络，沿其余网络找完整支路。按支路大小和实测线长分配行，尝试接口对齐或朝内，再交换行内非接口器件，缩短焊盘间水平总线。独立支路无法完整分组时保留原布局。
3. **逐个复验**　至多两个新方案。每个实际布线的方案都生成制造层并检查间距、开短路和人为断线。违反锁定或未通过检查的方案出局。合格原版的任一组跨度、总线长、过孔数均不得增加。按最大跨度、平均跨度、总线长、过孔数依次择优。平局保留先前版本，全部失败时禁止导出。
4. **展示代价**　百炼版的接口朝内方案走线更短，3688.77 mm，但最大跨度为 35.50 mm，因此选了 19.93 mm 的接口对齐方案。入选版仍有 18 条网比原版长，独立样板有 17 条。具体网络见上表报告。原版与候选的坐标、铜线、板检及版号均保留在回合 ZIP，只有最终版有可编辑工程和制造包。首版工程仍可从[原始归档](../100-avd/README.md)取回，应用内一键回滚待做。

## 独立复核及边界

三份工程均用嘉立创 EDA 专业版 CLI 重开。原生格式、器件身份、三方网表、PCB DRC、编辑保存和断线反测通过。双面铜、双面阻焊、顶层锡膏、板框及钻孔几何最大差 0.00004 mm。各目录的 `comparison.json`、`drc.json`、`cam.json` 是独立复核记录。原始 ZIP 标记 UNVERIFIED，验收脚本结合外部复核后才给出 PASS。

首版排针文字与外框有重叠风险。beta.2 按封装轮廓调整大板位号，三份手机端 Gerber 共 228 个位号，字迹与自身外框沿放置方向的最小间隙约 0.370 mm。本项仅检查这些样例，未证明全部丝印等价。Gerbonara 提示两种钻孔文件都把 G90 放在头部结束符之后，Android 在第 14 行、原生在第 13 行。钻孔位置核对通过，未验证工厂导入。

工位功能标识、极性、去耦与回流、插拔和探针操作空间仍需工程复核。未做实物制造、焊接和测量。本次没有提交订单或付款。

## 复跑

使用[仓库构建说明](../../README.md#安装与运行)中的环境，在仓库根目录执行。前两个命令测试布局选择与导出文字。第三段从归档重新核对摆放、逐网长度、择优、器件、版号和附件。全拒绝、失去断线检出、首选失败回退为测试注入。

```sh
node experiments/p0/verify_channel_candidates.mjs
node experiments/p0/verify_silk.mjs research/layout-feedback/*/run.zip
for caseDir in research/layout-feedback/*/; do
  python3 -B experiments/p0/acceptance_report.py "${caseDir}run.zip" \
    "experiments/android/build/review/$(basename "$caseDir")" --native "$caseDir"
done
```

在已安装开发包的模拟器上，用以下命令运行手机端回归。输出目录需尚未创建。原生独立复核使用 [verify_native.py](../../experiments/p0/verify_native.py) 与 [verify_cam.py](../../experiments/p0/verify_cam.py)，仅在开发验收时需要桌面环境。

```sh
python3 -B experiments/p0/check_guides_avd.py experiments/android/build/ui-layout --hundred
python3 -B experiments/p0/check_scale_avd.py experiments/android/build/seven --public-limit 7
```
