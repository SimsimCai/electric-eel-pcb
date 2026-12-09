"""Drive the native chat UI on an installed debug-signed online APK."""
import argparse
import getpass
import hashlib
import io
import json
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--catalog", action="store_true", help="Design and verify two independent outputs from the component library")
args = parser.parse_args()
out = args.output
out.mkdir(parents=True, exist_ok=False)
package = "lab.rcprobe.online"
adb = ["adb", "-s", args.serial]
key = os.environ.get("BOARD_MODEL_API_KEY") or getpass.getpass("DeepSeek key: ")


def command(*parts, data=None):
    return subprocess.run(adb + list(parts), input=data, capture_output=True, check=True, timeout=30).stdout


def launch():
    command("shell", "am", "start", "-W", "-n", package + "/lab.rcprobe.LiveActivity")


def private(path):
    return command("exec-out", "run-as", package, "cat", path)


def tree():
    data = command("exec-out", "uiautomator", "dump", "/dev/tty")
    return ET.fromstring(data[:data.index(b"</hierarchy>") + 12])


def find(title):
    root = tree()
    for n in root.iter("node"):
        if title in [n.get("text"), n.get("content-desc"), n.get("hint")]:
            return n
    raise AssertionError((title, [n.get("text") or n.get("content-desc") for n in root.iter("node") if n.get("package")==package]))


def tap(title):
    n = find(title)
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    command("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))


def screenshot(name):
    (out / (name + ".png")).write_bytes(command("exec-out", "screencap", "-p"))


def send(wish):
    tap("描述你想做的电路…")
    command("shell", "input", "text", wish.replace(" ", "%s"))
    tap("发送需求")


def wait_turn(number):
    for _ in range(260):
        chats = json.loads(private("files/chats.json"))
        chat = chats[-1]
        if len(chat["turns"]) >= number and chat["turns"][number-1]["status"] not in ["RUNNING", "QUEUED"]:
            t = chat["turns"][number-1]
            print(number, t["status"], t.get("message"), t.get("revision"), flush=True)
            return chat, t
        time.sleep(1)
    raise TimeoutError("Turn still in progress")


def evidence(t, number):
    raw = private("files/turns/" + t["id"] + "/rc-probe.zip")
    (out / f"turn-{number}.zip").write_bytes(raw)
    with ZipFile(io.BytesIO(raw)) as z:
        report = json.loads(z.read("report.json"))
        if t["status"] == "EXPORTED":
            assert report["revision"] == t["revision"] and report["board"]["errors"] == 0
            assert report["board"]["brokenErrors"] > 0
            for name in ["RC-P0.eprj3.zip", "RC-P0-gerber.zip"]:
                assert private("files/turns/" + t["id"] + "/" + name) == z.read(t["revision"] + "/" + name)
        else:
            assert not any(name.endswith(("eprj3.zip", "gerber.zip")) for name in z.namelist())
        return {"wish": t["wish"], "status": t["status"], "reason": t.get("message"),
                "revision": t.get("revision"), "plan": t.get("plan"), "simulations": t.get("simulations"),
                "model": t["model"], "tools": [call["tool"] for call in report["agent"]["calls"]],
                "board": t.get("board"), "evidenceSha256": hashlib.sha256(raw).hexdigest()}


command("shell", "am", "force-stop", package)
command("shell", "run-as", package, "mkdir", "-p", "files")
try:
    command("shell", "-T", "run-as", package, "sh", "-c", "'umask 077 && cat > files/koog-once.json'",
            data=json.dumps({"provider":"deepseek", "key":key}).encode())
    launch()
    find("鳗！What can I do！")
    screenshot("home")
    if args.catalog:
        send("Scale a common 0-5 V signal to two separate 0-3 V low-pass outputs with cutoff frequencies of 100 Hz and 80 Hz respectively")
        _, t = wait_turn(1)
        summary = evidence(t,1)
        (out/"results.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2)+"\n")
        assert t["status"]=="EXPORTED", t.get("message")
        with ZipFile(out/"turn-1.zip") as z:
            report=json.loads(z.read("report.json"))
            design=json.loads(z.read(t["revision"]+"/design.json"))
            assert design["catalog"] and len(design["parts"])<=8
            assert any(p["code"] not in ("C49257","C25804","C22809","C3872443") for p in design["parts"])
            assert sorted(o["hz"] for o in design["testbench"]["outputs"])==[80,100]
            assert all(o["volts"]==3 for o in design["testbench"]["outputs"])
            assert len(report["spice"]["outputs"])==2 and all(o["pass"] for o in report["spice"]["outputs"])
            assert report["searches"] and "search_parts" in summary["tools"]
            for name in ["RC-P0.eprj3.zip","RC-P0-gerber.zip"]:
                (out/name).write_bytes(z.read(t["revision"]+"/"+name))
        screenshot("board")
        raise SystemExit(0)
    tap("试试 100 Hz 低通  ↗")
    tap("发送需求")
    send("Keep the same target and lock C1 to 330 nF")
    _, first = wait_turn(1)
    assert first["status"] == "EXPORTED" and first["preview"]["segments"]
    _, second = wait_turn(2)
    parts = second["simulations"][-1]["arguments"]["parts"]
    assert second["status"] == "HELD" and any(p["ref"]=="C1" and p["code"]=="C597414" for p in parts)
    assert not second["simulations"][-1]["pass"] and second["preview"]["segments"]
    send("Change C1 back to 270 nF and move R1 right by 2 mm")
    chat, third = wait_turn(3)
    assert third["status"] == "EXPORTED" and third["plan"]["r1Xmm"] == 2
    assert len({t["revision"] for t in [first,second,third]}) == 3
    assert third["preview"]["segments"] != first["preview"]["segments"]
    find("鳗！仿真与板级检查通过")
    screenshot("board")
    send("Design an LED driver instead")
    _, fourth = wait_turn(4)
    assert fourth["status"] == "HELD" and not fourth["simulations"]
    rounds = [evidence(t, n) for n,t in enumerate([first,second,third,fourth], 1)]
    tap("历史会话")
    screenshot("drawer")
    tap("模型设置")
    tap("OpenAI")
    tap("保存")
    find("模型设置，gpt-4o")
    command("shell", "am", "force-stop", package)
    launch()
    find("模型设置，gpt-4o")
    tap("历史会话")
    tap(chat["title"])
    find(fourth["wish"])
    tap("模型设置，gpt-4o")
    tap("DeepSeek")
    tap("保存")
    tap("新建会话")
    find("鳗！What can I do！")
    (out/"results.json").write_text(json.dumps({"turns":rounds, "restartHistory":True,
        "modelSettingPersisted":True, "homeRestored":True}, ensure_ascii=False, indent=2)+"\n")
finally:
    command("shell", "run-as", package, "rm", "-f", "files/koog-once.json")
