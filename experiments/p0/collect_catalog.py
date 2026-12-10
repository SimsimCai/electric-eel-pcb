"""Build a local component catalogue from an unconnected copy using JLCEDA Pro."""
import json
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

page = Path(__file__).parent / "page"
output = Path(sys.argv[1])
output.mkdir(parents=True, exist_ok=True)


def cli(*args):
    proc = subprocess.run(["lceda-pro", *map(str, args)], capture_output=True, timeout=90)
    result = json.loads(proc.stdout)
    if not result["ok"]:
        raise RuntimeError(result["error"])
    return result["value"]


# Queries describe catalogue coverage. No circuit pin assignments are collected here.
with tempfile.TemporaryDirectory() as work:
    root = Path(work)
    with ZipFile(page / "blank.zip") as z:
        names = z.namelist()
        z.extractall(root)
    sid = cli("open", "--path", root / "RC-P0.eprj3", "--headless", "true")["sessionId"]

    def invoke(code):
        return cli("invoke", "--session", sid, "--code", code)

    try:
        for _ in range(25):
            boards = invoke("await eda.dmt_Project.waitForReady();return await eda.dmt_Board.getAllBoardsInfo()")
            if isinstance(boards,list) and len(boards)==1:
                break
            time.sleep(0.5)
        else:
            raise RuntimeError("Temporary catalogue project did not become ready")
        b = boards[0]
        pins = {"J1": ("pinheader",0), "R1": ("resistor",10000), "R2": ("resistor",15000), "C1": ("capacitor",270e-9)}
        source = {}
        for ref, query, code, kind, value in [
            ("C2","08055C334KAT2A","C597414","capacitor",330e-9),
            ("C3","08053C104KAT4A","C2174064","capacitor",100e-9),
            ("C4","C2012X7R1C474KT000N","C694187","capacitor",470e-9),
            ("R3","TC0325F2202T5E","C126297","resistor",22000),
            ("D1","150060RS75000","C3030991","led",0),
            ("Q1","CSD13381F4","C179868","mosfet",0),
            ("R5","0603WAF1001T5E","C21190","resistor",1000),
            ("C5","C0805C334J4RAC7800","C599915","capacitor",330e-9),
        ]:
            rows = invoke("return (await eda.lib_Device.search(" + json.dumps(query) +
                          ",undefined,undefined,undefined,100,1)).map(x=>({name:x.name,code:x.supplierId,"
                          "footprint:x.footprint?.name,libraryUuid:x.libraryUuid,description:x.description}))")
            match = next((x for x in rows if x.get("code") == code and x["name"] == query),None)
            if not match:
                raise ValueError(f"No matching component for {query} / {code}")
            opts = dict(projectId=b["pcb"]["parentProjectUuid"], schematicName=b["schematic"]["name"],
                        pageName=b["schematic"]["page"][0]["name"], designator=ref, name=match["name"],
                        libraryUuid=match["libraryUuid"], x=200 + len(source)*110, y=420)
            placed = invoke("return await eda.sch_SourcePrimitiveComponent.add(" + json.dumps(opts) + ")")
            if not placed["ok"]:
                raise RuntimeError(placed)
            pins[ref] = kind,value
            source[ref] = dict(query=query, **match)
            print(query, match["code"], match["name"], flush=True)
        pcb = json.dumps(b["pcb"]["uuid"])
        invoke("const t=await eda.dmt_EditorControl.openDocument(" + pcb + ");"
               "await eda.dmt_EditorControl.waitForDocumentReady(t);"
               "if(!await eda.pcb_Document.importChanges(undefined,true))throw Error('Import failed');"
               "return await eda.pcb_Document.save()")
    finally:
        cli("session","close","--session",sid,"--destroy","true")

    def records(filename):
        docs = {}
        for line in (root / filename).read_text().split("\n"):
            if not line:
                continue
            h, body = line.split("||",1)
            h = json.loads(h)
            body = json.loads(body.rstrip("|")) if body.rstrip("|") else {}
            if h["type"] == "DOCHEAD":
                current = []
                docs[body["uuid"]] = current
            current.append((h,body))
        return docs, current

    sch, sheet = records("sch/Schematic1/P1.esch2")
    pcb, board = records("pcb/PCB1.epcb2")
    entries = []
    for ref,(kind,value) in pins.items():
        def attrs(doc):
            owner = next(b["parentId"] for h,b in doc if h["type"] == "ATTR" and b.get("key") == "Designator" and b.get("value") == ref)
            return {b["key"]:b["value"] for h,b in doc if h["type"]=="ATTR" and b.get("parentId")==owner}
        sa, pa = attrs(sheet), attrs(board)
        device = next(b for h,b in sch[sa["Device"]] if h["type"]=="META")
        props = device["attributes"]
        anchors = []
        pin_names = {}
        symbol = sch[sa["Symbol"]]
        for h,b in symbol:
            if h["type"]=="PIN":
                num = next(p["value"] for a,p in symbol if a["type"]=="ATTR" and p.get("parentId")==h["id"] and p["key"]=="Pin Number")
                anchors.append([int(num), b["x"], b["y"], b["rotation"]])
                pin_names[num] = next(p["value"] for a,p in symbol if a["type"]=="ATTR" and p.get("parentId")==h["id"] and p["key"]=="Pin Name")
        pads = [b for h,b in pcb[pa["Footprint"]] if h["type"]=="PAD"]
        anchors.sort()
        pads.sort(key=lambda b:int(b["num"]))
        assert [str(p[0]) for p in anchors] == [p["num"] for p in pads] == list(map(str,range(1,len(pads)+1)))
        code = props["Supplier Part"]
        if ref in source:
            assert code == source[ref]["code"]
        entries.append(dict(code=code, kind=kind, value=value, mpn=props["Manufacturer Part"], sample=ref,
                            footprint=props["Supplier Footprint"], parameters=props["LCSC Part Name"],
                            datasheet=props.get("Datasheet"), anchors=anchors, pads=pads,
                            search=source.get(ref,{}).get("query","P0")))
        if kind in ("led","mosfet"):
            roles = [pin_names[p["num"]] for p in pads]
            model_ports = {"led":["A","K"], "mosfet":["D","G","S"]}[kind]
            assert sorted(roles) == sorted(model_ports)
            entries[-1].update(pinRoles=roles, modelPins=[roles.index(role)+1 for role in model_ports])
    assert not any(h["type"]=="WIRE" for h,_ in sheet)
    assert not any(h["type"] in ("LINE","VIA") for h,_ in board)
    (output/"catalog.json").write_text(json.dumps(entries,ensure_ascii=False,indent=2)+"\n")
    with ZipFile(output/"catalog-library.zip","w",ZIP_DEFLATED) as out:
        for name in names:
            out.write(root/name,name)
