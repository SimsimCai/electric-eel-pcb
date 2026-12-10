"""Compare the P0 board's CAM using the independent Gerbonara 1.6.3 parser."""
import json
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile
from gerbonara import GerberFile, ExcellonFile, LayerStack
from gerbonara.utils import MM

def features(layer):
    found = []
    for obj in layer.objects:
        if type(obj).__name__ == "Line":
            a, b = sorted([(obj.x1, obj.y1), (obj.x2, obj.y2)])
            found.append(("line", *a, *b, obj.aperture.diameter))
        else:
            (x1, y1), (x2, y2) = obj.bounding_box(MM)
            found.append((type(obj).__name__, x1, y1, x2, y2))
    return found

def compare(left, right):
    remaining = features(right)
    distances = []
    for kind, *coords in features(left):
        candidates = [(max(abs(x-y) for x,y in zip(coords, r[1:])), i)
                      for i,r in enumerate(remaining) if r[0] == kind]
        if not candidates:
            return {"match": False, "reason": "missing " + kind}
        delta, i = min(candidates)
        distances.append(delta)
        remaining.pop(i)
    worst = max(distances, default=0)
    return {"match": not remaining and worst <= 0.01, "objects": len(distances), "maxDeltaMm": round(worst, 7)}

outputs = {}
with TemporaryDirectory() as tmp:
    base = Path(tmp)
    for name, file in zip(["android", "native"], sys.argv[1:3]):
        with ZipFile(file) as archive:
            archive.extractall(base/name)
    layers = [("F_Cu.gbr","*.GTL"), ("B_Cu.gbr","*.GBL"), ("Edge_Cuts.gbr","*.GKO"),
              ("F_Mask.gbr","*.GTS"), ("B_Mask.gbr","*.GBS"), ("F_Paste.gbr","*.GTP"),
              ("drill-L1-L2.drl","Drill_PTH_Through.DRL")]
    for name, pattern in layers:
        reader = ExcellonFile if name.endswith(".drl") else GerberFile
        left = reader.open(base/"android"/name)
        native_file, = (base/"native").glob(pattern)
        outputs[name] = compare(left, reader.open(native_file))
        if name.endswith(".drl"):
            outputs[name]["nativeFile"] = native_file.name
    silk = [GerberFile.open(base/"android"/"F_SilkScreen.gbr"), GerberFile.open(next((base/"native").glob("*.GTO")))]
    outputs["topSilk"] = {"androidObjects": len(silk[0].objects), "nativeObjects": len(silk[1].objects),
                          "note": "Different stroke fonts and arc tessellation; compare visually."}
    if len(sys.argv) == 4:
        previews = Path(sys.argv[3])
        previews.mkdir(parents=True, exist_ok=True)
        for side, silk_layer, index in zip(["android","native"],silk,[0,1]):
            graphics = {("top","silk"):silk_layer}
            for key, pair in zip([("top","paste"),("top","mask"),("top","copper"),("mechanical","outline")],
                                 [layers[5],layers[3],layers[0],layers[2]]):
                graphics[key] = GerberFile.open(next((base/side).glob(pair[index])))
            drill = ExcellonFile.open(next((base/side).glob(layers[-1][index])))
            colors = {"top silk":"#15365c","top paste":"#91a2b4","top mask":"#d8b880",
                      "top copper":"#aa681f","mechanical outline":"#44545c","drill pth":"#242a30"}
            svg = LayerStack(graphic_layers=graphics,drill_pth=drill).to_svg(margin=1,colors=colors)
            (previews/(side+"-top.svg")).write_text(str(svg))
print(json.dumps(outputs, indent=2))
if not all(outputs[name]["match"] for name,_ in layers):
    sys.exit(1)
