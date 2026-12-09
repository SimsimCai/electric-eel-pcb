"""Record one DeepSeek tool call. The API key is read from the environment or a hidden prompt."""
import getpass
import json
import os
import urllib.request

prompt = "把 0–5V 信号缩到约 0–3V，低通截止约 100Hz。源阻抗 50Ω，负载 1MΩ。选上臂电阻、下臂电阻、输出对地电容。"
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
print(json.dumps({"request": payload, "responseId": result["id"], "model": result["model"],
                  "toolCall": call, "arguments": args}, ensure_ascii=False, indent=2))
