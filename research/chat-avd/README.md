# 电鳗 · RC 聊天画板

在 Android 17、API 37、arm64 的 AVD 上，从首页输入愿望或点选 100 Hz 示例。发送后可以继续输入修改要求。Koog 按发送顺序处理，把上一轮的目标、器件及实测值作为下一轮的上下文。聊天里能查看实际布线和仿真读数，成功的版本各自保留可用系统选择器保存的工程包和打样包。[首页](home.png) · [第三轮板图](board.png) · [历史侧栏](drawer.png)

## 2026-12-09 验收

| 同一个会话中的请求 | 模拟器实测 | 交付 |
| --- | --- | --- |
| 把 0–5 V 缩到约 0–3 V，低通约 100 Hz | 10 kΩ、15 kΩ、270 nF，满量程 2.97610 V，截止 98.5299 Hz | 已导出。[回执及设计快照](turn-1.zip) |
| 保持指标，指定 C1 为 330 nF | 满量程 2.97610 V，截止降至 80.6154 Hz。输入是在首轮发送后直接追加的 | 保留本轮实布预览，阻止导出。[测量与拦截记录](turn-2.zip) |
| 把 C1 改回 270 nF，同时将 R1 右移 2 mm | 截止回到 98.5299 Hz。实际走线几何与第一轮不同，两个旧版本仍能查阅 | [嘉立创工程](RC-P0.eprj3.zip) · [Gerber 与 Excellon](RC-P0-gerber.zip) · [回执](turn-3.zip) |
| 改成 LED 驱动电路 | Koog 识别为 RC 白名单之外的需求，解释了支持范围 | 无设计包。[回执](turn-4.zip) |

真实联网模型为 DeepSeek 的 `deepseek-flash`，Koog 为 1.4.0。前后两次完整的 AVD 交互运行产生了相同的三个 RC 设计版本。最终运行还核对了首页原文、回复前缀、历史恢复，以及切换 OpenAI 后重启仍保留该选择，再切回 DeepSeek。OpenAI 的实际推理、物理手机和实板电气测量待测。[逐轮模型调用与数值](results.json)

Mac 嘉立创 EDA 专业版 4.1.126 对第三轮工程的独立解压副本完成了关开、保存编辑和原生 DRC。原理图、PCB 和设计快照按位号及脚号分组后相同，共三网九脚，原版 DRC 零错误。首次负例只移除了 J1 焊盘内的一小段铜线，仍然导通。删除完整 IN 走线后，重开时出现两个 IN 连接错误，原理图连接保持一致。最终 AVD 运行的第三轮原生 ZIP 与该独立复验输入逐字节相同。[原生结果](comparison.json) · [断线结果](edited-copy.json)

Gerbonara 1.6.3 比较了本机制造包与专业版另导出的两层铜、板框、上下阻焊、顶层钢网和三个镀孔，均在 0.01 mm 阈值内。两种导出使用的顶层丝印字形及弧线离散方式不同。读取两份钻孔文件时均有 G90 位置语法提示，三个孔的几何比较通过。[CAM 对照](cam.json)

## 复现

从仓库根目录执行，沿用[构建环境及依赖](../复现.md)。联网 APK 与离线验证 APK 可以同时安装。脚本通过无障碍控件树查找按钮，通过 ADB 真实点按、输入、重启并取回逐轮证据。首次运行使用没有自定义模型设置的联网版，或先在设置里选回 DeepSeek 和 `deepseek-flash`，OpenAI 模型 ID 采用 `gpt-4o`。输出目录须尚不存在。

~~~sh
node experiments/p0/bundle.mjs
gradle --offline -p experiments/android assembleOnline
adb -s emulator-5554 install -r experiments/android/build/outputs/apk/online/RcOfflineProbe-online.apk
adb -s emulator-5554 shell cmd connectivity airplane-mode disable
adb -s emulator-5554 shell svc wifi enable
python3 experiments/p0/check_chat_avd.py /tmp/eel-chat-run
python3 experiments/p0/verify_native.py /tmp/eel-chat-run/turn-3.zip /tmp/eel-native-copy
~~~

手动试用时点输入框左下角的模型名，即可选择模型并输入该服务的 API Key。应用保存提供商和模型 ID，密钥仅在本次进程中使用。左上角可切换会话，右上角加号开始新会话。

## 界面和图标

首页以「鳗！What can I do！」开场。回复按句添加「鳗！」，设计快照、工具实参和测量数据保持可机器读取。原生 Kotlin 界面采用色调表面、模态侧栏、字号层级、系统安全区和至少 48 dp 的主要操作触点。视觉采用 iOS 风格的留白。相关设计参考见 [Material 3 侧栏](https://m3.material.io/components/navigation-drawer/overview)、[Android 无障碍规范](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility) 和 [Apple HIG](https://developer.apple.com/design/human-interface-guidelines)。

[原创电鳗图标](../../experiments/android/src/online/res/drawable-nodpi/electric_eel.png) 由内置 ImageGen 生成并缩放为 Android 透明前景。原始提示如下。

> An original emblem for a mobile circuit-design notebook. A single compact dark-petrol teal electric eel in side view curls into an open S, with a blunt friendly eel head pointing right, one small eye in negative space, and a long tapered tail ending in a subtle sharp electrical kink. Bold flat filled silhouette, optically balanced, legible at 36px. One flat ink colour #006A68. Center the animal in a square with generous equal clear space; transparent canvas. No lettering, wordmark, tile, outline box, shadows, gradients, whale features, fins like flukes, mascot accessories, or existing brand mark.
