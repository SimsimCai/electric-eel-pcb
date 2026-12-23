import JSZip from "jszip"
import {catalogDesign, searchParts} from "./catalog.js"
import {boardElement} from "./design.js"
import library from "./page/catalog.json"

export function substitutions(design) {
  if (!design.catalog || (design.testbench.circuitType && design.testbench.circuitType !== "measurements")) return []
  const voltage = Math.abs(design.testbench.contract?.source.dcV ?? design.testbench.fullScale)
  const capacitors = library.filter(p=>p.kind==="capacitor")
  return design.parts.filter(p=>p.kind==="capacitor").flatMap(p=>{
    const from = capacitors.find(c=>c.code===p.code)
    return capacitors.filter(c=>c.code!==p.code && c.value===p.value && c.footprint===p.footprint &&
      JSON.stringify(c.pads)===JSON.stringify(p.pads) && Number(c.parameters.match(/([\d.]+)V/)[1])>=voltage)
      .map(({code,parameters,mpn,footprint})=>({ref:p.ref,from:p.code,fromParameters:from.parameters,code,parameters,mpn,footprint}))
  })
}

export async function sourceBoard({source,revision}, revisionOf) {
  const zip = await JSZip.loadAsync(source,{base64:true})
  const read = async name => JSON.parse(await zip.file(name).async("string"))
  const report = await read("report.json")
  if (revision!==report.revision || !report.spice?.pass || report.board?.errors!==0 || !report.board.brokenErrors ||
      !zip.file(revision+"/RC-P0.eprj3.zip") || !zip.file(revision+"/RC-P0-gerber.zip"))
    throw Error("请选择原回合已通过检查并导出的版本")
  const design = await read(revision+"/design.json")
  if (await revisionOf(design,await read("engines.json"))!==revision) throw Error("原版设计与存档版本不一致")
  return {design,plan:report.plan,choices:substitutions(design),circuit:zip.file(revision+"/circuit.json"),
    project:zip.file(revision+"/RC-P0.eprj3.zip")}
}

export function replacePart(base, {ref,code}) {
  const choice = base.choices.find(c=>c.ref===ref && c.code===code)
  if (!choice) throw Error("未找到相同容值、封装及焊盘且满足输入电压的合格替代料")
  const parts = base.design.parts.map(p=>({ref:p.ref,code:p.ref===ref ? code : p.code,pins:p.pins}))
  const queries = Array.from(new Set(base.design.parts.map(p=>p.kind)),kind=>({kind}))
  const groups = searchParts(queries)
  const design = catalogDesign(parts,base.plan,new Set(groups.flatMap(g=>g.candidates.map(c=>c.code))))
  if (design.layout) design.parts.forEach((p,i)=>{
    const {x,y} = base.design.parts[i]
    Object.assign(p,{x,y})
  })
  if (JSON.stringify(design.testbench)!==JSON.stringify(base.design.testbench) ||
      JSON.stringify(boardElement(design))!==JSON.stringify(boardElement(base.design)))
    throw Error("本次换料无法保留原版测量目标、网络或布局")
  return {choice,parts,design,search:{queries,groups}}
}

// Up to nine toleranced parts: one bit per part in BOM order. Larger boards
// keep the existing three groups (input resistors, other resistors, capacitors).
export async function sweepCorners(design, recheck, makeDecks, read, run) {
  const count = design.parts.filter(p=>p.tolerance).length
  const independent = recheck && count<=9
  const n = independent ? 2**count : 8
  const source = design.testbench.contract?.source.net ?? "in"
  const corners = []
  // Keep full AC sweeps in small batches instead of returning every waveform at once.
  for (let start=0; start<n; start+=16) {
    const cases = []
    for (let mask=start; mask<Math.min(n,start+16); mask++) {
      const sign = bit => mask & (1<<bit) ? 1 : -1
      const upper=sign(2), lower=sign(1), cap=sign(0)
      let bit = 0
      const parts = design.parts.map(p=>{
        if (!p.tolerance) return p
        const direction = independent ? sign(bit++) : p.kind==="capacitor" ? cap : p.pins.includes(source) ? upper : lower
        return {...p,value:p.value*(1+direction*p.tolerance)}
      })
      cases.push({point:independent ? {mask} : {upper,lower,cap},decks:makeDecks({...design,parts})})
    }
    const runs = await run(cases.flatMap(c=>c.decks))
    const size = cases[0].decks.length
    cases.forEach(({point},i)=>corners.push({...point,...read(runs.slice(i*size,(i+1)*size))}))
  }
  return {corners,cornerMode:independent ? "independent" : "grouped",cornerCount:n,
    failedCorners:corners.filter(c=>(c.outputs ?? c.readings).some(o=>!o.pass)).length}
}
