"""Run the installed debuggable online APK and collect its live tool receipts."""
import argparse
import getpass
import io
import json
import os
from pathlib import Path
import subprocess
import time
from zipfile import ZipFile

providers = {
    "deepseek": ("deepseek-flash", "DEEPSEEK_API_KEY"),
    "bailian": ("qwen3.7-plus", "DASHSCOPE_API_KEY"),
    "openai": ("gpt-6-luna", "OPENAI_API_KEY"),
    "anthropic": ("claude-sonnet-5-6", "ANTHROPIC_API_KEY"),
}
parser = argparse.ArgumentParser()
parser.add_argument("output", type=Path)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("--provider", choices=providers, default="deepseek")
parser.add_argument("--model", help="Override the chosen provider's default model ID")
parser.add_argument("--scenario", choices=["normal", "repair", "both"], default="both")
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=False)
package = "lab.rcprobe.online"
adb = ["adb", "-s", args.serial]
default_model, key_env = providers[args.provider]
model = args.model or default_model
key = os.environ.get(key_env)
if not key and args.provider == "deepseek":
    key = os.environ.get("BOARD_MODEL_API_KEY")
key = key or getpass.getpass(f"{args.provider} key: ")


def shell(*command, **options):
    return subprocess.run(adb + ["shell", *command], check=True, timeout=20, **options)


for scenario in (["normal", "repair"] if args.scenario == "both" else [args.scenario]):
    target = args.output / scenario
    target.mkdir()
    config = {"provider": args.provider, "model": model, "key": key,
              "wish": "把 0–5V 信号缩到约 0–3V，低通截止约 100Hz",
              "firstCap330": scenario == "repair"}
    shell("am", "force-stop", package)
    shell("run-as", package, "mkdir", "-p", "files")
    try:
        # Only stdin carries the credential. The Activity consumes and deletes this private file.
        shell("-T", "run-as", package, "sh", "-c", "'umask 077 && cat > files/koog-once.json'",
              input=json.dumps(config).encode())
        shell("am", "start", "-W", "-n", package + "/lab.rcprobe.LiveActivity", stdout=subprocess.DEVNULL)
        for _ in range(145):
            probe = subprocess.run(adb + ["exec-out", "run-as", package, "cat", "cache/rc-probe.zip"],
                                   capture_output=True, timeout=15)
            if probe.stdout.endswith(b"\x00\x00") and probe.stdout[-22:-18] == b"PK\x05\x06":
                break
            pid = shell("pidof", package, capture_output=True).stdout.strip()
            if not pid:
                raise RuntimeError("Android process exited before saving a receipt")
            time.sleep(2)
        else:
            raise TimeoutError("No Koog receipt within the experiment timeout")
    finally:
        shell("run-as", package, "rm", "-f", "files/koog-once.json")
    with ZipFile(io.BytesIO(probe.stdout)) as evidence:
        report = json.loads(evidence.read("report.json"))
        (target / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        (target / "evidence.zip").write_bytes(probe.stdout)
        agent = report["agent"]
        if agent.get("error"):
            raise RuntimeError(agent["error"])
        assert agent["provider"] == args.provider and agent["model"] == model
        assert agent["toolChoice"] == ("auto" if args.provider == "anthropic" else "named")
        assert agent["calls"][0]["tool"] == "apply_and_simulate"
        assert agent["firstCap330"] == (scenario == "repair")
        revision = report["revision"]
        assert agent["revision"] == revision and report["spice"]["pass"] and report["board"]["errors"] == 0
        assert agent["calls"][-1]["tool"] == "route_and_export" and report["board"]["brokenErrors"] > 0
        if scenario == "repair":
            assert report["simulations"][0]["arguments"]["capNf"] == 330
            assert not report["simulations"][0]["pass"] and report["simulations"][-1]["pass"]
        for name in ["RC-P0.eprj3.zip", "RC-P0-gerber.zip"]:
            saved = subprocess.check_output(adb + ["exec-out", "run-as", package, "cat", "cache/" + name])
            assert saved == evidence.read(revision + "/" + name)
            (target / name).write_bytes(saved)
        print(args.provider, model, scenario, revision, report["spice"], "calls", len(agent["calls"]), flush=True)
