"""Exercise both bundled samples, substitution gates and the measurement guide on Android."""
import argparse
import io
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--hundred",action="store_true",help="Recompute the independent 100-reference design and open its guide")
args = parser.parse_args()
out = args.output
out.mkdir(parents=True, exist_ok=False)
package = "lab.rcprobe.online"
adb = ["adb", "-s", args.serial]
summary = []


def command(*parts):
    return subprocess.run(adb + list(parts), capture_output=True, check=True, timeout=30).stdout


def private(path):
    return command("exec-out", "run-as", package, "cat", path)


def screenshot(name):
    (out / (name + ".png")).write_bytes(command("exec-out", "screencap", "-p"))


def bounds(node):
    return [int(v) for v in re.findall(r"-?\d+", node.get("bounds"))]


def find(pattern):
    for attempt in range(5):
        raw = command("exec-out", "uiautomator", "dump", "/dev/tty")
        root = ET.fromstring(raw[:raw.index(b"</hierarchy>") + len(b"</hierarchy>")])
        nodes = [n for n in root.iter("node") if n.get("package") == package]
        for n in reversed(nodes):
            if any(re.search(pattern, n.get(k, "")) for k in ("text", "content-desc", "hint")):
                return n
        scroll = next((n for n in nodes if n.get("scrollable") == "true"), None)
        if attempt == 1 and scroll is not None:
            l, t, r, b = bounds(scroll)
            x = str((l + r) // 2)
            command("shell", "input", "swipe", x, str((t+3*b)//4), x, str((3*t+b)//4), "350")
    raise AssertionError("未找到界面元素 " + pattern)


def tap(node):
    l, t, r, b = bounds(node)
    command("shell", "input", "tap", str((l+r)//2), str((t+b)//2))


def chats():
    if subprocess.run(adb + ["shell", "run-as", package, "test", "-f", "files/chats.json"],
                      capture_output=True, timeout=10).returncode == 1:
        return []
    return json.loads(private("files/chats.json"))


def wait_turn(sample, chat_id=None):
    index = 0 if chat_id is None else 1
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        for chat in reversed(chats()):
            if chat["id"] in previous or (chat_id is not None and chat["id"] != chat_id):
                continue
            turns = chat["turns"]
            if len(turns) <= index or turns[0].get("sample") != sample:
                continue
            turn = turns[index]
            if turn["status"] not in ("QUEUED", "RUNNING"):
                print(sample, index+1, turn["status"], turn.get("message"), flush=True)
                return chat["id"], turn
        time.sleep(1)
    raise TimeoutError((sample, index+1))


def evidence(turn, name, status):
    folder = "files/turns/" + turn["id"] + "/"
    raw = private(folder + "rc-probe.zip")
    (out / (name + ".zip")).write_bytes(raw)
    assert turn["status"] == status, turn.get("message")
    rev = turn["revision"]
    row = {"name": name, "status": status, "revision": rev}
    summary.append(row)
    with ZipFile(io.BytesIO(raw)) as z:
        report = json.loads(z.read("report.json"))
        assert report["revision"] == rev
        assert report["mode"] == ("offline-sample" if "sample" in turn else "local-substitution")
        if "substitution" in report:
            change = report["substitution"]
            assert change["revision"] == rev
            assert len(json.loads(z.read(rev + "/tolerance.json"))) == change["cornerCount"]
            row.update({k: change[k] for k in ("ref", "from", "code", "cornerMode", "cornerCount", "failedCorners")})
        if status == "HELD":
            assert not report["spice"]["pass"] and report["agent"]["hold"]
            assert not any(p.endswith(".zip") for p in z.namelist())
            files = command("exec-out", "run-as", package, "ls", "-1", folder).decode().splitlines()
            assert "rc-probe.zip" in files and not any(p.endswith(("eprj3.zip", "gerber.zip")) for p in files)
            return
        assert report["spice"]["pass"] and report["board"]["errors"] == 0 and report["board"]["brokenErrors"] > 0
        for suffix in (".eprj3.zip", "-gerber.zip"):
            file = "RC-P0" + suffix
            data = private(folder + file)
            assert data == z.read(rev + "/" + file)
            if "substitution" in report:
                (out / (name + suffix)).write_bytes(data)
        return [p for p in json.loads(z.read(rev + "/circuit.json"))
                if p["type"] in ("pcb_trace", "pcb_via", "pcb_plated_hole", "pcb_smtpad")]


command("shell", "am", "start", "-S", "-W", "-n", package + "/lab.rcprobe.LiveActivity")
tap(find("^新建会话$"))
previous = {chat["id"] for chat in chats()}
find("^三路滤波$")
screenshot("00-home")
if args.hundred:
    tap(find("^挑战 100 位号"))
    button = find("^离线重算样板$")
    screenshot("01-choice")
    tap(button)
    _, turn = wait_turn("hundred")
    evidence(turn,"02-hundred","EXPORTED")
    with ZipFile(out/"02-hundred.zip") as z:
        rev = turn["revision"]
        report = json.loads(z.read("report.json"))
        assert report["plan"]["contract"]["partCount"] == 100
        assert len(report["spice"]["readings"]) == 75
        assert len(json.loads(z.read(rev+"/tolerance.json"))) == 8
        review = report["layoutReview"]
        assert review == turn["layoutReview"] and review["revision"] == rev
        base = review["rounds"][0]
        chosen = next(r for r in review["rounds"] if r.get("revision") == rev)
        assert chosen["maxSpanMm"] < base["maxSpanMm"] and chosen["planarTraceMm"] <= base["planarTraceMm"]
        for name in ("RC-P0.eprj3.zip","RC-P0-gerber.zip"):
            (out/name).write_bytes(z.read(rev+"/"+name))
    tap(find("^布局对比"))
    find("^优先缩短组内接口距离$")
    find("已选.*接口对齐")
    screenshot("02-layout")
    tap(find("^完成$"))
    guide = find("^接线与调试$")
    screenshot("02-hundred")
    tap(guide)
    find("^选择测量脚$")
    screenshot("03-guide")
    manual = private("files/turns/"+turn["id"]+"/电鳗-使用说明书.html").decode()
    assert rev in manual
    (out/"100-guide.html").write_text(manual)
    tap(find("^关闭$"))
    find("^PCB 报价与下单$")
    print("PASS",rev)
    raise SystemExit(0)
for sample, title, base, changed, expected in (
    ("triple", "三路滤波", "01-triple", "02-triple-held", "HELD"),
    ("mixed", "五接口监测", "03-mixed", "04-mixed-swapped", "EXPORTED"),
):
    tap(find("^" + title + "$"))
    chat_id, original = wait_turn(sample)
    copper = evidence(original, base, "EXPORTED")
    swap = find("^换料复验$")
    screenshot(base)
    tap(swap)
    candidate = find(r"^C2\s*·")
    screenshot(base + "-choices")
    tap(candidate)
    _, turn = wait_turn(sample, chat_id)
    updated = evidence(turn, changed, expected)
    change = turn["substitution"]
    assert turn["sourceId"] == original["id"] and change["sourceRevision"] == original["revision"]
    assert change["ref"] == "C2" and turn["revision"] != original["revision"]
    if sample == "triple":
        assert (change["code"], change["cornerMode"], change["cornerCount"], change["failedCorners"]) == (
            "C597414", "independent", 512, 256)
        find("256 组超限")
        screenshot(changed)
        tap(find("^新建会话$"))
    else:
        assert (change["code"], change["cornerMode"], change["cornerCount"], change["failedCorners"]) == (
            "C599915", "grouped", 8, 0)
        assert copper == updated
        guide = find("^接线与调试$")
        screenshot(changed)
        tap(guide)

selector = find("^选择测量脚$")
screenshot("05-guide")
tap(selector)
out2 = find(r"^OUT2\s*·\s*J4\.3$")
screenshot("06-pins")
tap(out2)
find(r"红表笔 J4\.3\s+黑表笔 J4\.2")
field = find("实测直流电压|^实测 V$")
screenshot("07-out2")
tap(field)
command("shell", "input", "text", "5")
if b"mInputShown=true" in command("shell", "dumpsys", "input_method"):
    command("shell", "input", "keyevent", "KEYCODE_BACK")
tap(find("^核对$"))
diagnosis = find("直流偏高.*D1").get("text")
screenshot("08-diagnosis")
manual = private("files/turns/" + turn["id"] + "/电鳗-使用说明书.html").decode()
assert turn["revision"] in manual and "OUT2</td><td>J4.3</td><td>J4.2" in manual
(out / (changed + ".html")).write_text(manual)
summary[-1].update({"signal": "out2", "probe": "J4.3", "ground": "J4.2", "inputV": 5, "diagnosis": diagnosis})
(out / "results.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
print("PASS", diagnosis)
