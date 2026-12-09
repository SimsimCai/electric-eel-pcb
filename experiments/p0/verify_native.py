"""Verify one emulator evidence ZIP on a Mac with lceda-pro on PATH."""
import base64
import io
import json
from pathlib import Path
import subprocess
import sys
import time
from zipfile import ZipFile

archive, output = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
output.mkdir(parents=True, exist_ok=False)
folder = output / "RC-P0"
with ZipFile(archive) as source:
    report = json.loads(source.read("report.json"))
    revision = report["revision"]
    design = json.loads(source.read(revision + "/design.json"))
    with ZipFile(io.BytesIO(source.read(revision + "/RC-P0.eprj3.zip"))) as project:
        project.extractall(folder)

def cli(*args):
    response = subprocess.run(["lceda-pro", *map(str, args)], capture_output=True, text=True, timeout=90)
    body = json.loads(response.stdout)
    if not body["ok"]:
        raise RuntimeError(body["error"])
    return body["value"]

def log(name, data):
    (output / (name + ".json")).write_text(json.dumps(data, ensure_ascii=False, indent=2))

def partitions(data):
    groups = {}
    for part in json.loads(data)["components"].values():
        for p in part["pinInfoMap"].values():
            pin = part["props"]["Designator"] + "." + p["number"]
            groups.setdefault(p["net"] or ("open-" + pin), []).append(pin)
    return sorted(sorted(pins) for pins in groups.values())

schema = [cli("format", "validate", "--file", next(folder.rglob("*." + ext))) for ext in ["esch2", "epcb2"]]
log("schema", schema)
index = folder / "RC-P0.eprj3"
def open_copy():
    sid = cli("open", "--path", index, "--headless", "true")["sessionId"]
    for _ in range(20):
        ready = cli("invoke", "--session", sid, "--code",
                    "await eda.dmt_Project.waitForReady();return await eda.dmt_Board.getAllBoardsInfo()")
        if isinstance(ready, list) and len(ready) == 1:
            return sid
        time.sleep(0.5)
    raise RuntimeError("Native Board1 did not become ready")

session = open_copy()
cli("session", "close", "--session", session, "--destroy", "true")
session = open_copy()
def invoke(code):
    return cli("invoke", "--session", session, "--code", code)

try:
    board, = invoke("return await eda.dmt_Board.getAllBoardsInfo()")
    def show(uuid):
        invoke("return await eda.dmt_EditorControl.openDocument(" + json.dumps(uuid) + ")")
    show(board["schematic"]["page"][0]["uuid"])
    sch = invoke("return await eda.sch_Netlist.getNetlist('JLCEDA')")
    show(board["pcb"]["uuid"])
    pcb = invoke("return await eda.pcb_Net.getNetlist()")
    drc = invoke("return await eda.pcb_Drc.check(true,false,true)")
    log("schematic-netlist", json.loads(sch))
    log("pcb-netlist", json.loads(pcb))
    log("drc", drc)
    gerber = invoke("const f=await eda.pcb_ManufactureData.getGerberFile(); const b=new Uint8Array(await f.arrayBuffer());return btoa(Array.from(b,x=>String.fromCharCode(x)).join(''))")
    (output / "native-cam.zip").write_bytes(base64.b64decode(gerber, validate=True))
    expected = {}
    for p in design["parts"]:
        for i, net in enumerate(p["pins"], 1):
            expected.setdefault(net, []).append(p["ref"] + "." + str(i))
    wanted = sorted(sorted(pins) for pins in expected.values())
    sch_groups, pcb_groups = partitions(sch), partitions(pcb)
    checks = {"revision": revision, "expected": wanted, "schematic": sch_groups, "pcb": pcb_groups,
              "netlistsMatch": sch_groups == pcb_groups == wanted, "schemaPass": all(r["ok"] for r in schema),
              "drcPass": drc == [] or drc is True}
    if design.get("catalog"):
        def identities(data):
            return {p["props"]["Designator"]: [p["props"].get(k) for k in ("Supplier Part","Manufacturer Part","Unique ID","Channel ID")]
                    for p in json.loads(data)["components"].values()}
        schematic_parts, pcb_parts = identities(sch), identities(pcb)
        bom = {p["ref"]:[p["code"],p["mpn"]] for p in design["parts"]}
        checks["parts"] = pcb_parts
        checks["partsMatch"] = (schematic_parts == pcb_parts and
                                {k:v[:2] for k,v in pcb_parts.items()} == bom and
                                all(len({v[i] for v in pcb_parts.values() if v[i]}) == len(bom) for i in (2,3)))
    # Prove editing on the extracted copy, after all checks of the untouched archive.
    show(board["schematic"]["page"][0]["uuid"])
    invoke("await eda.sch_PrimitiveText.create(50,50,'P0_EDIT_CHECK');return await eda.sch_Document.save()")
    show(board["pcb"]["uuid"])
    # A short fanout segment can lie entirely inside the header pad.
    removed = invoke("""
        const lines = (await eda.pcb_PrimitiveLine.getAll()).filter(line => line.getState_Net() === 'IN');
        if (!lines.length) throw Error('Missing IN track');
        const ids = lines.map(line => line.getState_PrimitiveId());
        for (const id of ids) if (!await eda.pcb_PrimitiveLine.delete(id)) throw Error('Cut failed');
        await eda.pcb_Document.save();
        return ids
    """)
    cli("session", "close", "--session", session, "--destroy", "true")
    session = open_copy()
    show(board["schematic"]["page"][0]["uuid"])
    after = invoke("return await eda.sch_Netlist.getNetlist('JLCEDA')")
    show(board["pcb"]["uuid"])
    cut = invoke("return await eda.pcb_Drc.check(true,false,true)")
    log("edited-copy", {"removedSegments": removed, "drc": cut, "schematicConnectivity": partitions(after)})
    checks["schematicEditPersisted"] = "P0_EDIT_CHECK" in next(folder.rglob("*.esch2")).read_text()
    checks["cutDetected"] = isinstance(cut, list) and bool(cut) and partitions(after) == wanted
    log("comparison", checks)
    print(json.dumps(checks))
finally:
    cli("session", "close", "--session", session, "--destroy", "true")
if not checks.get("partsMatch",True) or not all(checks[k] for k in ("netlistsMatch", "schemaPass", "drcPass", "schematicEditPersisted", "cutDetected")):
    sys.exit(1)
