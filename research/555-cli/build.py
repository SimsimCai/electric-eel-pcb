"""Build or inspect the 555 board using the installed EasyEDA Pro desktop CLI."""
import argparse
import base64
import json
import time
from pathlib import Path
from subprocess import run
from zipfile import ZipFile, ZIP_DEFLATED

here = Path(__file__).resolve().parent
design = json.loads((here / "design.json").read_text())
parser = argparse.ArgumentParser()
parser.add_argument("step", choices=["init", "sch", "place", "route", "pack", "audit", "cut"])
parser.add_argument("work", type=Path)
args = parser.parse_args()
work = args.work.resolve()
folder = work / "project"
index = folder / "Eel-555.eprj3"


def dump(name, obj):
    (work / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n")


def cli(*args):
    raw = run(["lceda-pro", *map(str, args)], capture_output=True, text=True, timeout=180)
    if not raw.stdout.strip():
        raise RuntimeError(raw.stderr[-1000:])
    reply = json.loads(raw.stdout)
    if not reply["ok"]:
        raise RuntimeError(reply["error"])
    return reply.get("value")


if args.step == "init":
    folder.mkdir(parents=True, exist_ok=False)
    with ZipFile(here / "../../experiments/p0/page/blank.zip") as z:
        z.extractall(folder)
    old = folder / "RC-P0.eprj3"
    manifest = json.loads(old.read_text())
    manifest.update(name="Eel-555", content="TLC555 rechargeable breathing light")
    manifest["config"]["defaultSheet"] = manifest["default_sheet"]
    index.write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    old.unlink()
    for path in [*folder.rglob("*.esch2"), *folder.rglob("*.epcb2")]:
        lines = path.read_text().splitlines(keepends=True)
        start = max(i for i, line in enumerate(lines) if line.startswith('{"type":"DOCHEAD"'))
        records = []
        for line in lines[start:]:
            h, b = line.rstrip("\r\n").split("||", 1)
            b = b.removesuffix("|")
            records.append((json.loads(h), json.loads(b) if b else {}, line))
        owners = {b["parentId"] for h, b, _ in records if h["type"] == "ATTR"
                  and b["key"] == "Designator" and b["value"] in {"J1","R1","R2","C1"}}
        assert len(owners) == 4
        path.write_text("".join(lines[:start] + [line for h, b, line in records
            if h.get("id") not in owners and b.get("parentId") not in owners
            and not (h["type"] == "PAD_NET" and json.loads(h["id"])[1] in owners)]))
    raise SystemExit(0)

if args.step == "pack":
    # The client may restore the sample's old default sheet when saving. Set both
    # entry points to the only real page in the closed archive's manifest.
    manifest = json.loads(index.read_text())
    page, = manifest["profile"]["sheets"]
    manifest["config"]["defaultSheet"] = manifest["default_sheet"] = page
    with ZipFile(work / "Eel-555.eprj3.zip", "w", ZIP_DEFLATED) as z:
        z.writestr(index.name, json.dumps(manifest, ensure_ascii=False, indent=2))
        for path in sorted(folder.rglob("*")):
            if not path.is_file() or path == index:
                continue
            if path.suffix != ".epcb2":
                z.write(path, path.relative_to(folder))
                continue
            # Same persisted display defaults as experiments/p0/native.js.
            lines = path.read_text().splitlines(keepends=True)
            start = max(i for i,line in enumerate(lines) if line.startswith('{"type":"DOCHEAD"'))
            defaults = {}
            for i in range(start,len(lines)):
                head, body = lines[i].rstrip("\r\n").split("||",1)
                h = json.loads(head)
                if h["type"] not in {"PREFERENCE","PRIMITIVE"}:
                    continue
                b = json.loads(body.removesuffix("|"))
                if h["type"] == "PREFERENCE":
                    b.setdefault("preferenceConfig","")
                else:
                    kind = json.loads(h["id"])[1]
                    if "display" in b:
                        defaults[kind] = b["display"]
                    else:
                        b["display"] = True if kind == "DRC" else defaults[kind]
                lines[i] = head+"||"+json.dumps(b,ensure_ascii=False,separators=(",",":"))+"|\n"
            z.writestr(str(path.relative_to(folder)), "".join(lines))
    raise SystemExit(0)

if args.step == "audit":
    schema = [cli("format", "validate", "--file", next(folder.rglob("*." + ext))) for ext in ("esch2","epcb2")]
    dump("schema.json", schema)
sid = cli("open", "--path", index, "--headless", "true")["sessionId"]


def invoke(code):
    return cli("invoke", "--session", sid, "--code", code)


try:
    for _ in range(25):
        boards = invoke("await eda.dmt_Project.waitForReady();return await eda.dmt_Board.getAllBoardsInfo()")
        if boards:
            break
        time.sleep(0.5)
    board, = boards
    def show(uuid):
        if not invoke("const t=await eda.dmt_EditorControl.openDocument(" + json.dumps(uuid)
                      + ");return await eda.dmt_EditorControl.waitForDocumentReady(t)"):
            raise RuntimeError("Document not ready")
    page = board["schematic"]["page"][0]
    identity = dict(projectId=board["parentProjectUuid"], schematicName=board["schematic"]["name"], pageName=page["name"])
    start = "const id=" + json.dumps(identity) + ";const design=" + json.dumps(design) + ";"
    if args.step in ("sch", "audit", "cut"):
        show(page["uuid"])
    if args.step == "sch":
        dump("placed-symbols.json", invoke(start + (here / "schematic.js").read_text()))
    elif args.step == "audit":
        dump("sch-netlist.json", json.loads(invoke("return await eda.sch_Netlist.getNetlist('JLCEDA')")))
    elif args.step == "cut":
        invoke(start + "const r=await eda.sch_SourcePrimitiveText.add({...id,x:80,y:100,text:'EEL555_EDIT_TEST'});"
               "if(!r.ok)throw Error(JSON.stringify(r.error));"
               "const p=await eda.sch_SourceDocument.waitForPersistReady({projectId:id.projectId,timeoutMs:30000});"
               "if(!p.ok)throw Error(JSON.stringify(p.error));return r.value")
    if args.step != "sch":
        show(board["pcb"]["uuid"])
    if args.step == "place":
        dump("placement.json", invoke(start + (here / "placement.js").read_text()))
    if args.step == "route":
        job = invoke("return await eda.pcb_Document.startAutoRouting({optimization:2,existingPrimitiveMode:'keep',"
                     "engineConfig:{skipNets:['VBUS'],layers:[{id:1,dir:'V'},{id:2,dir:'H'}]}})")["jobId"]
        statuses = []
        for _ in range(120):
            status = invoke("return await eda.pcb_Document.getAutoJobStatus(" + json.dumps(job) + ")")
            statuses.append(status)
            if status.get("status", status.get("state")) in ("completed","failed","cancelled"):
                break
            time.sleep(1)
        dump("route-status.json", statuses)
        if statuses[-1].get("status", statuses[-1].get("state")) != "completed":
            raise RuntimeError(statuses[-1])
        invoke("return await eda.pcb_Document.save()")
    if args.step == "audit":
        dump("pcb-netlist.json", json.loads(invoke("return await eda.pcb_Net.getNetlist()")))
        dump("drc.json", invoke("return await eda.pcb_Drc.check(true,false,true)"))
        dump("ratlines.json", invoke("return await eda.pcb_Document.getRatlines()"))
        dump("copper.json", invoke("return {lines:(await eda.pcb_PrimitiveLine.getAll()).length,"
                                   "vias:(await eda.pcb_PrimitiveVia.getAll()).length}"))
        data = invoke("const f=await eda.pcb_ManufactureData.getGerberFile();"
                      "return btoa(Array.from(new Uint8Array(await f.arrayBuffer()),x=>String.fromCharCode(x)).join(''))")
        (work / "cam.zip").write_bytes(base64.b64decode(data, validate=True))
    if args.step == "cut":
        dump("cut.json", invoke("const lines=(await eda.pcb_PrimitiveLine.getAll()).filter(l=>l.getState_Net()==='CC1');"
                                "if(!lines.length)throw Error('No CC1 copper');"
                                "for(const l of lines)if(!await eda.pcb_PrimitiveLine.delete(l.getState_PrimitiveId()))throw Error('cut');"
                                "await eda.pcb_Document.save();return {removed:lines.length}"))
finally:
    cli("session", "close", "--session", sid, "--destroy", "true")
