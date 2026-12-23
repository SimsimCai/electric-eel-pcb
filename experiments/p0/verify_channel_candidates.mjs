// Fast placement-selection tests. Actual channel routing and physical connectivity
// are checked here. Simulated rejection flags below are not manufacturing DRC results.
import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import JSZip from "jszip"
import {routeChannels} from "./channel-router.js"
import {reviewLayout} from "./layout-review.js"
import {physicalNets} from "./physical.js"

const spec = JSON.parse(readFileSync(new URL("monitor-100.json",import.meta.url)))
const unchanged = design=>({...design,parts:design.parts.map(({x,y,...part})=>part)})
async function review(original, injections=[]) {
  const before = structuredClone(original), inspected = []
  const result = await reviewLayout(original,design=>{
    assert.deepEqual(unchanged(design),unchanged(before),"only placement may change")
    const circuit = routeChannels(design)
    const physical = physicalNets(circuit,design)
    assert.deepEqual(physical.errors,[])
    const trace = circuit.find(e=>e.type==="pcb_trace" && e.route.length>=2)
    const broken = physicalNets(circuit.filter(e=>e!==trace),design)
    assert(broken.errors.length,"cut trace must be observable")
    const board = {circuit,physical,checks:physical.errors,broken}
    // Test-only fault injection, after real positive and negative controls.
    const fault = injections[inspected.length]
    if (fault==="check") board.checks = ["injected test failure"]
    if (fault==="blind") board.broken = {errors:[]}
    inspected.push(design)
    return {revision:"test-"+inspected.length,board}
  })
  assert.deepEqual(original,before,"review must not mutate the input")
  const {winner,review:{selected,revision,rounds}} = result
  const chosen = rounds.filter(r=>!r.rejected)
  assert.equal(chosen.length,selected ? 1 : 0)
  if (selected) {
    assert.equal(chosen[0].name,selected)
    assert.equal(chosen[0].revision,revision)
    assert.equal(winner,inspected[Number(revision.slice(5))-1])
    assert.equal(chosen[0].errors,0)
    assert(chosen[0].brokenErrors>0)
  } else {
    assert.equal(winner,undefined)
    assert.equal(revision,undefined)
  }
  return result
}

const results = {}
for (const name of ["bailian-live","independent-replay"]) {
  const archive = await JSZip.loadAsync(readFileSync(new URL("../../research/100-avd/"+name+".zip",import.meta.url)))
  const read = async file=>JSON.parse(await archive.file(file+".json").async("string"))
  const {revision} = await read("report")
  const design = await read(revision+"/design")
  // These archives predate portGroups. Recover groups from the same brief used by bundle.mjs.
  const contract = design.testbench.contract
  contract.portGroups = Array.from({length:spec.stations},(_,i)=>Object.keys(spec.outputs).map(key=>key+(i+1)))
  assert.deepEqual(contract.portGroups.flat().sort(),contract.loads.map(l=>l.net).sort())

  const {winner,review:normal} = await review(design)
  const [base,aligned,inside] = normal.rounds
  assert.deepEqual(normal.rounds.map(r=>r.name),["original","aligned","inside"])
  assert.equal(normal.selected,"aligned")
  assert(aligned.maxSpanMm<inside.maxSpanMm && inside.planarTraceMm<aligned.planarTraceMm,
    "shortest connector span takes priority over shorter copper")
  for (const row of [aligned,inside]) {
    assert(row.moved.length && row.spans.every((v,i)=>v<=base.spans[i]))
    assert(row.planarTraceMm<=base.planarTraceMm && row.vias<=base.vias)
  }

  const repeat = await review(winner)
  assert.equal(repeat.review.selected,"original")
  assert.equal(repeat.winner,winner)
  const fixed = structuredClone(design)
  const net = contract.portGroups[0][0]
  fixed.testbench.contract.fixedPortNets = [net]
  const ref = fixed.parts.find(p=>p.kind==="pinheader" && p.pins.includes(net)).ref
  const locked = await review(fixed)
  assert.deepEqual(locked.review.fixed,[ref])
  assert.equal(locked.winner,fixed)
  assert.equal(locked.review.rounds.length,normal.rounds.length)
  for (const row of locked.review.rounds.slice(1)) {
    assert(row.moved.includes(ref) && row.rejected.includes(ref))
    assert.equal(row.revision,undefined,"reject a moved locked port before routing")
  }

  const fallback = await review(design,[null,"check"])
  assert.equal(fallback.review.rounds[1].errors,1)
  assert.equal(fallback.review.selected,"inside")
  const blind = await review(design,[null,"blind","check"])
  assert.equal(blind.review.rounds[1].brokenErrors,0)
  assert.equal(blind.winner,design)
  const blocked = await review(design,["check","blind","check"])
  assert.equal(blocked.review.selected,null)
  results[name] = {revision,selected:normal.selected,
    rounds:normal.rounds.map(({name,maxSpanMm,planarTraceMm,vias})=>({name,maxSpanMm,planarTraceMm,vias})),
    repeat:repeat.review.selected,fixedPort:locked.review.selected,
    injected:{check:fallback.review.selected,blindAndCheck:blind.review.selected,allRejected:blocked.review.selected}}
}
console.log(JSON.stringify({scope:"routeChannels + physicalNets, selection only. Injected failures are synthetic.",results},null,2))
