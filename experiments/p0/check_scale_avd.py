"""Measure repeated RC channels in the offline Android debug APK, retaining real export evidence."""
import argparse
import json
import subprocess
import time
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("channels", nargs="+", type=int)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--old-cap", action="store_true")
parser.add_argument("--public-limit", action="store_true", help="Exercise the same size gate as the live chat")
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
adb = ["adb", "-s", args.serial]

def shell(*cmd, data=None, required=True):
    return subprocess.run(adb+list(cmd), input=data, capture_output=True, check=required, timeout=20)

for count in args.channels:
    folder = args.output / str(count)
    folder.mkdir()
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
    inputs = dict(plan=plan, searches=[{"queries":[{"kind":k} for k in ("resistor","capacitor","pinheader")]}],
                  design={"parts":parts,"scaleProbe":not args.public_limit})
    payload = json.dumps(inputs).encode()
    (folder/"input.json").write_bytes(payload)
    shell("shell","am","force-stop","lab.rcprobe")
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
    row=dict(channels=count,parts=len(parts),pins=sum(len(p["pins"]) for p in parts),nets=count+2,
             elapsedSeconds=round(time.monotonic()-start,2),error=error)
    measured=shell("shell","-T","run-as","lab.rcprobe","cat","cache/replay-measured.json",required=False)
    if measured.returncode==0:
        (folder/"measured.json").write_bytes(measured.stdout)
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
