"""Run a proposed netlist or a repeated-channel stress test on the offline Android APK."""
import argparse
import json
import subprocess
import time
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("channels", nargs="*", type=int)
parser.add_argument("--input", type=Path, help="JSON with plan, searches and design.parts, using the public budget")
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--old-cap", action="store_true")
parser.add_argument("--public-limit", action="store_true", help="Exercise the same size gate as the live chat")
args = parser.parse_args()
if bool(args.channels) == bool(args.input):
    parser.error("Supply either channel counts or one --input netlist")
args.output.mkdir(parents=True, exist_ok=False)
adb = ["adb", "-s", args.serial]

def shell(*cmd, data=None, required=True):
    return subprocess.run(adb+list(cmd), input=data, capture_output=True, check=required, timeout=20)

def repeated(count):
    plan = {"outputs": [], "lockedCapNf": 0, "r1Xmm": 0}
    parts = []
    for i in range(count):
        net = "out"+str(i+1)
        plan["outputs"].append({"net": net, "volts": 3, "hz": 80 if i%2 else 100})
        for ref,code,pins in [
            (f"J{i+1}", "C49257", ["in","0",net]),
            (f"R{2*i+1}", "C25804", ["in",net]),
            (f"R{2*i+2}", "C22809", [net,"0"]),
            (f"C{i+1}", ("C597414" if args.old_cap else "C599915") if i%2 else "C3872443", [net,"0"])
        ]:
            parts.append(dict(ref=ref,code=code,pins=pins))
    return dict(plan=plan, searches=[{"queries":[{"kind":k} for k in ("resistor","capacitor","pinheader")]}],
                design={"parts":parts,"scaleProbe":not args.public_limit})

for count in args.channels or [None]:
    if args.input:
        folder = args.output
        inputs = json.loads(args.input.read_text())
        inputs["design"].pop("scaleProbe",None)
        count = len(inputs["plan"].get("contract",{}).get("loads",inputs["plan"].get("outputs",[])))
    else:
        folder = args.output / str(count)
        folder.mkdir()
        inputs = repeated(count)
    parts = inputs["design"]["parts"]
    payload = json.dumps(inputs).encode()
    (folder/"input.json").write_bytes(payload)
    shell("shell","am","force-stop","lab.rcprobe")
    shell("shell","run-as","lab.rcprobe","mkdir","-p","files")
    shell("shell","run-as","lab.rcprobe","rm","-f","cache/rc-probe.zip","cache/replay-error.txt","cache/replay-measured.json")
    shell("shell","-T","run-as","lab.rcprobe","sh","-c","'cat > files/catalog-replay.json'",data=payload)
    start=time.monotonic()
    shell("shell","am","start","-W","-n","lab.rcprobe/.ReplayActivity")
    error = ""
    while time.monotonic()-start < 205:
        failed=shell("shell","-T","run-as","lab.rcprobe","cat","cache/replay-error.txt",required=False)
        if failed.returncode==0:
            error=failed.stdout.decode()
            break
        receipt=shell("exec-out","run-as","lab.rcprobe","cat","cache/rc-probe.zip",required=False)
        if receipt.returncode==0 and b"PK\x05\x06" in receipt.stdout[-65557:]:
            (folder/"run.zip").write_bytes(receipt.stdout)
            break
        time.sleep(.4)
    else:
        error="AVD probe timeout"
    row=dict(channels=count,parts=len(parts),pins=sum(len(p["pins"]) for p in parts),nets=len({n for p in parts for n in p["pins"]}),
             elapsedSeconds=round(time.monotonic()-start,2),error=error)
    measured=shell("shell","-T","run-as","lab.rcprobe","cat","cache/replay-measured.json",required=False)
    if measured.returncode==0:
        (folder/"measured.json").write_bytes(measured.stdout)
        row["simulationPassed"] = json.loads(measured.stdout)["pass"]
    if not error:
        with ZipFile(folder/"run.zip") as z:
            report=json.loads(z.read("report.json"))
            rev=report["revision"]
            row.update(revision=rev,boardErrors=report["board"]["errors"],brokenErrors=report["board"]["brokenErrors"])
            assert report["spice"]["pass"] and row["boardErrors"]==0 and row["brokenErrors"]>0
            for name in ("RC-P0.eprj3.zip","RC-P0-gerber.zip"):
                (folder/name).write_bytes(z.read(rev+"/"+name))
    (folder/"result.json").write_text(json.dumps(row,indent=2,ensure_ascii=False)+"\n")
    print(json.dumps(row,ensure_ascii=False),flush=True)
    if args.input and error:
        raise SystemExit(1)
