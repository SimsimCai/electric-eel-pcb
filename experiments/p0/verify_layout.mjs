// Task-specific engineering review of the two archived five-station boards.
import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import JSZip from "jszip"

const dir = new URL("../../research/100-avd/",import.meta.url)
const results = {}
const round = n => Number(n.toFixed(2))
const distance = (a,b) => Math.hypot(a.x-b.x,a.y-b.y)
for (const name of ["bailian-live","independent-replay"]) {
  const archive = await JSZip.loadAsync(readFileSync(new URL(name+".zip",dir)))
  const read = async path => JSON.parse(await archive.file(path+".json").async("string"))
  const {revision,plan} = await read("report")
  const circuit = await read(revision+"/circuit")
  const {pins,errors} = await read(revision+"/physical")
  assert.deepEqual(errors,[])
  const headers = pins.filter(p=>/^J\d+\.3$/.test(p.pin))
  const portNets = headers.map(p=>[1,2,3].map(i=>pins.find(q=>q.pin===p.pin.slice(0,-1)+i).net))
  assert.deepEqual(portNets.sort(),[...plan.contract.ports].sort())
  const stations = Array.from({length:5},(_,i)=>{
    const nets = ["a","b","led","hp","bp"].map(prefix=>prefix+(i+1))
    const outputs = headers.filter(p=>nets.includes(p.net))
    assert.deepEqual(outputs.map(p=>p.net).sort(),nets.sort())
    const span = Math.max(...outputs.flatMap(a=>outputs.map(b=>distance(a,b))))
    return {station:i+1,rows:new Set(outputs.map(p=>p.y)).size,span,
      outputs:Object.fromEntries(outputs.map(p=>[p.net,p.pin]))}
  })
  const traces = circuit.filter(c=>c.type==="pcb_trace")
  let length = 0
  for (const {route} of traces) {
    for (let i=1;i<route.length;i++) length+=distance(route[i-1],route[i])
  }
  const labels = circuit.filter(c=>c.type==="pcb_silkscreen_text").map(c=>c.text)
  const refs = new Set(pins.map(p=>p.pin.split(".")[0]))
  results[name] = {revision,matchedPorts:headers.length,
    meanMaxSpanMm:round(stations.reduce((s,g)=>s+g.span,0)/stations.length),
    maxSpanMm:round(Math.max(...stations.map(g=>g.span))),
    planarTraceMm:round(length),vias:circuit.filter(c=>c.type==="pcb_via").length,
    uniqueReferenceLabels:new Set(labels.filter(text=>refs.has(text))).size,
    otherText:labels.filter(text=>!refs.has(text)),
    hp3:pins.filter(p=>p.net==="hp3").map(p=>p.pin),
    stations:stations.map(({span,...g})=>({...g,maxSpanMm:round(span)}))}
}
console.log(JSON.stringify(results,null,2))
