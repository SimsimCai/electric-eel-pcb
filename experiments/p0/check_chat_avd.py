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
from decimal import Decimal
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--catalog", action="store_true", help="Design and verify two independent outputs from the component library")
parser.add_argument("--active", choices=["led","mosfet","switch_led"])
parser.add_argument("--three-channels",action="store_true")
parser.add_argument("--twenty",choices=["filter","mixed"],help="Generate five separate three-pin outputs from a live chat")
parser.add_argument("--measurements",choices=["free","repair"],help="Chat with a DC/AC contract; repair adds a first-trial purchasing constraint")
parser.add_argument("--cost", action="store_true", help="Check the official parts estimate on a catalog or active board")
args = parser.parse_args()
if args.cost and not (args.catalog or args.active or args.measurements or args.twenty):
    parser.error("--cost needs --catalog or --active")
out = args.output
out.mkdir(parents=True, exist_ok=False)
package = "lab.rcprobe.online"
adb = ["adb", "-s", args.serial]
key = os.environ.get("BOARD_MODEL_API_KEY") or getpass.getpass("DeepSeek key: ")
config = {"provider":"deepseek", "key":key}
if args.cost:
    config["lcscKey"] = os.environ.get("LCSC_AGENT_KEY") or getpass.getpass("LCSC key: ")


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


