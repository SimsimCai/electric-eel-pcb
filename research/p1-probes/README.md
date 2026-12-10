# P1 独立验证：安卓查料与厂家模型

2026-12-10，AVD 通过 HTTPS 检索到 APK 八项目录以外的真实料号。Android 本地的 ngspice WASM 对红色 LED 和低边 MOSFET 完成五组工作点计算。本次用固定测试台和厂商模型单独验证这些能力。P1 尚未通过聊天首页的 Koog 调度、原生工程重开和 CAM 验收。实体手机、实物、温度及制造容差均待测。[检索来源、覆盖范围与物理脚号](检索.md)

## AVD 工作点

Android 17、API 37、arm64，WebView 145.0.7632.218。使用已安装的无互联网权限 debug APK `lab.rcprobe`，通过其 WebView 调试口传入测试网表，每组新建 APK 随附的 `sim-worker.js`，执行 `.temp 25`、`.op`。供应电压 5 V，串联电阻或负载 1 kΩ。探针读取 `i(vsup)`，电源向电路供电时该值为负。表中电流均取幅值。[Android 五组回执](avd-op.json)

| 电路与工作点 | 仿真值 | 判据 |
| --- | --- | --- |
| 红 LED，正接 | 正向压降 1.84813 V，电流 3.15187 mA，限流电阻耗散 9.934 mW | 满足本次 3 mA ±10% |
| 同一 LED 反接 | 电流约 5 pA | 无法达到目标正向电流 |
| MOSFET，栅压 3.3 V | 导通压降 0.723 mV，负载电流 4.99928 mA | 低于本次压降上限 0.1 V |
| MOSFET，栅压 0 V | 关断负载电流 0.801 nA | 低于本次关断电流上限 1 µA |
| 互换源漏，栅压 0 V | 负载电流 4.454 mA | 违反关断指标，可检出方向错误 |

反接 LED 的结果只用来验证极性；厂商典型模型在反向电压下的输出不代表批量器件漏电上限。电阻功耗按实际电流的平方乘阻值求得。

## 模型来源与方言兼容

- LED 使用 Würth 官方库提交 `1bee3b805fbf84138e07315c862fed2d44d68b33` 中 `sub/WL-SMCW.lib` 的子电路 `0603_150060RS75000`。全文件 SHA-256 为 `99e53e2fcbaa449e23a3b9b381ee6d5ff0e5a6419195c45216057199413f32c2`。提取指定的 `.subckt` 到对应 `.ends`，无需曲线拟合。[原厂模型](https://github.com/WurthElektronik/LTspice-Library/blob/1bee3b805fbf84138e07315c862fed2d44d68b33/sub/WL-SMCW.lib)
- MOSFET 使用 TI 的 SLPM075B ZIP，包内为 `CSD13381F4.lib`，文件头标注模型 Final 2.00。ZIP SHA-256 为 `0ce4852cc3ceb880e47ab21f17305dcc02201b9f090bdaaad1c8080c42655da9`，原始 LIB 为 `1bbce4b6c7e8913df686645366c32b3663d7a8a52b88a4c2be57e1dcaca14414`。[TI 官方下载入口](https://www.ti.com/product/CSD13381F4)
- 原始 TI 文件在项目现用 WASM 中报告 `Undefined parameter [pwidth]` 并停止产出有效数据。针对上述哈希的文件，将 `.param 名 值` 转为 `.param 名=值`、将 BSIM3v3.2 的 PSpice `LEVEL=7` 映射为 ngspice `LEVEL=49`、将 DBD 行的位置参数 `{1/14}` 写为 `area={1/14}`。仅改前两处仍报告 `could not find a valid modelname`。此时包装器可能同时返回 `numPoints=1` 及空测量列。验收还须检查错误列表、指定的电压/电流列和有限数值。三处转换后宿主与 AVD 的端点测量一致。此次比较覆盖上述直流工作点。[宿主起始实验及错误](host-initial.json) · [转换后宿主回执](host-mosfet.json) · [ngspice 模型等级](https://ngspice.sourceforge.io/docs/ngspice-45-manual.pdf)

## 复现方法

拉取上述固定版本模型，核对哈希。每份网表首行为标题，再依次写入 `.temp 25`、以下电路语句、对应型号的完整子电路、`.op`、`.end`。

~~~spice
Vsup vin 0 5
R1 vin a 1k
XD a 0 0603_150060RS75000
~~~

反接组将 `XD a 0` 改为 `XD 0 a`。以下开关分别在 0 V 和 3.3 V 栅压执行。反接组在栅压为 0 V 时将 `XQ d g 0` 改为 `XQ 0 g d`。

~~~spice
Vsup vin 0 5
Vgate g 0 3.3
Rload vin d 1k
XQ d g 0 CSD13381F4
~~~

在已构建的 debug APK 打开离线页并保持前台。通过 Chrome DevTools 的 WebView 检查入口选择 `lab.rcprobe` 的 `appassets.androidplatform.net/assets/index.html`。在该页面的控制台把一份完整网表放入局部变量 `deck`，用以下调用获取节点、电源电流和原始值。每组测试启动一个 Worker。

~~~js
const worker = new Worker("sim-worker.js", {type: "module"})
const timer = setTimeout(() => { worker.terminate(); console.error("仿真超时") }, 20000)
worker.onmessage = ({data}) => {
  clearTimeout(timer)
  worker.terminate()
  if (data.error) throw Error(data.error)
  console.table(data.runs[0].data)
}
worker.postMessage([deck])
~~~

## 上轮失败项回归

用当前仓库的 `catalogDesign` 重放真实模型提交的四组 RC 参数。原八颗双输出设计获接收；另一回合的三次提交依次因 J1.3 上的悬空网、接口缺失 out1、试图放置十颗器件而被拒绝。这次回归验证图校验器，原始 AVD 拦截回执同时保留了两次修复用尽后没有工程包的证据。新增两类器件的自动接线、丝印避让、完整原生 DRC 与独立打样输出仍待集成复验。[本次回归](rc-regression.json) · [上轮完整拒绝回执](../catalog-avd/blocked-eight-part-limit.zip)
