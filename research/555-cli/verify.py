"""Gate delivery on native reopens, the disconnected control, SPICE and independent CAM."""
import csv
import hashlib
import json
import shutil
import sys
from collections import defaultdict
from math import dist
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

from gerbonara import GerberFile, ExcellonFile

build, good, cut, delivery = map(Path, sys.argv[1:])
here = Path(__file__).resolve().parent
design = json.loads((here/"design.json").read_text())
def read(path, name):
    return json.loads((path/(name+".json")).read_text())

def netlist(path, name):
    components = list(read(path,name)["components"].values())
    parts = {c["props"]["Designator"]: c["props"] for c in components}
    assert len(parts) == len(components)
    pins = {c["props"]["Designator"]+"."+p["number"]:p["net"] or None
            for c in components for p in c["pinInfoMap"].values()}
    return parts, pins

expected = {p["ref"]+"."+pin:net for p in design["parts"] for pin,net in p["pins"].items()}
sch, spin = netlist(good,"sch-netlist")
pcb, ppin = netlist(good,"pcb-netlist")
assert spin == ppin == expected and set(pcb) == set(sch) == {p["ref"] for p in design["parts"]}
bom = defaultdict(list)
for p in design["parts"]:
    ref = p["ref"]
    for props in (sch[ref],pcb[ref]):
        assert (props["Supplier Part"],props["Manufacturer Part"]) == (p["code"],p["name"])
        if "value" in p:
            assert props["Value"].removesuffix("Ω").removesuffix("F") == p["value"]
    assert sch[ref]["FootprintName"] == pcb[ref]["FootprintName"]
    bom[(p["code"],p["name"],pcb[ref]["FootprintName"],pcb[ref].get("Value",""))].append(ref)
assert read(good,"drc") == [] and read(good,"ratlines") == {"items":[],"hasMore":False,"total":0}
assert all(d["ok"] for d in read(good,"schema"))
assert all(d["ok"] for d in read(cut,"schema"))
negative = read(cut,"drc")
assert read(cut,"cut")["removed"] > 0 and read(cut,"ratlines")["total"] > 0
assert any(g["name"]=="Connection Error" and any(t["name"]=="CC1" for t in g["list"]) for g in negative)
assert netlist(cut,"sch-netlist")[1] == expected
assert "EEL555_EDIT_TEST" in next((cut/"project").rglob("*.esch2")).read_text()
sim = read(good,"transient")
assert sim["designSHA256"] == hashlib.sha256((here/"design.json").read_bytes()).hexdigest()
assert len(sim["report"]) == 4 and all(r["pass"] for r in sim["report"])

archive = build/"Eel-555.eprj3.zip"
with ZipFile(archive) as z:
    boardfile, = [n for n in z.namelist() if n.endswith(".epcb2")]
    lines = z.read(boardfile).decode().splitlines()
    index, = [n for n in z.namelist() if n.endswith(".eprj3")]
    manifest = json.loads(z.read(index))
    assert manifest["default_sheet"] == manifest["config"]["defaultSheet"] in manifest["profile"]["sheets"]
tracks = []
vias = []
live = {}
for line in lines[max(i for i,l in enumerate(lines) if l.startswith('{"type":"DOCHEAD"')):]:
    h, b = line.split("||",1)
    h = json.loads(h)
    typ = h["type"]
    if typ not in {"LINE","VIA"}:
        continue
    key = (typ,h["id"])
    b = b.removesuffix("|")
    if b:
        live[key] = json.loads(b)
    else:
        live.pop(key,None)
for (typ,_), b in live.items():
    if typ == "LINE":
        tracks.append((b["layerId"],tuple(b[k]*0.0254 for k in ("startX","startY","endX","endY","width"))))
    else:
        vias.append((b["centerX"]*0.0254,b["centerY"]*0.0254))
