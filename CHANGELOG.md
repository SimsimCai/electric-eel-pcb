# 电鳗 v0.1.0-beta.1 · Android 首个公开预览版

下载 **ElectricEel-v0.1.0-beta.1.apk**，在 Android 8.0 或更高版本安装。打开「挑战 100 位号 → 离线重算样板」即可本地运行，无需模型密钥或桌面 EDA。

## 本版亮点

- 在 Android 上查料、设计、仿真和布线。支持可编辑嘉立创专业版工程与 Gerber / Excellon 导出。
- 百炼实时生成的五工位板包含 100 个实物位号，75 项测量通过，独立重开 PCB DRC 为 0。离线样板来自另一份独立设计。
- 支持历史工程电容替换、接线指南、实测读数对照和故障拦截。导出和报价前检查版本与文件一致性。
- 同题高通测试中，百炼和 OpenAI 首轮达标，DeepSeek 修复一次后达标。共三次调试版测试，不能据此推断稳定成功率。
- 火山方舟 Agent Plan 为实验选项，已离线验证工具请求格式。套餐兼容性和真实调用待验证，仅供支持范围内的个人前台交互。

## 附件与限制

- **ElectricEel-100-example.zip** 包含百炼成功回合的可编辑工程、制造文件、验收报告和复核记录。工程仍需人工复核，未经实板验证。
- **SHA256SUMS** 用于核验 APK 与示例包。预览应用 ID 为 `lab.rcprobe.preview`，与开发版独立安装。模拟器已验证，真机待测。
- 嘉立创官方移动页仅验证到未登录参数试算，未上传文件或下单。当前目录含 12 个已核验料号，布局、丝印与实际装配仍有待验证项。

[19 秒演示](https://github.com/SimsimCai/electric-eel-pcb/blob/v0.1.0-beta.1/research/100-avd/demo-offline.mp4) · [验收记录](https://github.com/SimsimCai/electric-eel-pcb/blob/v0.1.0-beta.1/research/100-avd/README.md) · [后续计划](https://github.com/SimsimCai/electric-eel-pcb/blob/v0.1.0-beta.1/ROADMAP.md)
