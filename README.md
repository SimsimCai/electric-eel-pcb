# 电鳗 · 在 Android 上设计和验证电路

用一句话描述电路。模型查料、选择拓扑和连线，电鳗在手机上运行 ngspice、布线并核对铜层连接。通过后可导出嘉立创 EDA 专业版可编辑工程和 Gerber＋Excellon 打样包。无需桌面客户端。

**[下载 Android 通用版 · 8.73 MB](https://github.com/SimsimCai/electric-eel-pcb/releases/download/v0.1.0-beta.3/ElectricEel-v0.1.0-beta.3-universal.apk)**　·　[发布说明与 SHA-256](https://github.com/SimsimCai/electric-eel-pcb/releases/tag/v0.1.0-beta.3)　·　[19 秒离线演示（首版）](research/100-avd/demo-offline.mp4)　·　[布局复验](research/layout-feedback/README.md)　·　[产品计划](ROADMAP.md)

支持 Android 8.0 及以上。beta.3 保留离线仿真和布线，安装包比 beta.2 小 51.23%。只需下载一个通用 APK。已在 API 37 ARM64 模拟器验证覆盖升级，实体手机、ARMv7 和实板功能待测。

## 第一次体验

1. **无需 Key**　打开「挑战 100 位号 → 离线重算样板」，或选择「三路滤波」「五接口监测」。手机从归档输入重新仿真、布线和出板。
2. **查看结果**　百位号板可点「布局对比」查看原版、重布后的线长、过孔和取舍。点「接线与调试」查看表笔位置、对照仿真值并保存说明书。用「工程 ZIP」保存可编辑工程，用「打样 ZIP」保存制造文件。
3. **现场改题**　在「模型设置」中选择服务并输入自己的 Key。在首页输入需求，或点「挑战 100 位号 → 开始设计」。联网调用可能计费，模型方案和结果会变化。

![预览版在模拟器上的首页、离线百位号板和接线指南](research/100-avd/preview.jpg)

图中为首版离线样板重算，底栏显示当前模型选择。此次未调用 Agent Plan。

**beta.2 增加自动重排和重布。** 手机用相同器件和网表试排独立支路，保留原版，按组内接口距离、走线和过孔择优。两份百位号输入的最大组内跨度分别从 119.62 和 110.00 mm 降至 19.93 mm，过孔从 247 降至 245。详见[三块板的验收记录与限制](research/layout-feedback/README.md)。已下载首版的用户请重新计算并导出，旧工程不会自动改变。

## 100 位号板做到了什么

首页可选 **挑战 100 位号**。同一信号源连接五个工位，每个工位包括两档低通、指示与去耦、交流耦合和带通。应用在模型选料前冻结 [75 项测量指标、25 个接口及总件数](experiments/p0/monitor-100.json)。模型按功能分组提交物理引脚网络。系统对整板进行仿真，标称通过后再检查 8 组联合容差角。这些组合没有穷举每颗元件独立变化的情况。

百炼的一次实时设计完成 100 个实物位号，含 25 个接口、40 颗电阻、30 颗电容和 5 个 LED。75 项指标全部通过，嘉立创专业版独立重开后 PCB DRC 为 0。此前失败回合保留在[测试记录](research/100-avd/benchmark.json)。离线样板来自另一份独立设计。

[百炼工程验收报告](research/100-avd/verification/acceptance.md) · [机器可读记录](research/100-avd/verification/acceptance.json) · [布局对比](research/100-avd/README.md#工程使用与布局) · [原始回合](research/100-avd/bailian-live.zip)

点「换料复验」可保留原版，在电鳗历史工程中换用同值同焊盘的电容。点「接线与调试」可选测点、输入实测直流电压并保存离线说明书。识图前先选择视觉模型，图片经预览确认才会上传，识别结果需再次核对。

例如，“让一个 3.3 V 控制脚打开 5 V、1 kΩ 的负载，打开时亮一颗约 3 mA 的红灯”。这次实际使用了五个元件：排针、MOSFET、红灯、负载电阻和限流电阻。模拟器里模型首次接反了灯，收到工作点测量后纠正接线。灯电流达到 3.151 mA，负载电流达到 4.999 mA。[可编辑工程](research/general-avd/mixed.eprj3.zip) · [打样包](research/general-avd/mixed-gerber.zip) · [运行与验收](research/general-avd/README.md)

## 能做什么

| 在聊天里描述用途 | 可以检查什么 |
| --- | --- |
| 给一个 5 V 设备加红色工作指示灯 | 灯的极性、电流、电阻功耗 |
| 让控制器的 3.3 V 信号控制 5 V 小电流电阻负载 | 导通压降、关断漏电、GPIO 倒灌 |
| 给同一个开关加状态灯 | 开关和灯在两个工作状态的电流；负载通电、指示灯接反也会被发现 |
| 把一根 0–5 V 信号线分成三路约 0–3 V 的平滑输出 | 每路的电压、滤波截止频率和八组联合容差；三个接口均计入用量 |

每块双层板最多 **100 个实物位号，含接口**。20 件以内沿用原布线器，大板使用双层通道布线，目前不支持细间距 MOSFET 大板。可选目录含 12 个已核过的料号，同种料可多次使用。商城能返回更多候选，进入设计还需要匹配符号、封装、物理脚号和适用模型。默认使用直流电压和交流增益测量，旧例的截止频率及特定工作点另有专用台架。[器件目录](experiments/p0/page/catalog.json) · [20 位号历史案例](research/20-avd/README.md)

## 模型与数据

| 服务 | 当前验证范围 |
| --- | --- |
| 百炼北京、OpenAI、DeepSeek | 同一调试版、同一道固定指标高通题均成功导出。百位号实时成功回合来自百炼 |
| 火山方舟 Agent Plan | 实验选项，已离线核对端点与工具请求格式，未验证真实套餐调用 |
| Claude | 提供兼容入口，未完成联网设计验证 |

在应用「模型设置」填写密钥，仅本次启动有效。联网时需求、历史设计上下文和工具反馈会发送给所选模型服务。图像上传前需要确认。公开 APK 不附带任何个人凭据。

**火山方舟 Agent Plan**　选择同名服务，填写[专属 Key](https://docs.volcengine.com/docs/ark/agent-plan-personal-other-tools?lang=zh)，默认模型 `ark-code-latest`。请先确认套餐对电鳗的支持，按[使用条款](https://docs.volcengine.com/docs/ark/subscription-package-service-terms-conditions?lang=zh)限本人前台交互。未获官方兼容性确认。该入口不参加自动评测，不使用普通方舟 Key，不自动切换到按量 API。

## 从源码构建

已测环境为 Android 17 / API 37 arm64 AVD、WebView 145、Android Studio 随附的 JetBrains Runtime 25.0.3 与 Gradle 9.3.1。项目使用系统 Gradle。构建时需要网络取得已锁版本的依赖和校验过的厂家模型。以下命令在仓库根目录执行。[环境和工具安装说明](research/复现.md)

~~~sh
pnpm --dir experiments/p0 install --ignore-scripts --config.auto-install-peers=false --config.node-linker=hoisted --frozen-lockfile
node experiments/p0/bundle.mjs
gradle -p experiments/android assembleOnline assembleDebug
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/debug/RcOfflineProbe-debug.apk
adb -s emulator-5554 shell am start -n lab.rcprobe.online/lab.rcprobe.LiveActivity
~~~

以上命令生成供测试脚本使用的调试包。构建精简版时，先执行上面的资源打包，再运行以下命令。R8 在本次构建中需要提高 Gradle 堆上限。预览版关闭调试，应用 ID 为 `lab.rcprobe.preview`，可与调试版并存。分发前需要签名，覆盖升级需要与原安装包使用相同的签名证书。

```sh
gradle -p experiments/android -Dorg.gradle.jvmargs=-Xmx3g --max-workers=3 -PeelPreview=true assembleOnline
python3 -B experiments/p0/verify_universal.py experiments/android/build/outputs/apk/online/RcOfflineProbe-online-unsigned.apk
```

校验脚本检查资源摘要和 ABI 文件，并从包内资源还原完整的 EEcircuit 和 tscircuit Worker 与锁定版本比对。已发布 APK 的签名、实测范围和包体对比见[更新日志](CHANGELOG.md)。

测试脚本分别读取 `DASHSCOPE_API_KEY`、`OPENAI_API_KEY`、`DEEPSEEK_API_KEY` 或 `ANTHROPIC_API_KEY`。选填立创商城 Key 可查询元件和比较两版 BOM 成本。元件估价不含 PCB 加工、贴片或运费。

**PCB 报价与下单** 在应用内打开[嘉立创官方移动页](https://m.jlc.com/pcbm/?pcb_source=pc2mobile&clientType=WEB)。导出或进入报价页前核对仿真、板检、工程、制造包和已有报价的 BOM。页面内手动填写工艺和数量，上传本版 Gerber 须另外确认。已测未登录时按尺寸和工艺实时试算。登录、文件上传、绑定制造包的最终报价、订单与支付均未验证。[嘉立创开放平台](https://www.jlc.com/portal/q7i64392.html)的 PCB 接口需要业务审核，当前未接入。

## 可运行的验收案例

下列脚本在 AVD 上运行应用。自由文本从聊天首页输入，固定高通指标通过调试入口传入，百位号挑战从首页按钮启动。每次选一个尚未存在的输出目录，脚本以隐藏输入读取所需凭据。使用 `--cost` 时需要已开通官方查料的商城 Key。

| 案例 | 从仓库根目录运行 | 预期结果 |
| --- | --- | --- |
| 100 位号挑战 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-100 --provider bailian --hundred` | 保存真实模型回执，逐项核对冻结指标、容差和导出状态 |
| 无密钥 100 位号 | `python3 experiments/p0/check_guides_avd.py /tmp/eel-demo --hundred` | 本地重算独立样板、导出、打开调试指南 |
| 同题高通 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-fixed --provider openai --measurements frozen` | 固定验收上下限，从选料开始。可换用另两家模型和新目录 |
| 离线换料和测量 | `python3 experiments/p0/check_guides_avd.py /tmp/eel-guides` | 三路板换料受阻，五接口板换料通过，模拟偏高读数定位 D1 |
| 红色指示灯 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-led --active led` | 灯电流 2.7–3.3 mA |
| 低边开关 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-switch --active mosfet` | 负载约 5 mA，导通压降 ≤0.1 V，关断漏电和 GPIO 倒灌 ≤1 µA |
| 带状态灯的开关 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-indicator --active switch_led --cost` | 两条支路一起开关；核对官方搜索命中和每个 BOM 位号 |
| 三路信号调理 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-three --catalog --three-channels --cost` | 三路约 3 V，截止分别为 100、80、100 Hz，各允许 ±10% |
| 五路信号调理 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-five --twenty filter` | 20 个位号，五路约 3 V、100 Hz，各有三针接口 |
| 五接口混合监测板 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-mixed20 --twenty mixed --cost` | 三路滤波输出、两路真实红灯，检查十项读数及实际 BOM |
| 高通隔直 | `python3 experiments/p0/check_chat_avd.py /tmp/eel-highpass --measurements free` | 直流输出绝对值 ≤1 mV，10 Hz 增益 ≤0.12，1 kHz 增益 ≥0.95 |

联网模型重新生成时可能选不同方案，最多两次修复。归档的工具输入可以在飞行模式重放。[固定输入与独立重开步骤](research/general-avd/README.md) · [原始三例及参考输出](research/p1-avd/README.md)

## 参赛材料

AI Agent 赛道。主题为 **#嘉立创EDA AI生态热身赛**。[当前验收表与复现步骤](research/100-avd/README.md) · [故障注入结果](research/100-avd/faults.json)

历史资料保留原测试日期和范围。[旧版验收表](research/general-avd/验收表.md) · [旧版录屏](research/general-avd/demo.mp4) · [旧版视频简介](research/general-avd/视频简介.md) · [早期手机打样调研](research/general-avd/手机下单.md)
