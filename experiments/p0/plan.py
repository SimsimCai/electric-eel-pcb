"""Record one DeepSeek tool call. The API key is read from the environment or a hidden prompt."""
import getpass
import json
import os
import sys
import urllib.request
from zipfile import ZipFile

prompt = "把 0–5V 信号缩到约 0–3V，低通截止约 100Hz。源阻抗 50Ω，负载 1MΩ。选上臂电阻、下臂电阻、输出对地电容。"
failed = None
failed_engines = None
if len(sys.argv) == 2:
    with ZipFile(sys.argv[1]) as evidence:
        failed = json.loads(evidence.read("report.json"))["capChange"]
        if failed["pass"]:
            raise ValueError("Repair requires a measured failing revision")
        state = json.loads(evidence.read(failed["revision"] + "/design.json"))
        failed_engines = json.loads(evidence.read("engines.json"))
    prompt += " 上一版设计与实测仿真如下。请根据数值选一次修复参数。" + json.dumps({"state": state, "result": failed}, ensure_ascii=False)
choices = {"upperOhm": [10000, 15000], "lowerOhm": [10000, 15000], "capNf": [270, 330]}
tool = {"type": "function", "function": {"name": "plan_circuit", "description": "Select a divider and shunt capacitor.",
        "parameters": {"type": "object", "properties": {k: {"type": "integer", "enum": v} for k, v in choices.items()},
                       "required": list(choices), "additionalProperties": False}}}
payload = {"model": "deepseek-flash", "messages": [{"role": "user", "content": prompt}],
           "tools": [tool], "tool_choice": {"type": "function", "function": {"name": "plan_circuit"}},
           "thinking": {"type": "disabled"}, "temperature": 0}
key = os.environ.get("DEEPSEEK_API_KEY") or getpass.getpass("DeepSeek API key: ")
req = urllib.request.Request("https://api.deepseek.com/chat/completions", data=json.dumps(payload).encode(),
                             headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"})
with urllib.request.urlopen(req, timeout=45) as response:
    result = json.load(response)
call, = result["choices"][0]["message"]["tool_calls"]
args = json.loads(call["function"]["arguments"])
if call["function"]["name"] != "plan_circuit" or args.keys() != choices.keys() or any(args[k] not in v for k, v in choices.items()):
    raise ValueError("unexpected tool or values")
print(json.dumps({"request": payload, "responseId": result["id"], "model": result["model"], "failed": failed, "failedEngines": failed_engines,
                  "toolCall": call, "arguments": args}, ensure_ascii=False, indent=2))
