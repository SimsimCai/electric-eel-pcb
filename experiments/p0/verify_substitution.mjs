import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import {fileURLToPath} from "node:url"
import {build, transform} from "esbuild"
import JSZip from "jszip"
import {Simulation} from "eecircuit-engine"
import {patchNativePart} from "./native.js"

process.chdir(fileURLToPath(new URL(".",import.meta.url)))
const assets = "../android/build/eda-assets/"
const {outputFiles} = await build({absWorkingDir:process.cwd(),entryPoints:["main.js","board-check.js"],outdir:assets,
  bundle:true,platform:"browser",write:false})
const script = name => outputFiles.find(f=>f.path.endsWith("/"+name)).text
const sim = await transform(readFileSync("sim-worker.js","utf8"),{format:"cjs"})
const startSim = new Function("self","require",sim.code)
const checkBoard = new Function("self",script("board-check.js"))

// Use the app's actual worker handlers and EDA tools with a local bridge.
class Worker {
  constructor(name) {
    const worker = {postMessage:data=>this.onmessage({data})}
    if (name==="sim-worker.js") startSim(worker,()=>({Simulation}))
    else {
      assert.equal(name,"board-check.js","Substitution must not reroute")
      checkBoard(worker)
    }
    this.postMessage = data=>worker.onmessage({data})
  }
  terminate() {}
}
const page = {}
const records = {}
let reply
const bridge = {complete(id,data,error){reply={data,error}}}
const ready = new Promise(resolve=>{bridge.ready=resolve})
const start = new Function("window","document","Worker","Probe","KoogBridge","location","fetch","console",script("main.js"))
start(page,{querySelector:()=>({})},Worker,{record:(i,b)=>records[i]=b},bridge,{search:"?chat"},
  async file=>new Response(readFileSync((file==="catalog-library.zip" ? "page/" : assets)+file)),{info(){}})
await ready
async function tool(name,args={}) {
  reply = undefined
  await page.runEdaTool(1,name,args)
  if (reply.error) throw Error(reply.error)
  return JSON.parse(reply.data)
}
const json = async (zip,name) => JSON.parse(await zip.file(name+".json").async("string"))
for (const [path,code] of [["general-avd/triple","C597414"],["20-avd/mixed","C599915"]]) {
  const source = readFileSync("../../research/"+path+"-live.zip").toString("base64")
  const original = await JSZip.loadAsync(source,{base64:true})
  const {revision,plan,simulations,searches,spice} = await json(original,"report")
  await tool("begin_turn")
  await tool("plan_design",plan)
  for (const {queries} of searches) await tool("search_parts",{queries})
  const first = await tool("simulate_design",simulations.at(-1).arguments)
  assert.deepEqual(first.readings ?? first.outputs,spice.readings ?? spice.outputs)
  await tool("begin_turn")
  const {substitutions} = await tool("list_substitutions",{source,revision})
  assert(substitutions.some(c=>c.ref==="C2" && c.code===code))
  const input = {source,revision,ref:"C2",code}
  await assert.rejects(tool("substitute_part",{...input,revision:"0".repeat(64)}),/原回合/)
  await assert.rejects(tool("substitute_part",{...input,code:"C3872443"}),/相同容值/)
  const result = await tool("substitute_part",input)
  assert.notEqual(result.revision,revision)
  const end = await tool("finish",{provider:"local",revision:result.revision,hold:result.hold})
  assert.deepEqual(end.plan,plan)
  assert.deepEqual(end.substitution,result)
  const saved = await JSZip.loadAsync(records[0],{base64:true})
  assert.equal((await json(saved,"report")).mode,"local-substitution")
  assert.equal((await json(saved,result.revision+"/tolerance")).length,result.cornerCount)
  if (code==="C597414") {
    assert.equal(end.status,"HELD")
    assert.equal(result.cornerMode,"independent")
    assert.equal(result.cornerCount,512)
    assert.equal(result.failedCorners,256)
    const [,maximum] = result.outputs[1].cornerCutoffHz
    assert(Math.abs(maximum-90.01889)<0.00001)
    assert.equal(saved.file(/\.zip$/).length,0)
    assert.deepEqual(Object.keys(records),["0"])
  } else {
    assert.equal(end.status,"EXPORTED")
    assert.equal(result.cornerMode,"grouped")
    assert.equal(result.cornerCount,8)
    assert.equal(result.failedCorners,0)
    assert.equal(end.board.errors,0)
    assert(end.board.brokenErrors>0)
    const copper = rows=>rows.filter(r=>["pcb_trace","pcb_via","pcb_plated_hole","pcb_smtpad"].includes(r.type))
    assert.deepEqual(copper(await json(saved,result.revision+"/circuit")),copper(await json(original,revision+"/circuit")))
    const project = await JSZip.loadAsync(records[1],{base64:true})
    const pcb = await project.file("pcb/PCB1.epcb2").async("string")
    assert(pcb.split("\n").some(s=>s.includes('"id":"ab000000000000ca"') && s.includes(result.mpn)))
    assert.equal(saved.file(/\.zip$/).length,2)
    assert(end.substitutions.some(c=>c.ref==="C2" && c.code===result.from))
    const previous = await original.file(revision+"/RC-P0.eprj3.zip").async("uint8array")
    const changed = Buffer.from(records[1],"base64")
    const wrong = await JSZip.loadAsync(changed)
    assert(pcb.includes('"polyType":"BOARD_OUTLINE"'))
    wrong.file("pcb/PCB1.epcb2",pcb.replace('"polyType":"BOARD_OUTLINE"','"polyType":"CHANGED"'))
    await assert.rejects(patchNativePart(previous,await wrong.generateAsync({type:"uint8array"}),"C2"),/身份以外/)
    await tool("begin_turn")
    const undo = await tool("substitute_part",{source:records[0],revision:result.revision,ref:"C2",code:result.from})
    assert.equal(undo.revision,first.revision)
    assert.equal((await tool("finish",{provider:"local",revision:undo.revision})).status,"EXPORTED")
    const restored = await JSZip.loadAsync(records[1],{base64:true})
    const before = await JSZip.loadAsync(previous)
    for (const path of Object.keys(before.files)) {
      assert.deepEqual(await restored.file(path).async("uint8array"),await before.file(path).async("uint8array"),path)
    }
  }
  console.log(path,code,end.status,result.failedCorners+"/"+result.cornerCount)
}
