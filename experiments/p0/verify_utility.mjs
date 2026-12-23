// Independent leave-one-out audit. Does not change the archive or its acceptance result.
import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import {fileURLToPath} from "node:url"
import {build} from "esbuild"
import {Simulation} from "eecircuit-engine"
import JSZip from "jszip"
import {measurementBench} from "./measurement-bench.js"

assert(process.argv[2],"Usage: node verify_utility.mjs turn-1.zip")
const archive = await JSZip.loadAsync(readFileSync(process.argv[2]))
const read = async name=>JSON.parse(await archive.file(name+".json").async("string"))
const {revision,spice,plan} = await read("report")
assert(revision && spice?.pass && spice.type==="measurements","需要已通过测量的修订版")
const design = await read(revision+"/design")
const {contract} = design.testbench
assert.deepEqual(contract,plan.contract)
const models = JSON.parse(readFileSync(new URL("../android/build/eda-assets/vendor-models.json",import.meta.url)))

// Bundle the app's JSON imports in memory, using the same hardware checks and corner sweep.
const {outputFiles} = await build({bundle:true,write:false,format:"cjs",stdin:{
  resolveDir:fileURLToPath(new URL(".",import.meta.url)),
  contents:'export {catalogDesign} from "./catalog.js"; export {sweepCorners} from "./substitution.js"'
}})
const app = {}
new Function("module",outputFiles[0].text)(app)
const {catalogDesign,sweepCorners} = app.exports
const codes = new Set(design.parts.map(p=>p.code))
catalogDesign(design.parts,design.testbench,codes,design.parts.length)
// Removing anything violates an exact BOM size. Count alone says nothing about utility.
const trialPlan = {...design.testbench,contract:{...contract,partCount:undefined}}
const withCorners = !!archive.file(revision+"/tolerance.json")
assert.equal(withCorners,spice.readings.some(r=>r.cornerValues),"容差记录与测量报告不符")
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
async function measure(board) {
  const bench = measurementBench(board,models)
  const nominal = bench.measure(await run(bench.decks))
  if (!withCorners) return [nominal]
  const {corners} = await sweepCorners(board,false,d=>measurementBench(d,models).decks,bench.measure,run)
  return [nominal,...corners]
}

const baseline = await measure(design)
assert(baseline.every(point=>point.pass),"基线复测未通过")
assert.deepEqual(baseline[0].readings,spice.readings.map(({cornerValues,...r})=>r))
if (withCorners) assert.deepEqual(baseline.slice(1),await read(revision+"/tolerance"))
const epsilon = 1e-12
const effects = []
for (const part of design.parts.filter(p=>p.kind!=="pinheader")) {
  const parts = design.parts.filter(p=>p!==part)
  const effect = {ref:part.ref,code:part.code,pins:part.pins}
  effects.push(effect)
  try {
    catalogDesign(parts,trialPlan,codes,design.parts.length)
  } catch (error) {
    if (!/^(未满足用户锁定的实物要求|悬空网络|缺少测量节点|缺少独立接口|接口上缺少)/.test(error.message)) throw error
    effect.hardwareOrPin = error.message
  }
  let trial
  try {
    trial = await measure({...design,parts})
  } catch (error) {
    if (!/^(ngspice:|仿真未返回有效|缺少 LED 工作点|AC 频点不匹配)/.test(error.message)) throw error
    effect.invalidReading = error.message
    continue
  }
  effect.failures = []
  effect.maxDelta = 0
  for (const [point,{readings}] of trial.entries()) {
    for (const [i,r] of readings.entries()) {
      const before = baseline[point].readings[i].value
      const delta = Math.abs(r.value-before)
      const detail = {point,check:i,before,after:r.value}
      if (!r.pass) effect.failures.push(detail)
      if (delta>effect.maxDelta) {
        effect.maxDelta = delta
        effect.largestChange = detail
      }
    }
  }
  if (!effect.hardwareOrPin && !effect.failures.length) {
    if (effect.maxDelta>epsilon) effect.changedOnly = true
    else effect.redundant = true
  }
}
const groups = {
  hardwareOrPin:effects.filter(e=>e.hardwareOrPin),
  invalidReading:effects.filter(e=>e.invalidReading),
  failedChecks:effects.filter(e=>e.failures?.length),
  changedOnly:effects.filter(e=>e.changedOnly),
  redundant:effects.filter(e=>e.redundant)
}
console.log(JSON.stringify({revision,scope:"仅审计原合同读数。移除时忽略总件数，硬件或引脚问题可与测量失败重叠。冗余仅指所测工况。",
  totalParts:design.parts.length,tested:effects.length,epsilon,baseline:baseline[0].readings,
  points:baseline.map(({upper,lower,cap},i)=>i ? {upper,lower,cap} : "nominal"),
  counts:Object.fromEntries(Object.entries(groups).map(([k,v])=>[k,v.length])),
  refs:Object.fromEntries(Object.entries(groups).map(([k,v])=>[k,v.map(e=>e.ref)])),effects},null,2))
