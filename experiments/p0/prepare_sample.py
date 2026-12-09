"""Extract the unconnected Board1 from the CLOSED 4.1.126 CLI sample."""
import json
import sys
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

project = Path(sys.argv[1])
index = json.loads(project.read_text())
profile = index["profile"]
board, = [k for k, v in profile["boards"].items() if v["title"] == "Board1"]
profile["boards"] = {board: profile["boards"][board]}
for key in ["schematics", "pcbs"]:
    profile[key] = {k: v for k, v in profile[key].items() if v["board"] == board}
profile["sheets"] = {k: v for k, v in profile["sheets"].items() if v["schematic_uuid"] in profile["schematics"]}
profile["panels"] = {}
index["default_sheet"], = profile["sheets"]
index["pcb_count"] = 1
index["name"] = "RC-P0"
with ZipFile(Path(__file__).parent / "page" / "blank.zip", "w", ZIP_DEFLATED) as out:
    out.writestr("RC-P0.eprj3", json.dumps(index, ensure_ascii=False, indent=2))
    for name in ["sch/Schematic1/P1.esch2", "sch/Schematic1/Schematic1.ecfg", "pcb/PCB1.epcb2"]:
        out.write(project.parent / name, name)
