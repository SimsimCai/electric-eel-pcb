// Inject one fault at a time into the archived 100-part board. Never write to the archive.
import assert from "node:assert/strict"
import {createHash} from "node:crypto"
import {readFileSync} from "node:fs"
import {fileURLToPath} from "node:url"
import {build} from "esbuild"
import {Simulation} from "eecircuit-engine"
import JSZip from "jszip"
import {measurementBench} from "./measurement-bench.js"

const archive = await JSZip.loadAsync(readFileSync(new URL("../../research/100-avd/bailian-live.zip",import.meta.url)))
const read = async name=>JSON.parse(await archive.file(name+".json").async("string"))
const {revision,plan,searches,spice,board} = await read("report")
assert(spice.pass && !board.errors && board.brokenErrors)
const design = await read(revision+"/design")
const engines = await read("engines")
assert.equal(createHash("sha256").update(JSON.stringify({design,engines})).digest("hex"),revision)
assert.equal(design.parts.length,100)
assert.deepEqual(design.testbench,plan)
const circuit = await read(revision+"/circuit")
const physical = await read(revision+"/physical")
const corners = await read(revision+"/tolerance")
const codes = new Set(searches.flatMap(s=>s.groups.flatMap(g=>g.candidates.map(p=>p.code))))
const models = JSON.parse(readFileSync(new URL("../android/build/eda-assets/vendor-models.json",import.meta.url)))

// Load the same catalog, tolerance sweep and board-check worker used by the app.
const {outputFiles} = await build({bundle:true,write:false,format:"cjs",stdin:{
  resolveDir:fileURLToPath(new URL(".",import.meta.url)),
  contents:'import "./board-check.js"; export {catalogDesign} from "./catalog.js"; export {sweepCorners} from "./substitution.js"'
}})
const app = {}, worker = {setImmediate,postMessage:result=>{worker.result=result}}
new Function("module","self",outputFiles[0].text)(app,worker)
const {catalogDesign,sweepCorners} = app.exports
const engine = new Simulation()
await engine.start()
async function run(decks) {
  const runs = []
  for (const deck of decks) {
    engine.setNetList(deck)
    const result = await engine.runSim()
    if (!result.numPoints || engine.getError().length) throw Error("ngspice: "+JSON.stringify(engine.getError()))
    runs.push(result)
  }
  return runs
}

const cases = []
async function inject(fault,check,change,restore) {
  const before = await check(false)
  change()
  const injected = await check(true)
  restore()
  const after = await check(false)
  assert.deepEqual(after,before,fault+" 复原后结果不一致")
  cases.push({fault,before,injected,after})
}

const led = design.parts.find(p=>p.ref==="D1")
const flip = ()=>led.pins.reverse()
await inject("led_reversed",async changed=>{
  const bench = measurementBench(design,models)
  const result = bench.measure(await run(bench.decks))
  if (!changed) assert.deepEqual(result.readings,spice.readings.map(({cornerValues,...r})=>r))
  const bias = result.ledBias.find(b=>b.ref===led.ref)
  const voltage = result.readings.find(r=>r.net==="led1" && r.kind==="dc_voltage")
  if (changed) assert(bias.forwardV<0)
  return {blocked:!result.pass,bias,voltage}
},flip,flip)

// Widen just one tolerance without changing the nominal value or any contract limit.
const resistor = design.parts.find(p=>p.ref==="R1")
const originalTolerance = resistor.tolerance
await inject("tolerance_exceeded",async changed=>{
  const bench = measurementBench(design,models)
  const nominal = bench.measure(await run(bench.decks))
  assert(nominal.pass)
  const sweep = await sweepCorners(design,false,d=>measurementBench(d,models).decks,bench.measure,run)
  if (!changed) assert.deepEqual(sweep.corners,corners)
  const failed = sweep.corners.find(c=>!c.pass)
  return {blocked:sweep.failedCorners>0,ref:resistor.ref,tolerance:resistor.tolerance,nominalPass:nominal.pass,
    cornerCount:sweep.cornerCount,failedCorners:sweep.failedCorners,firstFailure:failed?.readings.find(r=>!r.pass)}
},()=>{resistor.tolerance=0.10},()=>{resistor.tolerance=originalTolerance})

const header = design.parts.find(p=>p.ref==="J1")
const pin = header.pins.at(-1)
await inject("footprint_pin_count",()=>{
  const mapping = {ref:header.ref,pads:header.pads.length,pins:header.pins.length}
  try {
    catalogDesign(design.parts,plan,codes)
    return {blocked:false,...mapping}
  } catch (error) {
    if (error.message!=="物理脚号映射无效："+header.ref+" 需要 "+header.pads.length+" 个引脚网络") throw error
    return {blocked:true,...mapping,error:error.message}
  }
},()=>header.pins.pop(),()=>header.pins.push(pin))

function copper(changed) {
  worker.onmessage({data:structuredClone({circuit,design})})
  const result = worker.result
  if (result.error) throw Error(result.error)
  if (!changed) assert.deepEqual(result.physical,physical)
  return {blocked:result.checks.length>0,checks:result.checks.length,physicalErrors:result.physical.errors}
}
// Keep the logical netlist intact and cut only the last copper segment.
const trace = circuit.find(e=>e.type==="pcb_trace" && e.connection_name==="a1" && e.route.at(-1).end_pcb_port_id)
const end = trace.route.at(-1)
await inject("copper_open",copper,()=>trace.route.pop(),()=>trace.route.push(end))
const pads = physical.pins.filter(p=>p.pin.startsWith(led.ref+"."))
assert.equal(new Set(pads.map(p=>p.net)).size,2)
const source = circuit.find(e=>e.type==="pcb_trace" && e.connection_name===pads[0].net)
const bridge = {...source,pcb_trace_id:"injected_bridge",connectsTo:pads.map(p=>p.portId),
  route:pads.map(({x,y})=>({route_type:"wire",layer:"top",width:0.25,x,y}))}
await inject("copper_short",copper,()=>circuit.push(bridge),()=>circuit.pop())
assert.deepEqual(design,await read(revision+"/design"))
assert.deepEqual(circuit,await read(revision+"/circuit"))

// Count each injected fault once regardless of how many readings or pads it affects.
const controls = cases.flatMap(c=>[c.before,c.after])
const intercepted = cases.filter(c=>c.injected.blocked).length
const falsePositives = controls.filter(c=>c.blocked).length
const missed = cases.length-intercepted
console.log(JSON.stringify({revision,parts:design.parts.length,measurements:spice.readings.length,
  counts:{faults:cases.length,controls:controls.length,intercepted,falsePositives,missed,
    restored:cases.filter(c=>!c.after.blocked).length},cases},null,2))
if (falsePositives || missed) process.exitCode=1