assert {"lines":len(tracks),"vias":len(vias)} == read(good,"copper")
with TemporaryDirectory() as tmp, ZipFile(good/"cam.zip") as cam:
    temp = Path(tmp)
    cam.extractall(temp)
    def graphic(ext):
        return GerberFile.open(next(temp.glob("*."+ext))).objects
    def holes(name):
        return ExcellonFile.open(temp/("Drill_"+name+"_Through.DRL")).objects
    edges = graphic("GKO")
    w,h = design["boardMm"]
    corners = [(0,0),(w,0),(w,h),(0,h)]
    assert len(edges)==4 and all(any(
        {tuple(a),tuple(b)}=={(e.x1,e.y1),(e.x2,e.y2)} for e in edges)
        for a,b in zip(corners,corners[1:]+corners[:1]))
    layerCounts = {}
    for layer,ext in [(1,"GTL"),(2,"GBL")]:
        objects = graphic(ext)
        layerCounts[ext] = len(objects)
        segments = []
        for o in objects:
            if type(o).__name__=="Line":
                width=o.aperture.diameter
                segments.extend([(o.x1,o.y1,o.x2,o.y2,width),(o.x2,o.y2,o.x1,o.y1,width)])
        for lay,coords in tracks:
            if lay==layer:
                assert any(max(abs(a-b) for a,b in zip(coords,s))<0.01 for s in segments), (ext,coords)
    npth,pth = holes("NPTH"),holes("PTH")
    drills = [(p.x,p.y) for p in pth if type(p).__name__=="Flash"]
    slots = [p for p in pth if type(p).__name__=="Line"]
    assert len(pth)==len(vias)+6 and len(slots)==4 and len(npth)==2
    assert all(any(dist(p,q)<0.01 for q in drills) for p in vias+[(7,25),(9,25)])
    assert all(any(dist((p.x,p.y),xy)<0.01 and abs(p.aperture.diameter-0.6)<0.001
                   for p in npth) for xy in [(5.1,6.206),(10.9,6.206)])
    for x in (3.675,12.325):
        for y in (2.5257,6.7057):
            assert any(dist(((s.x1+s.x2)/2,(s.y1+s.y2)/2),(x,y))<0.01 for s in slots)
    package = [p for p in temp.iterdir() if p.suffix in {".GTL",".GBL",".GKO",".GTS",".GBS",".GTO",".GBO",".GTP"}
               or p.name in {"Drill_NPTH_Through.DRL","Drill_PTH_Through.DRL"}]
    assert len(package)==10
    delivery.mkdir(parents=True,exist_ok=True)
    with ZipFile(delivery/"Eel-555-Gerber.zip","w",ZIP_DEFLATED) as z:
        for p in sorted(package):
            z.write(p,p.name)
shutil.copyfile(archive,delivery/archive.name)
with (delivery/"BOM.csv").open("w",newline="",encoding="utf-8-sig") as f:
    writer=csv.writer(f,lineterminator="\n")
    writer.writerow(["商城料号","制造商料号","封装","标称值","数量","位号"])
    for fields, refs in sorted(bom.items()):
        writer.writerow([*fields,len(refs)," ".join(refs)])
with ZipFile(delivery/"evidence.zip","w",ZIP_DEFLATED) as z:
    for folder, names, prefix in [
        (build,["placement.json","route-status.json","placed-symbols.json"],"build"),
        (good,["sch-netlist.json","pcb-netlist.json","drc.json","ratlines.json","copper.json","schema.json",
               "transient.json","nominal.cir","waveform.csv"],"reopened"),
        (cut,["cut.json","drc.json","ratlines.json","sch-netlist.json","schema.json"],"cut")]:
        for name in names:
            z.write(folder/name,prefix+"/"+name)
summary = dict(projectSHA256=hashlib.sha256(archive.read_bytes()).hexdigest(),parts=len(pcb),
    bomLines=len(bom),physicalPins=len(spin),intentionalNC=sum(v is None for v in spin.values()),
    connectedNets=len(set(spin.values())-{None}),pinDifferences=[],nativeDrc=[],unrouted=0,
    editMarkerPersisted=True,negativeCut=read(cut,"cut"),negativeRatlines=read(cut,"ratlines")["total"],
    boardMm=design["boardMm"],camCopperObjects=layerCounts,tracksMatched=len(tracks),viasMatched=len(vias),
    platedHolesAndSlots=len(pth),nonplatedHoles=len(npth),transient=sim["report"])
(delivery/"results.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2)+"\n")
