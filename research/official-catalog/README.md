# 立创商城官方 MCP 安卓查料与独立重放

联网聊天应用已复用这个客户端按已导出工程的物料查价。[单板元件估价与断网验证](成本.md)

2026-12-10，Android 17、API 37、arm64 AVD。独立 Kotlin 探针在联网 App 的 UID 下使用 Android HTTPS，协商 MCP 2025-06-18。官方发布包版本 1.0.8，SHA-256 为 `6ca3c5c0d61faa3d841b261f5aaaefe002108f971779eaf34d24aba3a1dba19e`。握手后服务列出 13 个工具，本轮只调用商品搜索、详情和规格书信息。公开样板无需把工程发送给商城。[官方入口](https://www.szlcsc.com/lc_agent.html) · [官方接入包](https://agent.szlcsc.com/skills/lcsc-agent.zip) · [筛选后的 Android 回执](avd-search.json)

| 搜索词 | 实测 |
| --- | --- |
| 0603 红色 发光二极管 | 服务返回总数 1500，取第一页 8 项。该数字是本次查询回执，不代表商城全库规模。 |
| 150060RS75000 | 精确命中 Würth C3030991，0603。 |
| CSD13381F4 | C179868 为精确型号，C2863536 对应带 T 后缀的另一型号。 |
| NE555DR | 服务返回总数 17。首页中 TI C7593、UMW C695838、TECH PUBLIC C41431778 的型号文字相同。 |
| C21190、C49257 | 分别返回厚声 1 kΩ 电阻和博穆三针排针，与样板物料匹配。 |
| NO_SUCH_EEL_4BT91 | 总数为零，返回空列表。 |

两颗有源器件各有 14 项参数，规格书接口分别返回 3、5 条带链接的 PDF 记录。本次记录不含临时签名链接。商城返回了库存状态。原生符号、焊盘脚号和 SPICE 模型仍取自已核过的本地器件资源。

无互联网权限的 APK 在飞行模式、Wi-Fi 关闭、无外部路由时重放。沿用此前真实 Koog 回合的目标与物理连接，将所有器件类别的搜索输入替换为本次官方候选。LED 得到 3.15187 mA，MOSFET 导通压降 0.72297 mV、关断负载电流 0.801 nA。两例均为零板级错误，去掉一条走线后均检出两项错误。设计和物理连接、工作点原始采样、原生工程的全部文件都与上一轮独立验收的工程相同；制造文件扣除创建日期后逐项相同。仅给出中文泛搜的前 8 项却要求选用 C3030991 时，被本地选料校验拦截，没有产生工程或打样包。[三组对照结果](avd-replay.json) · [LED 原始回执](led-offline.zip) · [MOSFET 原始回执](mosfet-offline.zip) · [先前的原生 DRC 和 CAM 验收](../p1-avd/README.md)

## 复现

在已安装本项目联网与离线 APK 的 AVD 上运行。用 Android Studio 随附的 Kotlin 编译器、SDK 平台 36 和 build-tools 36.1.0 编译探针。探针从标准输入读取一行商城密钥，使用应用自带 Kotlin 运行库。以下命令在仓库根目录的 Bash 中执行。

~~~bash
sdk="${ANDROID_HOME}"
compiler="/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc"
work=$(mktemp -d)
"$compiler/bin/kotlinc" -language-version 2.2 -classpath "$sdk/platforms/android-36/android.jar" experiments/android/src/online/java/lab/rcprobe/LcscCatalog.kt experiments/p0/OfficialCatalogProbe.kt -d "$work/probe.jar"
"$sdk/build-tools/36.1.0/d8" --min-api 26 --lib "$sdk/platforms/android-36/android.jar" --classpath "$compiler/lib/kotlin-stdlib.jar" --output "$work/client.jar" "$work/probe.jar"
pkg=lab.rcprobe.online
app_path=$(adb -s emulator-5554 shell pm path "$pkg" | sed 's/^package://;s/\r$//')
adb -s emulator-5554 shell -T run-as "$pkg" sh -c "'cat > cache/official-new.jar && chmod 400 cache/official-new.jar && mv -f cache/official-new.jar cache/official-probe.jar'" < "$work/client.jar"
read -r -s -p '立创商城 Key: ' token
printf '%s\n' "$token" | adb -s emulator-5554 shell -T run-as "$pkg" env "CLASSPATH=/data/data/$pkg/cache/official-probe.jar:$app_path" app_process / OfficialCatalogProbeKt 150060RS75000 CSD13381F4 "'0603 红色 发光二极管'" NE555DR C21190 C49257 NO_SUCH_EEL_4BT91
unset token
~~~

重放时将本目录的 `led-inputs.json`、`mosfet-inputs.json` 或 `unqualified-led-inputs.json` 经标准输入写入离线包的 `files/catalog-replay.json`。清除该测试包上轮的 `cache/rc-probe.zip`、`cache/RC-P0.eprj3.zip`、`cache/RC-P0-gerber.zip` 与 `cache/replay-error.txt`，启动 `lab.rcprobe/.ReplayActivity`。正例从缓存取得新的证据 ZIP，反例读取错误文件。断网条件和工程逐项比较方法与前一轮一致。[离线对照脚本](../../experiments/p0/replay_catalog_avd.py)