def wait_turn(number, wish):
    for _ in range(260):
        chats = json.loads(private("files/chats.json"))
        for chat in reversed(chats):
            if chat["id"] in previous_chats or len(chat["turns"]) < number:
                continue
            t = chat["turns"][number-1]
            if t["wish"] != wish or t["status"] in ["RUNNING", "QUEUED"]:
                continue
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
            data=json.dumps(config).encode())
    launch()
    find("鳗！What can I do！")
    exists = subprocess.run(adb + ["shell","run-as",package,"test","-f","files/chats.json"]).returncode == 0
    previous_chats = {c["id"] for c in json.loads(private("files/chats.json"))} if exists else set()
    screenshot("home")
    if args.catalog or args.active or args.measurements or args.twenty:
        wishes = {"led":"Design a 5 V red LED indicator with about 3 mA of forward current",
                  "mosfet":"Use a 3.3 V GPIO to switch a 5 V 1k ohm resistive load with an N-channel MOSFET",
                  "switch_led":"Make a 3.3 V GPIO switch for a 5 V 1k resistive load with a red 3 mA status LED that turns on and off with the load"}
        wish = wishes.get(args.active,"Scale a common 0-5 V signal to two separate 0-3 V low-pass outputs with cutoff frequencies of 100 Hz and 80 Hz respectively")
        if args.three_channels:
            wish="Scale one 0-5 V input to three independent 0-3 V low-pass outputs at 100 Hz, 80 Hz and 100 Hz respectively. Give each output its own three-pin connector."
        if args.twenty:
            find("每块板最多 20 个器件，含接口")
            wish=("Scale a common 0-5 V signal to five independent 0-3 V low-pass outputs each with 100 Hz cutoff "
                  "and give each output a separate three-pin connector")
            if args.twenty=="mixed":
                wish=("Make a 5 V signal monitor with a 10 ohm source and five separate three-pin connectors each exposing input ground and one output "
                      "with its own 1 megohm external load. The three low-pass outputs out1 out3 out5 each need 2.85 to 3.15 V DC. "
                      "Each of the two other outputs out2 and out4 needs one red LED indicator lit at 1.5 to 2.4 V DC and one 100 nF bypass capacitor. "
                      "At 1 kHz the gain relative to the source at each of all five outputs must be at most 0.12")
        if args.measurements:
            wish=("Design a high-pass signal board for a 50 ohm source at 5 V DC and a 1 megohm output load "
                  "with DC output magnitude at most 1 mV and gain relative to the ideal source at most 0.12 at 10 Hz "
                  "and at least 0.95 at 1000 Hz")
            if args.measurements=="repair":
                wish+="; for the initial trial use the smallest catalog value of each passive kind you choose then revise freely using measured results"
            wish=wish.replace(";",",")
        send(wish)
        _, t = wait_turn(1,wish)
        summary = evidence(t,1)
        (out/"results.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2)+"\n")
        assert t["status"]=="EXPORTED", t.get("message")
        with ZipFile(out/"turn-1.zip") as z:
            report=json.loads(z.read("report.json"))
            design=json.loads(z.read(t["revision"]+"/design.json"))
            assert design["catalog"] and len(design["parts"])<=20
            if args.twenty:
                parts=design["parts"]
                nets={f"out{i}" for i in range(1,6)} if args.twenty=="mixed" else {o["net"] for o in design["testbench"]["outputs"]}
                assert len(parts)==20 and len(nets)==5 and report["spice"]["pass"]
                headers=[set(p["pins"]) for p in parts if p["kind"]=="pinheader"]
                assert len(headers)==5 and all({"in","0",net} in headers for net in nets)
                if args.twenty=="filter":
                    assert all(o["pass"] for o in report["spice"]["outputs"])
                    assert all(o["volts"]==3 and o["hz"]==100 for o in design["testbench"]["outputs"])
                else:
                    contract=design["testbench"]["contract"]
                    assert contract["source"]=={"net":"in","dcV":5,"resistanceOhm":10}
                    assert {l["net"]:l["ohms"] for l in contract["loads"]}==dict.fromkeys(nets,1e6)
                    leds=[p for p in parts if p["kind"]=="led"]
                    for net in nets:
                        lit=net in ("out2","out4")
                        dc,ac=[next(r for r in report["spice"]["readings"] if r["net"]==net and r["kind"]==kind) for kind in ("dc_voltage","ac_gain")]
                        assert (dc["min"],dc["max"])==((1.5,2.4) if lit else (2.85,3.15)) and dc["pass"]
                        assert ac["hz"]==1000 and ac["max"]==0.12 and ac["pass"]
                        if lit:
                            assert any([p["pins"][i-1] for i in p["modelPins"]]==[net,"0"] for p in leds)
                            assert any(p["kind"]=="capacitor" and set(p["pins"])=={net,"0"} and p["value"]==1e-7 for p in parts)
            elif args.measurements:
                plan=report["plan"]
                contract=plan["contract"]
                assert plan["circuitType"]=="measurements" and contract["source"]["dcV"]==5 and contract["source"]["resistanceOhm"]==50
                [load]=contract["loads"]
                assert load["ohms"]==1e6
                expected={("dc_voltage",None):(-0.001,0.001),("ac_gain",10):(None,0.12),("ac_gain",1000):(0.95,None)}
                for sim in report["simulations"]:
                    snap=json.loads(z.read(sim["revision"]+"/design.json"))
                    assert snap["testbench"]==plan
                    readings=sim["readings"]
                    assert len(readings)==3 and all(r["net"]==load["net"] for r in readings)
                    assert {(r["kind"],r.get("hz")):(r.get("min"),r.get("max")) for r in readings}==expected
                    assert all(r["pass"]==(r.get("min",float("-inf"))<=r["value"]<=r.get("max",float("inf"))) for r in readings)
                    assert sim["pass"]==all(r["pass"] for r in readings)
                    if not sim["pass"]: assert not any(n.startswith(sim["revision"]+"/") and n.endswith(".zip") for n in z.namelist())
                sims=report["simulations"]
                assert summary["tools"][0:2]==["plan_design","search_parts"] and summary["tools"][-1]=="route_and_export"
                assert 1<=len(sims)<=3 and sims[-1]["pass"] and all(not s["pass"] for s in sims[:-1])
                if args.measurements=="repair":
                    assert len(sims)>1 and sims[0]["arguments"]!=sims[-1]["arguments"]
            elif args.active:
                m=report["spice"]
                devices = [p for p in design["parts"] if p.get("modelPins")]
                assert {p["kind"] for p in devices} == ({"led","mosfet"} if args.active=="switch_led" else {args.active})
                assert m["type"]==args.active and m["pass"] and design["testbench"]["circuitType"]==args.active
                for device in devices:
                    assert any(hit["code"]==device["code"] and hit["mpn"]==device["mpn"] for search in report["searches"]
                               for q in search["queries"] if not args.cost or q.get("online",{}).get("source")=="agent.szlcsc.com"
                               for hit in q.get("online",{}).get("hits",[]))
                if args.active=="led":
                    assert 2.7<=m["currentMa"]<=3.3 and m["forwardV"]>0 and all(p["mW"]<=100 for p in m["powers"])
                else:
                    assert 0<=m["dropV"]<=0.1 and 4.9<=m["onMa"]<=5.1 and max(m["leakA"],m["offSupplyA"],m["gpioInjectedA"])<=1e-6
                    if args.active=="switch_led": assert 2.7<=m["currentMa"]<=3.3 and m["offLedA"]<=1e-6
            else:
                assert any(p["code"] not in ("C49257","C25804","C22809","C3872443") for p in design["parts"])
                assert sorted(o["hz"] for o in design["testbench"]["outputs"])==([80,100,100] if args.three_channels else [80,100])
                assert all(o["volts"]==3 for o in design["testbench"]["outputs"])
                assert all(o["pass"] for o in report["spice"]["outputs"])
            assert report["searches"] and "search_parts" in summary["tools"]
            for name in ["RC-P0.eprj3.zip","RC-P0-gerber.zip"]:
                (out/name).write_bytes(z.read(t["revision"]+"/"+name))
        if args.cost:
            for _ in range(100):
                turns = [turn for chat in json.loads(private("files/chats.json")) for turn in chat["turns"]]
                cost = next(turn for turn in turns if turn["id"]==t["id"]).get("cost")
                if cost: break
                time.sleep(1)
            else: raise TimeoutError("Missing estimate for this revision")
            assert cost["revision"] == t["revision"] and cost["currency"] == "CNY"
            bom = {p["ref"]:p["code"] for p in design["parts"]}
            assert {ref:l["code"] for l in cost["lines"] for ref in l["refs"]} == bom
            assert all(l["quantity"]==len(l["refs"]) for l in cost["lines"])
            assert sum(Decimal(l["unitCny"])*l["quantity"] for l in cost["lines"]) == Decimal(cost["subtotalCny"])
            find("裸板加工费　待报价")
            tap("价格明细")
            find("单板元件价格明细")
            screenshot("prices")
            tap("完成")
            find("价格明细")
            (out/"cost.json").write_text(json.dumps(cost,ensure_ascii=False,indent=2)+"\n")
        screenshot("board")
        raise SystemExit(0)
    tap("试试 100 Hz 低通  ↗")
    tap("发送需求")
    locked = "Keep the same target and lock C1 to 330 nF"
    send(locked)
    _, first = wait_turn(1,"把 0–5 V 信号缩到约 0–3 V，低通截止约 100 Hz")
    assert first["status"] == "EXPORTED" and first["preview"]["segments"]
    _, second = wait_turn(2,locked)
    parts = second["simulations"][-1]["arguments"]["parts"]
    assert second["status"] == "HELD" and any(p["ref"]=="C1" and p["code"]=="C597414" for p in parts)
    assert not second["simulations"][-1]["pass"] and second["preview"]["segments"]
    moved = "Change C1 back to 270 nF and move R1 right by 2 mm"
    send(moved)
    chat, third = wait_turn(3,moved)
    assert third["status"] == "EXPORTED" and third["plan"]["r1Xmm"] == 2
    assert len({t["revision"] for t in [first,second,third]}) == 3
    assert third["preview"]["segments"] != first["preview"]["segments"]
    find("鳗！仿真与板级检查通过")
    screenshot("board")
    unsupported = "Design a Wi-Fi router instead"
    send(unsupported)
    _, fourth = wait_turn(4,unsupported)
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
