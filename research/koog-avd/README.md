# Koog 在 Android 模拟器上调用模型画 RC 板

2026-12-09，Android 17（API 37、arm64-v8a）和 WebView 145.0.7632.218 上完成了两次实时闭环。Koog 在 AVD 中通过 HTTPS 请求 DeepSeek，收到模型返回的工具调用后，执行 APK 内的仿真、布线、板级检查和导出。宿主上的 Python 脚本负责启动、注入本轮配置和取回证据；关掉脚本也可从应用界面输入需求和凭据。

[可编辑工程 ZIP](repair/RC-P0.eprj3.zip) · [Gerber 和 Excellon ZIP](repair/RC-P0-gerber.zip) · [修复运行的完整记录](repair/evidence.zip) · [文件指纹](artifacts.json)

| 实验 | 模型与工具实际行为 | 独立复验 |
| --- | --- | --- |
| 正常 | 模型首轮选 10 kΩ、15 kΩ、270 nF。Koog 执行仿真，0 V 输入时输出 0 V，5 V 时输出 2.97610 V，截止 98.5299 Hz。模型随后返回相同版本的导出调用，共 2 次工具调用 | 原生 DRC 零错误，9 个物理脚的三方网络分组相同，编辑保存重开成功。[模型回执](normal/report.json) · [专业版结果](normal/comparison.json) |
| 数值修复 | 本例仅在首轮限定使用 330 nF，实际仿真为 80.6154 Hz。模型收到量纲、目标范围和实测值后保留电阻，改用 270 nF。复测 98.5299 Hz，再调用布线导出，共 3 次工具调用 | 工程及打样 ZIP 已走系统保存选择器，和同次证据包逐字节相等。专业版复验、删线反例和独立 CAM 几何对照通过。[模型回执](repair/report.json) · [原生复验](repair/comparison.json) · [CAM 对照](repair/cam.json) |
| 两轮修复耗尽 | 调整工具反馈前的一次真实运行中，模型改动了本已达标的分压电阻。三次候选均未通过。程序返回 `Two repairs exhausted`，诊断包中工程和打样 ZIP 数量均为零 | 保留失败回执及原始诊断，可检查每个版本的 DC、AC 与调用参数。[失败回执](repair-limit.json) · [失败诊断包](repair-limit-evidence.zip) |
| 离线对照 | 同一源码另编译无 INTERNET 权限的 debug 版。恢复 AVD 飞行模式、关闭 Wi-Fi，固定调用回放通过，最终设计与在线用例相同 | [离线运行记录](offline-regression.json) |

正常和修复用例最终都达到设计版本 `636352ecc9b51b14256bd1316f95cb222e1f2c5463c4a9600613aff6e7c0220a`。Gerber 与专业版另行导出的制造文件核对了板框、铜层、阻焊、顶层钢网和 3 个镀孔，顶层丝印字体存在差异。真机、实物和第二家在线模型仍待验证。

## 调度与模型

联网版依赖 Koog agents-core 1.4.0、DeepSeek 客户端 1.4.0-beta、Koog Ktor 传输 1.4.0 和 Ktor OkHttp 3.3.3。实际 AVD 构建需要 minSdk 26，离线版 minSdk 为 24。Android 测试时运行时自动发现 HTTP 工厂失败，联网版改为显式传入 OkHttp 工厂。

Koog 的功能策略向模型注册两个结构化工具。模型通过 `apply_and_simulate` 选择 R、C，手机把候选值绑定到设计版本并返回测量结果。程序按实测值选择下一步允许调用的工具。通过后，模型调用 `route_and_export` 并携带刚通过的版本；手机重新检查版本、铜线连通性及间距，最后保存两份 ZIP。仿真允许运行初版和最多两次修复。

本次模型配置为 `deepseek / deepseek-flash`，关闭思考、温度 0。回执保存系统提示、用户输入、工具实参、调用 ID、Token 数和结果。Koog 返回的元数据没有逐响应的后端构建号；当日官方将该别名列为 DeepSeek-V4.1-Flash-1017。相同输入仍可能产生不同决定。[DeepSeek 模型说明](https://api-docs.deepseek.com/quick_start/pricing/) · [Koog 策略源码](../../experiments/android/src/online/java/lab/rcprobe/BoardAgent.kt)

同一联网版可选择 `openai` 和对应的工具调用模型 ID，复用同一策略与 EDA 工具。该客户端已编译进 APK，只有 DeepSeek 完成在线验收。

## 从仓库根目录复现

Node、pnpm、Gradle 和 Android SDK 版本见[离线构建环境](../复现.md)。已有联网 APK 时，可从安装步骤开始。联网测试前打开 AVD 网络。两种 APK 可并存，包名分别为 `lab.rcprobe.online` 和 `lab.rcprobe`。

~~~sh
pnpm --dir experiments/p0 install --ignore-scripts --config.auto-install-peers=false --config.node-linker=hoisted --frozen-lockfile
node experiments/p0/bundle.mjs
gradle -p experiments/android assembleOnline assembleDebug
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 shell cmd connectivity airplane-mode disable
adb -s emulator-5554 shell svc wifi enable
python3 experiments/p0/run_koog_avd.py /tmp/rc-koog-live-run
~~~

脚本要求一个尚不存在的输出目录，默认依次运行正常和修复用例。凭据可在终端隐藏输入，或由环境变量 `BOARD_MODEL_API_KEY` 提供。AVD 仅通过应用私有的一次性配置接收凭据，读取后删除。更换模型时传入 `--provider openai --model <支持工具调用的模型ID>`。也可以手动启动 `lab.rcprobe.online/lab.rcprobe.LiveActivity`，在对话框输入需求、提供商、模型和凭据，并用系统选择器保存工程及打样包。

~~~sh
export PATH="$HOME/.local/bin:$PATH"
python3 experiments/p0/verify_native.py /tmp/rc-koog-live-run/repair/evidence.zip /tmp/rc-koog-native-copy
~~~

该命令在新的独立解压目录中打开、关闭、重开工程，比对原理图和 PCB 网表、运行原生 DRC，并在副本中保存编辑和制造断线。使用 Gerbonara 1.6.3 的环境可继续运行 `python3 experiments/p0/verify_cam.py /tmp/rc-koog-live-run/repair/RC-P0-gerber.zip /tmp/rc-koog-native-copy/native-cam.zip`。
