"""Summarize one P0 turn without copying prompts, model payloads or tool logs."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
from math import hypot, isclose
from pathlib import Path
import re
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise SystemExit("拒绝生成报告，" + message)


def compact(raw):
    # Preserve JSON.stringify number spellings, including e-7, in the revision digest.
    return re.sub(rb'"(?:[^"\\]|\\.)*"|\s+', lambda m: m[0] if m[0].startswith(b'"') else b'', raw)


def native_review(folder, revision, pins, parts):
    comparison = json.loads((folder / "comparison.json").read_bytes())
    require(revision and comparison["revision"] == revision, "原生复核版号不符")
    drc = json.loads((folder / "drc.json").read_bytes())
    cam = json.loads((folder / "cam.json").read_bytes())
    require(cam.get("revision", revision) == revision, "CAM 复核版号不符")
    nets = {}
    for pin, net in pins.items():
        nets.setdefault(net, []).append(pin)
    expected = sorted(sorted(group) for group in nets.values())
    require(expected == comparison["expected"], "复核所用的引脚网络与设计不符")
    checks = {k: comparison[k] is True for k in
              ("schemaPass", "netlistsMatch", "drcPass", "schematicEditPersisted", "cutDetected")}
    checks["netlistsMatch"] &= comparison["schematic"] == comparison["pcb"] == expected
    if parts and "code" in parts[0]:
        checks["partsMatch"] = comparison.get("partsMatch") is True and (
            {ref: row[:2] for ref, row in comparison.get("parts", {}).items()} ==
            {p["ref"]: [p["code"], p["mpn"]] for p in parts})
    checks["drcPass"] &= drc is True or drc == []
    layers = ["F_Cu.gbr", "B_Cu.gbr", "Edge_Cuts.gbr", "F_Mask.gbr", "B_Mask.gbr",
              "F_Paste.gbr", "drill-L1-L2.drl"]
    checked = {name: {k: cam.get(name, {}).get(k) for k in ("match", "objects", "maxDeltaMm")}
               for name in layers}
    checks["camMatch"] = all(row["match"] is True and row["maxDeltaMm"] <= 0.01 for row in checked.values())
    return {"revision": revision, "checks": checks, "pass": all(checks.values()), "cam": checked,
            "drcIssues": len(drc) if isinstance(drc, list) else None}


def layout_review(archive, review, design, revision, engines):
    require(review["revision"] == revision, "布局与交付版号不符")
    contract = design["testbench"].get("contract", {})
    groups = contract.get("portGroups") or [[o["net"] for o in contract.get("loads", design["testbench"].get("outputs", []))]]
    require(groups == review["groups"], "布局分组不符")
    headers = {p["ref"] for p in design["parts"] if p["kind"] == "pinheader"}
    fixed = {p["ref"] for p in design["parts"] if p["ref"] in headers and set(p["pins"]) & set(contract.get("fixedPortNets", []))}
    eligible = []
    for row in review["rounds"]:
        if "revision" not in row:
            require(row.get("rejected") and fixed.intersection(row["moved"]), "未布线方案缺少锁定冲突")
            continue
        prefix = row["revision"] + "/"
        raw = archive.read(prefix + "design.json")
        digest = sha256(b'{"design":' + compact(raw) + b',"engines":' + compact(engines) + b'}').hexdigest()
        require(digest == row["revision"], "布局候选摘要不符")
        trial = json.loads(raw)
        require(len(trial["parts"]) == len(design["parts"]), "布局改变器件数量")
        expected = [dict(p, x=q["x"], y=q["y"]) for p, q in zip(design["parts"], trial["parts"])]
        require(trial == dict(design, parts=expected), "布局改变了板框、测量条件或器件定义")
        require(all(p == q for p, q in zip(design["parts"], expected) if p["ref"] in fixed), "锁定接口发生位移")
        physical = json.loads(archive.read(prefix + "physical.json"))
        pins = [p for p in physical["pins"] if p["pin"].split(".")[0] in headers]
        spans = []
        for group in groups:
            points = [(p["x"], p["y"]) for p in pins if p["net"] in group]
            spans.append(max(hypot(x-u, y-v) for x, y in points for u, v in points))
        circuit = json.loads(archive.read(prefix + "circuit.json"))
        lengths = Counter()
        for trace in (e for e in circuit if e["type"] == "pcb_trace"):
            route = trace["route"]
            lengths[trace["connection_name"]] += sum(hypot(a["x"]-b["x"], a["y"]-b["y"]) for a, b in zip(route, route[1:]))
        require(len(spans) == len(row["spans"]) and all(abs(a-b) <= .00501 for a, b in zip(spans, row["spans"]))
                and max(row["spans"]) == row["maxSpanMm"] and abs(sum(row["spans"])/len(spans)-row["meanMaxSpanMm"]) <= .00501
                and lengths.keys() == row["lengths"].keys() and all(abs(v-row["lengths"][k]) <= .00501 for k, v in lengths.items())
                and abs(sum(lengths.values())-row["planarTraceMm"]) <= .00501
                and sum(e["type"] == "pcb_via" for e in circuit) == row["vias"], "布局测量与铜层不符")
        errors = json.loads(archive.read(prefix + "checks.json"))
        cut = json.loads(archive.read(prefix + "broken-trace.json"))
        require(len(errors) == row["errors"] and len(cut["errors"]) == row["brokenErrors"], "候选板检摘要不符")
        base = review["rounds"][0]
        longer = {n for n, mm in row["lengths"].items() if mm > base["lengths"][n]}
        require(set(row.get("longerNets", [])) == longer or errors or physical["errors"] or not cut["errors"], "变长网络记录不符")
        if errors or physical["errors"] or not cut["errors"]:
            continue
        if not base["errors"] and base["brokenErrors"] and (row["planarTraceMm"] > base["planarTraceMm"] or
                row["vias"] > base["vias"] or any(a > b for a, b in zip(row["spans"], base["spans"]))):
            continue
        eligible.append(row)
    require(eligible, "没有合格的布局")
    best = min(eligible, key=lambda r: (r["maxSpanMm"], r["meanMaxSpanMm"], r["planarTraceMm"], r["vias"]))
    require(best["revision"] == revision and best["name"] == review["selected"], "布局择优结果不符")
    require(all(n.startswith(revision + "/") for n in archive.namelist() if n.endswith(".zip")), "混入其他候选的交付文件")
    return review


def summarize(archive, native, utility):
    def read(name):
        return json.loads(archive.read(name + ".json"))

    report = read("report")
    agent = report.get("agent", {})
    calls = agent.get("calls", [])
    plan = report.get("plan", {})
    contract = plan.get("contract", {})
    revision = report.get("revision")
    simulations = report.get("simulations", [])
    require(not agent.get("revision") or agent["revision"] == revision, "模型回合与报告版号不符")
    require(agent.get("frozenContract", contract) == contract, "冻结目标与最终计划不符")
    if revision:
        require(simulations and simulations[-1]["revision"] == revision, "末次仿真版号不符")
        require(all(simulations[-1].get(k) == v for k, v in report.get("spice", {}).items()), "末次仿真结果不符")
    engines = archive.read("engines.json")
    history, previous, design, readings, corners = [], {}, {}, [], []
    for sim in simulations:
        rev = sim["revision"]
        raw = archive.read(rev + "/design.json")
        digest = sha256(b'{"design":' + compact(raw) + b',"engines":' + compact(engines) + b'}').hexdigest()
        require(digest == rev, "设计或引擎摘要不符 " + rev)
        design = json.loads(raw)
        require(design["testbench"].get("contract", {}) == contract, "设计测量合同与计划不符")
        parts = design["parts"]
        if "parts" in sim["arguments"]:
            require(sim["arguments"]["parts"] == [{k: p[k] for k in ("ref", "code", "pins")} for p in parts],
                    "仿真器件与设计不符")
        current = {p["ref"]: {k: p[k] for k in ("code", "value", "pins") if k in p} for p in parts}
        changes = [{"ref": ref, "before": previous.get(ref), "after": current.get(ref)}
                   for ref in sorted(previous.keys() | current.keys()) if previous and previous.get(ref) != current.get(ref)]
        previous = current
        readings = sim.get("readings", [])
        checks = contract.get("checks", [])
        require(len(checks) == len(readings), "测量条目数量与合同不符")
        corners = read(rev + "/tolerance") if rev + "/tolerance.json" in archive.namelist() else []
        # The measurement bench emits one run per distinct analysis, in first-use order.
        frequencies = list(dict.fromkeys(c.get("hz") for c in checks))
        runs = read(rev + "/op") if checks else []
        require(len(frequencies) == len(runs), "仿真工况数量与合同不符")
        samples = {}
        for hz, run in zip(frequencies, runs):
            samples[hz] = {p["name"].lower(): p["values"][0] for p in run["data"]}
            if hz:
                require(isclose(samples[hz]["frequency"]["real"], hz, rel_tol=1e-8), "交流频点与合同不符")
        for i, (check, row) in enumerate(zip(checks, readings)):
            sample = samples[check.get("hz")]["v(" + check["net"] + ")"]
            actual = hypot(sample["real"], sample["img"]) if check["kind"] == "ac_gain" else sample
            require(isclose(actual, row["value"], rel_tol=1e-12), "标称读数与仿真波形不符")
            values = [row["value"]]
            for point in [sim, *corners]:
                r = point["readings"][i]
                require({k: r[k] for k in ("kind", "net", "hz", "min", "max") if k in r} == check,
                        "测量节点、频率或指标不符")
                if point is not sim:
                    values.append(r["value"])
            if corners or "cornerValues" in row:
                require(corners and row.get("cornerValues") == [min(values[1:]), max(values[1:])], "容差区间不符")
            require(row["pass"] == all(check.get("min", -float("inf")) <= v <= check.get("max", float("inf"))
                                       for v in values), "测量结论与读数不符")
        if checks:
            require(sim["pass"] == all(r["pass"] for r in readings), "仿真结论与逐项指标不符")
        history.append({"revision": rev, "pass": sim["pass"], "changes": changes,
                        "passed": sum(r["pass"] for r in readings), "total": len(readings),
                        "failed": [r for r in readings if not r["pass"]], "corners": len(corners)})

    parts = design.get("parts", [])
    pins = {f"{p['ref']}.{i}": net for p in parts for i, net in enumerate(p["pins"], 1)}
    candidates = {p["code"]: p for search in report.get("searches", []) for group in search["groups"]
                  for p in group["candidates"]}
    bom = {}
    for p in parts:
        code = p.get("code", p["ref"])
        source = candidates.get(code, {})
        row = bom.setdefault(code, {"kind": p["kind"], "mpn": p.get("mpn"), "footprint": p.get("footprint"),
                                    "parameters": source.get("parameters"), "refs": [],
                                    "matched": bool(source) and source["mpn"] == p["mpn"]})
        row["refs"].append(p["ref"])
    hardware = len(parts) == len(previous) == contract.get("partCount", len(parts))
    ports = Counter(tuple(p["pins"]) for p in parts if p["kind"] == "pinheader")
    hardware &= not (Counter(map(tuple, contract.get("ports", []))) - ports)
    for req in contract.get("requiredParts", []):
        n = sum(p["kind"] == req["kind"] and ("net" not in req or req["net"] in p["pins"]) and
                ("value" not in req or abs(p["value"] / req["value"] - 1) < 1e-9) for p in parts)
        hardware &= n == req["count"] if req.get("exact") else n >= req["count"]

    board, artifacts = None, {}
    if revision:
        prefix = revision + "/"
        b = report.get("board")
        if b:
            physical = read(prefix + "physical")
            checks = read(prefix + "checks")
            broken = read(prefix + "broken-trace")
            traces = {e["pcb_trace_id"] for e in read(prefix + "circuit") if e["type"] == "pcb_trace"}
            require(broken["removedTrace"] in traces, "断线反测的走线不属于该版 PCB")
            require(len(checks) == b["errors"] and len(broken["errors"]) == b["brokenErrors"]
                    and broken["removedTrace"] == b["removedTrace"], "板检记录与摘要不符")
            actual = {p["pin"]: p["net"] for p in physical["pins"]}
            board = {"errors": len(checks), "brokenErrors": len(broken["errors"]), "removedTrace": b["removedTrace"],
                     "physicalErrors": len(physical["errors"]), "pins": len(actual), "layers": b["layers"],
                     "pass": not checks and not physical["errors"] and actual == pins and
                     len(physical["pins"]) == len(pins) and bool(broken["errors"])}
        for filename in ("RC-P0.eprj3.zip", "RC-P0-gerber.zip"):
            if prefix + filename in archive.namelist():
                content = archive.read(prefix + filename)
                with ZipFile(BytesIO(content)) as product:
                    require(product.testzip() is None, "导出文件损坏")
                    if filename.endswith("gerber.zip"):
                        require(board and sorted(product.namelist()) == sorted(board["layers"]), "制造文件层清单不符")
                    else:
                        require({"RC-P0.eprj3", "sch/Schematic1/P1.esch2", "pcb/PCB1.epcb2"} <= set(product.namelist()),
                                "原生工程文件不全")
                artifacts[filename] = {"bytes": len(content), "sha256": sha256(content).hexdigest()}

    placement = layout_review(archive, report["layoutReview"], design, revision, engines) if artifacts and report.get("layoutReview") else None
    review = native_review(native, revision, pins, parts) if native else None
    audit = None
    if utility:
        data = json.loads(utility.read_bytes())
        require(revision and data["revision"] == revision, "逐件移除审计版号不符")
        require(data["baseline"] == [{k: v for k, v in r.items() if k != "cornerValues"} for r in readings]
                and data["totalParts"] == len(parts) and data["tested"] == len(parts) - sum(ports.values()),
                "移除审计基线或器件数量不符")
        audit = {k: data[k] for k in ("revision", "tested", "counts", "refs", "epsilon")}
    pending = ["顶层丝印需目检，未核实实板加工、焊接与台架测量。"]
    if not review:
        pending.append("未附同版原生工程与 CAM 独立复核。")
    else:
        pending.append("DRC 和 CAM 结果按同目录 comparison.json 关联，无单独版号。")
    if not audit:
        pending.append("未附逐件移除审计。")
    if parts and not all(row["matched"] for row in bom.values()):
        pending.append("部分器件缺少同回合目录检索依据。")
    if not corners:
        pending.append("未记录容差角。")
    elif len(corners) == 8:
        pending.append("8 组容差角未覆盖各器件独立偏差的全部组合。")
    spice = report.get("spice", {})
    exported = (revision and agent.get("revision") == revision and not agent.get("error") and not agent.get("hold")
                and report.get("delivery") not in ("FAILED", "HELD")
                and hardware and spice.get("pass") is True and board and board["pass"] and len(artifacts) == 2)
    status = "HELD" if agent.get("hold") else "FAILED"
    if exported:
        status = "UNVERIFIED" if not review else "PASS" if review["pass"] else "FAILED"
    if contract and design.get("layout") and spice.get("pass"):
        if len({(c["upper"], c["lower"], c["cap"]) for c in corners}) != 8 or not all(c["pass"] for c in corners):
            status = "FAILED"
            pending.append("整板分组容差复核缺失或有失败点。")
    if audit and (audit["counts"]["invalidReading"] or audit["counts"]["redundant"]):
        pending.append("逐件移除发现读数失效或冗余，需复查器件作用。")
        if status == "PASS":
            status = "UNVERIFIED"
    return {"status": status, "mode": report.get("mode"), "delivery": report.get("delivery"), "revision": revision,
            "wish": agent.get("wish"), "plan": plan, "frozen": "frozenContract" in agent,
            "model": {k: agent.get(k) for k in ("provider", "framework", "model", "responseModel")},
            "toolCounts": Counter(c["tool"] for c in calls), "toolCalls": len(calls),
            "toolSteps": [{k: c[k] for k in ("tool", "responseModel", "elapsedMs") if k in c} for c in calls],
            "repairFrom": agent.get("repairFrom"), "agentError": bool(agent.get("error")),
            "history": history, "readings": readings, "layout": design.get("layout"),
            **({"layoutReview": placement} if placement else {}),
            "spice": {k: v for k, v in spice.items() if k != "readings" and (k in ("outputs", "ledBias")
                      or isinstance(v, (float, int)))},
            "partCount": len(parts), "interfaces": sum(ports.values()), "hardware": hardware if parts else None,
            "bom": bom, "board": board, "artifacts": artifacts, "native": review, "utility": audit,
            "unverified": pending}


def markdown(data):
    mode = {"koog-live": "实时调用", "offline-replay": "离线回放", "offline-sample": "离线示例",
            "local-substitution": "本地换料"}.get(data["mode"], "来源未记录")
    verdict = {"PASS": "归档及独立复核通过", "UNVERIFIED": "待复核", "FAILED": "未通过", "HELD": "暂缓导出"}
    mark = {True: "通过", False: "未通过", None: "未测"}
    model, history = data["model"], data["history"]
    lines = [f"# P0 验收报告 · {verdict[data['status']]}", "",
             f"{mode} · {data['status']} · 原回合交付标记 {data['delivery']}",
             "", "最终版号　" + (data["revision"] or "无，以下仅列已有诊断结果"),
             "", "## 需求与调用", "", data["wish"] or "无原始愿望，按归档测量计划复核。", ""]
    if model["provider"]:
        lines += [f"{model['provider']} · 请求模型 {model['model']} · 返回模型 {model['responseModel'] or '未记录'}", ""]
    tools = "、".join(f"{tool} × {count}" for tool, count in data["toolCounts"].items())
    lines += [f"记录工具调用 {data['toolCalls']} 次　{tools}".rstrip(), ""]
    if data["agentError"]:
        lines += ["模型或工具执行出错，回合未完成。", ""]
    contract = data["plan"].get("contract")
    if contract:
        src = contract["source"]
        loads = "、".join(f"{v:,} Ω × {n}" for v, n in Counter(l["ohms"] for l in contract["loads"]).items())
        lines += [f"{'冻结目标' if data['frozen'] else '测量计划'} · {src['net']} 输入 {src['dcV']:g} V，"
                  f"源阻抗 {src['resistanceOhm']:g} Ω，负载 {loads or '无'}，共 {len(contract['checks'])} 项指标。", ""]
    lines += ["## 版本与仿真", ""]
    if data["repairFrom"]:
        lines += ["续修来源　" + data["repairFrom"], ""]
    if not history:
        lines += ["未取得仿真结果。", ""]
    for i, sim in enumerate(history):
        label = ("续修基线" if data["repairFrom"] else "首版") if i == 0 else (
            f"修复 {i}" if sim["changes"] else "同版复测")
        if data["mode"] == "offline-replay":
            label = "回放样本"
        score = f" · {sim['passed']}/{sim['total']} 项达标" if sim["total"] else ""
        lines += [f"- {label} · {mark[sim['pass']]}{score} · {sim['corners']} 组容差角 · {sim['revision']}"]
        if sim["changes"]:
            lines += ["  - 改动位号　" + "、".join(c["ref"] for c in sim["changes"])]
    lines += ["", "## 器件与接口", "",
              f"实物 {data['partCount']} 件，含 {data['interfaces']} 个接口。硬件约束核对{mark[data['hardware']]}。", ""]
    if data["bom"]:
        lines += ["| 料号 | 型号 | 封装 | 同回合目录依据 | 数量 | 位号 |", "|---|---|---|---|---:|---|"]
        for code, p in data["bom"].items():
            basis = p["parameters"] if p["matched"] else "未匹配"
            lines.append(f"| {code} | {p['mpn'] or '—'} | {p['footprint'] or '—'} | {basis} | "
                         f"{len(p['refs'])} | {', '.join(p['refs'])} |")
    if data["readings"]:
        lines += ["", "## 末次仿真读数", "", "| 网络 | 项目 | 要求 | 标称 | 容差范围 | 结果 |",
                  "|---|---|---|---:|---:|---|"]
        for r in data["readings"]:
            kind = "直流电压 V" if r["kind"] == "dc_voltage" else f"{r['hz']:g} Hz 增益"
            bounds = "，".join(sign + str(r[k]) for k, sign in (("min", "≥"), ("max", "≤")) if k in r)
            values = " – ".join(f"{v:.7g}" for v in r.get("cornerValues", []))
            lines.append(f"| {r['net']} | {kind} | {bounds} | {r['value']:.7g} | {values or '未测'} | {mark[r['pass']]} |")
    elif data["spice"].get("outputs"):
        lines += ["", "## 末次仿真读数", "", "| 网络 | 满量程 V | 截止频率 Hz | 结果 |", "|---|---:|---:|---|"]
        for r in data["spice"]["outputs"]:
            lines.append(f"| {r['net']} | {r['full']:.4f} | {r.get('cutoff') or '—'} | {mark[r['pass']]} |")
    elif data["spice"]:
        lines += ["", "末次仿真　" + json.dumps(data["spice"], ensure_ascii=False)]
    if data.get("layoutReview"):
        review = data["layoutReview"]
        titles = {"original": "原版", "aligned": "接口对齐", "inside": "接口朝内"}
        lines += ["", "## 布局择优", "", f"本机评价与重布用时 {review['elapsedMs']} ms。优先缩短最大组内跨度。",
                  "", "| 方案 | 最大跨度 mm | 平均跨度 mm | 平面线长 mm | 过孔 | 结果 |", "|---|---:|---:|---:|---:|---|"]
        for r in review["rounds"]:
            reason = r.get("rejected", "入选").replace("maxSpanMm", "最大组内跨度").replace("meanMaxSpanMm", "平均组内跨度")
            lines.append(f"| {titles[r['name']]} | {r.get('maxSpanMm','—')} | {r.get('meanMaxSpanMm','—')} | "
                         f"{r.get('planarTraceMm','—')} | {r.get('vias','—')} | {reason} |")
        chosen = next(r for r in review["rounds"] if r.get("revision") == data["revision"])
        lines += ["", "入选版较原版变长的网络　" + ("、".join(chosen["longerNets"]) or "无")]
    lines += ["", "## 板检与独立复核", ""]
    if data["layout"]:
        lines += [f"- 板框 {data['layout']['width']} × {data['layout']['height']} mm"]
    b = data["board"]
    if b:
        lines += [f"- 板检{mark[b['pass']]}。{b['pins']} 个物理引脚，板检错误 {b['errors']} 个，连通错误 {b['physicalErrors']} 个。",
                  f"- 移除 {b['removedTrace']} 后检出 {b['brokenErrors']} 个错误。"]
    else:
        lines += ["- 无板检结果。"]
    if data["native"]:
        labels = {"schemaPass": "原生格式", "netlistsMatch": "三方网表", "drcPass": "原生 DRC",
                  "schematicEditPersisted": "原理图编辑保存", "cutDetected": "原生断线反测",
                  "partsMatch": "器件身份", "camMatch": "CAM 七层比对"}
        lines += [f"- {labels[k]}　{mark[v]}" for k, v in data["native"]["checks"].items()]
        if data["native"]["checks"]["camMatch"]:
            worst = max(x["maxDeltaMm"] for x in data["native"]["cam"].values())
            lines += [f"- CAM 最大偏差 {worst:.7f} mm，限值 0.01 mm。"]
    if data["utility"]:
        c = data["utility"]["counts"]
        lines += [f"- 单独移除 {data['utility']['tested']} 颗非接口器件。硬件或引脚不符 {c['hardwareOrPin']}，"
                  f"读数失效 {c['invalidReading']}，指标失败 {c['failedChecks']}，仅改变读数 {c['changedOnly']}，"
                  f"所测工况下冗余 {c['redundant']}。硬件与测量统计可重叠，移除时忽略固定总件数。"]
    lines += ["", "## 文件 SHA-256", "", "- 回合 ZIP　" + data["archiveSha256"]]
    lines += [f"- {name}　{info['sha256']}" for name, info in data["artifacts"].items()]
    if not data["artifacts"]:
        lines += ["- 未交付工程和制造文件。"]
    lines += ["", "## 未验证项与限制", ""] + ["- " + s for s in data["unverified"]]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--native", type=Path, help="verify_native directory with comparison, drc and cam JSON")
    parser.add_argument("--utility", type=Path, help="verify_utility.mjs JSON output")
    args = parser.parse_args()
    raw = args.archive.read_bytes()
    with ZipFile(BytesIO(raw)) as evidence:
        result = summarize(evidence, args.native, args.utility)
    result["archiveSha256"] = sha256(raw).hexdigest()
    text = markdown(result)
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "acceptance.md").write_text(text, encoding="utf-8")
    (args.output / "acceptance.json").write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(result["status"], result["revision"] or "-", args.output)
