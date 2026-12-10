"""Replay only the selected tool inputs on the offline APK, then compare its independent exports."""
import argparse
import io
import json
import re
import subprocess
import time
from pathlib import Path
from zipfile import ZipFile, is_zipfile

parser = argparse.ArgumentParser()
parser.add_argument("live", type=Path)
parser.add_argument("output", type=Path)
parser.add_argument("--serial", default="emulator-5554")
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
package = "lab.rcprobe"


def adb(*parts, data=None, check=True):
    return subprocess.run(["adb", "-s", args.serial, *parts], input=data, capture_output=True,
                          timeout=30, check=check)


def setting(name):
    return adb("shell", "settings", "get", "global", name).stdout.decode().strip()


with ZipFile(args.live) as live:
    original = json.loads(live.read("report.json"))
    rev = original["revision"]
    assert original["mode"] == "koog-live" and original["spice"]["pass"] and original["board"]["errors"] == 0
    inputs = {"revision": rev, "plan": original["plan"], "design": original["simulations"][-1]["arguments"],
              "searches": [{"queries": s["queries"]} for s in original["searches"]]}
    (args.output/"inputs.json").write_text(json.dumps(inputs, ensure_ascii=False, indent=2)+"\n")
    adb("shell", "am", "force-stop", package)
    adb("shell", "run-as", package, "mkdir", "-p", "files")
    adb("shell", "-T", "run-as", package, "sh", "-c", "'cat > files/catalog-replay.json'",
        data=json.dumps(inputs).encode())
    adb("shell", "run-as", package, "rm", "-f", "cache/rc-probe.zip", "cache/replay-error.txt")
    airplane, wifi = setting("airplane_mode_on"), setting("wifi_on")
    try:
        adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
        adb("shell", "svc", "wifi", "disable")
        for _ in range(20):
            route = adb("shell", "ip", "route", "get", "1.1.1.1", check=False)
            if route.returncode and setting("airplane_mode_on") == "1" and setting("wifi_on") == "0":
                break
            time.sleep(1)
        else:
            raise RuntimeError("AVD still has network access")
        network = {"airplaneMode": setting("airplane_mode_on"), "wifi": setting("wifi_on"),
                   "route": (route.stdout+route.stderr).decode().strip()}
        adb("shell", "am", "start", "-W", "-n", package+"/lab.rcprobe.ReplayActivity")
        for _ in range(160):
            error = adb("shell", "run-as", package, "cat", "cache/replay-error.txt", check=False)
            if error.returncode == 0:
                raise RuntimeError(error.stdout.decode())
            archive = adb("exec-out", "run-as", package, "cat", "cache/rc-probe.zip", check=False)
            if is_zipfile(io.BytesIO(archive.stdout)):
                break
            time.sleep(1)
        else:
            raise TimeoutError("offline export")
    finally:
        adb("shell", "cmd", "connectivity", "airplane-mode", "enable" if airplane=="1" else "disable")
        adb("shell", "svc", "wifi", "enable" if wifi=="1" else "disable")
    (args.output/"offline.zip").write_bytes(archive.stdout)
    with ZipFile(io.BytesIO(archive.stdout)) as replay:
        actual = json.loads(replay.read("report.json"))
        assert actual["mode"] == "offline-replay" and actual["revision"] == rev
        assert actual["spice"] == original["spice"] and actual["board"] == original["board"]
        active = actual["spice"].get("type")
        analyses = (["op-0.cir","op-1.cir"] if active in ("mosfet","switch_led") else ["op-0.cir"]) if active else ["dc.cir","ac.cir"]
        if active=="measurements":
            analyses=[n.split("/")[1] for n in live.namelist() if n.startswith(rev+"/op-") and n.endswith(".cir")]
        files = ["design.json", "physical.json", "checks.json", *analyses]
        if rev+"/tolerance.json" in live.namelist():
            files.append("tolerance.json")
        for name in files:
            assert live.read(rev+"/"+name) == replay.read(rev+"/"+name), name
        waves = ["op.json"] if active else ["dc.json", "ac.json"]
        for name in waves:
            left,right = (json.loads(z.read(rev+"/"+name)) for z in [live,replay])
            if active:
                assert [r["data"] for r in left] == [r["data"] for r in right], name
            else:
                assert left["data"] == right["data"], name
        native = rev+"/RC-P0.eprj3.zip"
        with ZipFile(io.BytesIO(live.read(native))) as a, ZipFile(io.BytesIO(replay.read(native))) as b:
            assert set(a.namelist()) == set(b.namelist())
            assert all(a.read(name)==b.read(name) for name in a.namelist())
        manufacturing = rev+"/RC-P0-gerber.zip"
        with ZipFile(io.BytesIO(live.read(manufacturing))) as a, ZipFile(io.BytesIO(replay.read(manufacturing))) as b:
            assert set(a.namelist()) == set(b.namelist()) == set(actual["board"]["layers"])
            timestamp = rb"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z"
            for name in a.namelist():
                assert re.sub(timestamp,b"DATE",a.read(name)) == re.sub(timestamp,b"DATE",b.read(name)), name
        summary = {"sourceRevision":rev, "mode":actual["mode"], "network":network,
                   "identicalArtifacts":files, "identicalWaveSamples":waves, "identicalNativeContents":True,
                   "identicalCamExceptCreationDates":actual["board"]["layers"],
                   "spice": actual["spice"], "board": actual["board"]}
        (args.output/"comparison.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2)+"\n")
        print(json.dumps(summary,ensure_ascii=False))
