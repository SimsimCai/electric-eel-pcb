import {channelCandidates} from "./channel-candidates.js"

const round = value => Number(value.toFixed(2))
const distance = (a,b) => Math.hypot(a.x-b.x,a.y-b.y)

function measure({circuit,physical}, groups, headers) {
  const lengths = new Map(), vias = circuit.filter(e=>e.type==="pcb_via").length
  let total = 0
  for (const {route,connection_name:net} of circuit.filter(e=>e.type==="pcb_trace")) {
    let mm = 0
    for (let i=1;i<route.length;i++) mm+=distance(route[i-1],route[i])
    lengths.set(net,(lengths.get(net) ?? 0)+mm)
    total+=mm
  }
  const ports = physical.pins.filter(p=>headers.has(p.pin.split(".")[0]))
  const spans = groups.map(group=>{
    const pins = ports.filter(p=>group.includes(p.net))
    return round(Math.max(...pins.flatMap(a=>pins.map(b=>distance(a,b)))))
  })
  return {spans,maxSpanMm:Math.max(...spans),meanMaxSpanMm:round(spans.reduce((a,b)=>a+b)/spans.length),
    planarTraceMm:round(total),vias,lengths:Object.fromEntries([...lengths].map(([n,v])=>[n,round(v)]))}
}

// All hard checks precede the task-specific priorities. Keep the original on ties.
const priorities = ["maxSpanMm","meanMaxSpanMm","planarTraceMm","vias"]
function compare(a,b) {
  for (const key of priorities) if (a[key]!==b[key]) return a[key]-b[key]
  return 0
}

export async function reviewLayout(original, inspect) {
  const {contract,outputs} = original.testbench
  const groups = contract?.portGroups ?? [(contract?.loads ?? outputs).map(o=>o.net)]
  const headers = original.parts.filter(p=>p.kind==="pinheader")
  if (groups.flat().length<2 || groups.flat().some(n=>headers.flatMap(p=>p.pins).filter(v=>v===n).length!==1)) return
  const names = new Set(headers.map(p=>p.ref))
  const fixed = headers.filter(p=>p.pins.some(n=>contract?.fixedPortNets?.includes(n))).map(p=>p.ref)
  const rounds = [], start = performance.now()
  let best, winner
  async function test(name,design) {
    const moved = design.parts.filter((p,i)=>p.x!==original.parts[i].x || p.y!==original.parts[i].y).map(p=>p.ref)
    const row = {name,moved}
    rounds.push(row)
    const locked = fixed.filter(ref=>moved.includes(ref))
    if (locked.length) {
      row.rejected = "锁定接口移位 "+locked.join("、")
      return
    }
    const {revision,board} = await inspect(design)
    const {checks,broken} = board
    Object.assign(row,{revision,...measure(board,groups,names),errors:checks.length,brokenErrors:broken.errors.length})
    if (checks.length || !broken.errors.length) {
      row.rejected = checks.length ? JSON.stringify(checks[0]) : "未检出故意切断的走线"
      return
    }
    const base = rounds[0]
    row.longerNets = Object.keys(row.lengths).filter(n=>row.lengths[n]>base.lengths[n])
    if (name!=="original" && !base.rejected && (row.planarTraceMm>base.planarTraceMm || row.vias>base.vias ||
        row.spans.some((v,i)=>v>base.spans[i]))) {
      row.rejected = "相对合格原版有分组跨度、总线长或过孔数增加"
      return
    }
    if (!best || compare(row,best)<0) {
      best=row
      winner=design
    }
  }
  await test("original",original)
  for (const {name,design} of channelCandidates(original,groups,rounds[0])) await test(name,design)
  for (const row of rounds) {
    if (row===best || row.rejected) continue
    const key = priorities.find(k=>row[k]!==best[k])
    row.rejected = key ? key+" 较大" : "同等结果保留先前版本"
  }
  return {winner,review:{groups,fixed,priorities,rounds,selected:best?.name ?? null,
    revision:best?.revision,elapsedMs:Math.round(performance.now()-start)}}
}
