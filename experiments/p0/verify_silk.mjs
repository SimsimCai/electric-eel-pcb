import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import JSZip from "jszip"
import {convertCircuitJsonToGerberFiles} from "circuit-json-to-gerber"

// Compare all production layers except the corrected text and generated metadata.
const geometry = s => s.replace(/^.*GenerationSoftware.*$/gm,"").replace(/\d{4}-\d\d-\d\dT[\d:.]+Z/g,"DATE")
for (const name of ["highpass","filter","mixed"]) {
  const archive = await JSZip.loadAsync(readFileSync(new URL("../../research/20-avd/"+name+"-live.zip",import.meta.url)))
  const {revision} = JSON.parse(await archive.file("report.json").async("string"))
  const circuit = JSON.parse(await archive.file(revision+"/circuit.json").async("string"))
  const original = await JSZip.loadAsync(await archive.file(revision+"/RC-P0-gerber.zip").async("uint8array"))
  const gerber = convertCircuitJsonToGerberFiles(circuit)
  assert.deepEqual(Object.keys(gerber).sort(),Object.keys(original.files).sort())
  for (const [layer,data] of Object.entries(gerber)) {
    if (layer!=="F_SilkScreen.gbr") assert.equal(geometry(data),geometry(await original.file(layer).async("string")),layer)
  }
  const texts = circuit.filter(e=>e.type==="pcb_silkscreen_text")
  const silk = gerber["F_SilkScreen.gbr"]
  // These three boards use one dedicated aperture for their 45 mil reference labels.
  const aperture = silk.match(/%ADD(\d+)C,0\.146957\*%/)[1]
  const strokes = silk.split(/^D(\d+)\*$/m).filter((_,i,a)=>i>0 && i%2===0 && a[i-1]===aperture)
  assert.equal(strokes.length,texts.length)
  for (const [i,t] of texts.entries()) {
    assert.equal(t.anchor_alignment,"top_left")
    const points = [...strokes[i].matchAll(/X(-?\d+)Y(-?\d+)D0[12]/g)]
    assert.ok(points.length>0)
    for (const [,x,y] of points) {
      const dy = t.anchor_position.y-Number(y)/1e6
      assert.ok(Number(x)/1e6>=t.anchor_position.x && dy>=0 && dy<=t.font_size*0.7, name+" "+t.text)
    }
  }
  console.log(name, texts.length, "labels below top-left anchors; other layers unchanged")
}
