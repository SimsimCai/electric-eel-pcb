import {wrap} from "comlink"
import JSZip from "jszip"
import {boardElement, snapshot, spice} from "./design.js"
import {instantiateLibrary, manufacturingLayers, nativeProject, patchNativePart} from "./native.js"
import {catalogDesign, measurementPlan, searchParts} from "./catalog.js"
import {activeBench} from "./operating-point.js"
import {measurementBench, passiveChoices} from "./measurement-bench.js"
import {substitutions, sourceBoard, replacePart, sweepCorners} from "./substitution.js"
import {routeChannels} from "./channel-router.js"
import {reviewLayout} from "./layout-review.js"

let evidence = new JSZip()
const status = document.querySelector("#status")
function log(message) {
  status.textContent += "\n" + message
  console.info(message)
}
function json(name, value) { evidence.file(name, JSON.stringify(value, null, 2)) }
async function revisionOf(design, engines) {
  const bytes = new TextEncoder().encode(JSON.stringify({design, engines}))
  const hash = await crypto.subtle.digest("SHA-256", bytes)
  return Array.from(new Uint8Array(hash), n => n.toString(16).padStart(2, "0")).join("")
}
async function bounded(worker, run) {
  let timer
  try {
    return await Promise.race([run(), new Promise((_, reject) => {
      timer = setTimeout(() => reject(Error("Worker timeout")), 90000)
    })])
  } finally {
    clearTimeout(timer)
    worker.terminate()
  }
}
function post(worker, data) {
  return new Promise((resolve, reject) => {
    worker.onerror = e => reject(Error(e.message))
    worker.onmessage = ({data}) => data.error ? reject(Error(data.error)) : resolve(data)
    worker.postMessage(data)
  })
}
function request(worker, data) {
  return bounded(worker, () => post(worker, data))
}
async function checkCorners(design, dir, replacement, decks, read) {
  const worker = new Worker("sim-worker.js",{type:"module"})
  const {corners,...summary} = await bounded(worker, () =>
    sweepCorners(design, !!replacement, decks, read, async input=>(await post(worker,input)).runs))
  json(dir+"/tolerance.json",corners)
  if (replacement) Object.assign(replacement,summary)
  return corners
}
async function simulate(design, dir, targetHz = 100, replacement) {
  if (design.testbench.circuitType) {
    const models = await (await fetch("vendor-models.json")).json()
    const bench = design.testbench.circuitType==="measurements" ? measurementBench : activeBench
    const {decks,measure} = bench(design,models)
    decks.forEach((deck,i)=>evidence.file(dir+"/op-"+i+".cir",deck))
    const {runs}=await request(new Worker("sim-worker.js",{type:"module"}),decks)
    json(dir+"/op.json",runs)
    const result = measure(runs)
    if (replacement || (design.layout && result.pass && result.type==="measurements")) {
      const corners = await checkCorners(design,dir,replacement,d=>bench(d,models).decks,measure)
      for (const [i,reading] of result.readings.entries()) {
        const values = corners.map(c=>c.readings[i].value)
        reading.cornerValues = [Math.min(...values),Math.max(...values)]
        reading.pass &&= corners.every(c=>c.readings[i].pass)
      }
      result.pass = result.readings.every(r=>r.pass)
    }
    return result
  }
  const decks = [".dc Vstim 0 5 0.5", ".ac dec 80 0.1 10000"].map(a => spice(design, a))
  decks.forEach((deck, i) => evidence.file(dir + ["/dc.cir", "/ac.cir"][i], deck))
  const {runs: [dc, ac]} = await request(new Worker("sim-worker.js", {type: "module"}), decks)
  json(dir + "/dc.json", dc)
  json(dir + "/ac.json", ac)
  const goals = design.testbench.outputs ?? [{net:"out",volts:3,hz:targetHz}]
  function readings(dc,ac) {
    const freq = ac.data.find(col => col.type === "frequency").values.map(f => f.real ?? f)
    return goals.map(({net,volts,hz}) => {
      const out = run => run.data.find(col => ["v("+net+")",net].includes(col.name.toLowerCase())).values
      const zero = out(dc)[0], full = out(dc).at(-1)
      let cutoff = null
      if (hz) {
        const mag = out(ac).map(p => Math.hypot(p.real, p.img))
        const target = mag[0]/Math.sqrt(2)
        const hi = mag.findIndex(g => g <= target), lo = hi-1
        if (hi>0) {
          const ratio = Math.log(target/mag[lo])/Math.log(mag[hi]/mag[lo])
          cutoff = freq[lo]*(freq[hi]/freq[lo])**ratio
        }
      }
      return {net,zero,full,cutoff,pass:Math.abs(zero)<=0.001 && Math.abs(full-volts)<=volts*0.05 &&
        (!hz || (Number.isFinite(cutoff) && Math.abs(cutoff-hz)<=hz*0.1))}
    })
  }
  const outputs = readings(dc,ac)
  if (design.catalog && (replacement || outputs.every(o=>o.pass))) {
    const corners = await checkCorners(design,dir,replacement,
      d=>[".dc Vstim 0 5 5",".ac dec 80 0.1 10000"].map(a=>spice(d,a)), runs=>({outputs:readings(...runs)}))
    for (const [i,out] of outputs.entries()) {
      const measured = corners.map(c=>c.outputs[i])
      out.cornerFullV = [Math.min(...measured.map(o=>o.full)),Math.max(...measured.map(o=>o.full))]
      if (goals[i].hz) out.cornerCutoffHz = [Math.min(...measured.map(o=>o.cutoff)),Math.max(...measured.map(o=>o.cutoff))]
      out.pass &&= measured.every(o=>o.pass)
    }
  }
  const {zero,full,cutoff} = outputs[0]
  return {zero,full,cutoff,pass:outputs.every(o=>o.pass),...(design.catalog ? {outputs} : {})}
}
async function publish(dir) {
  for (const [kind, name] of [[1, "RC-P0.eprj3.zip"], [2, "RC-P0-gerber.zip"]]) {
    Probe.record(kind, await evidence.file(dir + "/" + name).async("base64"))
  }
  document.querySelector("#project").disabled = document.querySelector("#cam").disabled = false
}
async function route(design, dir, allowExport = true) {
  if (design.layout) return checkAndExport(design,dir,allowExport,routeChannels(design))
  const worker = new Worker("route-worker.js", {type: "module"})
  const routed = await bounded(worker, async () => {
    const router = wrap(worker)
    await router.setDisableCdnLoading(true)
    await router.setPlatformConfigProperty("partsEngineDisabled", true)
    await router.executeComponent(boardElement(design))
    await router.renderUntilSettled()
    return router.getCircuitJson()
  })
  return checkAndExport(design,dir,allowExport,routed)
}
async function inspectBoard(design,dir,routed) {
  const bytes = await (await fetch(design.catalog ? "catalog-library.zip" : "blank.zip")).arrayBuffer()
  const template = design.catalog ? await instantiateLibrary(bytes,design) : bytes
  const circuit = await manufacturingLayers(template, design, routed)
  json(dir + "/circuit.json", circuit)
  const {checks, physical, broken, files} = await request(new Worker("board-check.js"), {circuit, design})
  json(dir + "/physical.json", physical)
  json(dir + "/checks.json", checks)
  json(dir + "/broken-trace.json", broken)
  return {template,circuit,checks,physical,broken,files}
}
async function checkAndExport(design,dir,allowExport,routed,swap) {
  const {template,circuit,checks,physical,broken,files} = await inspectBoard(design,dir,routed)
  if (allowExport && checks.length === 0 && broken.errors.length > 0) {
    const candidate = await nativeProject(template, design, circuit, physical)
    const projectBytes = swap ? await patchNativePart(await swap.project.async("uint8array"),candidate,swap.ref) : candidate
    const cam = new JSZip()
    for (const [name, content] of Object.entries(files)) cam.file(name, content)
    const camBytes = await cam.generateAsync({type: "uint8array"})
    evidence.file(dir + "/RC-P0.eprj3.zip", projectBytes)
    evidence.file(dir + "/RC-P0-gerber.zip", camBytes)
  }
  return {errors: checks.length, brokenErrors: broken.errors.length, removedTrace: broken.removedTrace, layers: Object.keys(files)}
}

async function run() {
  const plan = await (await fetch("plan.json")).json()
  const engines = await (await fetch("engines.json")).json()
  const design = snapshot(plan.arguments)
  const revision = (d, manifest = engines) => revisionOf(d, manifest)
  const dir = await revision(design)
  json(dir + "/design.json", design)
  json("plan.json", plan)
  json("engines.json", engines)
  const report = {revision: dir, delivery: "UNVERIFIED", userAgent: navigator.userAgent}
  async function measure(name, task) {
    log(name + "…")
    try { report[name] = await task(); log(name + " " + JSON.stringify(report[name])) }
    catch (error) { report[name] = {error: String(error)}; log(name + " " + String(error)) }
  }
  await measure("spice", () => simulate(design, dir))
  let active = design, measured = report.spice
  if (measured.pass) {
    active = snapshot({...plan.arguments, capNf: plan.arguments.capNf === 270 ? 330 : 270})
    await measure("capChange", async () => {
      const next = await revision(active)
      json(next + "/design.json", active)
      return {revision: next, ...await simulate(active, next)}
    })
    measured = report.capChange
  }
  if (measured.pass === false) {
    await measure("modelRepair", async () => {
      const repair = await (await fetch("repair.json")).json()
      if (await revision(active, repair.failedEngines) !== repair.failed.revision ||
          ["sim-worker.js", "spice.mjs"].some(key => engines[key] !== repair.failedEngines[key]) ||
          ["zero", "full", "cutoff", "pass"].some(key => measured[key] !== repair.failed[key])) {
        throw Error("Replay design, simulator or measurements differ from the recorded failure")
      }
      json("repair.json", repair)
      active = snapshot(repair.arguments)
      const next = await revision(active)
      json(next + "/design.json", active)
      return {attempt: 1, sourceRevision: repair.failed.revision, revision: next, ...await simulate(active, next + "/repair")}
    })
    measured = report.modelRepair
  }
  report.revision = await revision(active)
  const missing = structuredClone(active)
  delete missing.parts.find(p => p.ref === "C1").model
  try { spice(missing, ".op"); report.missingModelBlocked = false }
  catch (error) { report.missingModelBlocked = String(error).includes("Missing model for C1") }
  if (measured.pass && report.missingModelBlocked) {
    await measure("board", () => route(active, report.revision))
    if (report.board.errors === 0 && report.board.brokenErrors > 0) await publish(report.revision)
  }
  json("report.json", report)
  Probe.record(0, await evidence.generateAsync({type: "base64", compression: "DEFLATE"}))
  document.querySelector("#save").disabled = false
}
function boardPreview(circuit) {
  const board = circuit.find(e => e.type === "pcb_board")
  const segments = []
  for (const t of circuit.filter(e => e.type === "pcb_trace")) {
    for (let i = 1; i < t.route.length; i++) {
      const a = t.route[i - 1], b = t.route[i]
      if (a.route_type === "wire" && b.route_type === "wire" && a.layer === b.layer)
        segments.push([a.x, a.y, b.x, b.y, a.width, a.layer])
    }
  }
  return {width: board.width, height: board.height, segments,
    pads: circuit.filter(e => ["pcb_smtpad", "pcb_plated_hole", "pcb_via"].includes(e.type)).map(e =>
      [e.x, e.y, e.width ?? e.rect_pad_width ?? e.outer_diameter, e.height ?? e.rect_pad_height ?? e.outer_diameter,
        e.hole_diameter ?? 0, e.shape === "rect" || e.shape === "circular_hole_with_rect_pad"]),
    labels: circuit.filter(e => e.type === "pcb_silkscreen_text").map(e => [e.text, e.anchor_position.x, e.anchor_position.y])}
}
async function live() {
  document.title = document.querySelector("h1").textContent = "电鳗 · EDA Harness"
  status.textContent = ""
  const engines = await (await fetch("engines.json")).json()
  json("engines.json", engines)
  const fresh = () => ({mode: location.search === "?replay" ? "offline-replay" : "koog-live",
    delivery: "UNVERIFIED", userAgent: navigator.userAgent, simulations: []})
  let report = fresh(), design, plan
  const discovered = new Set()
  window.runEdaTool = async (id, name, args) => {
    try {
      let result
      if (name === "begin_turn") {
        evidence = new JSZip()
        json("engines.json", engines)
        report = fresh()
        discovered.clear()
        design = plan = undefined
        result = {}
      } else if (name === "list_substitutions") {
        result = {substitutions:(await sourceBoard(args,revisionOf)).choices}
      } else if (name === "substitute_part") {
        if (plan || report.simulations.length) throw Error("换料需要新回合")
        const base = await sourceBoard(args,revisionOf)
        const swap = replacePart(base,args)
        plan = report.plan = base.plan
        design = swap.design
        report.searches = [swap.search]
        report.revision = await revisionOf(design,engines)
        json(report.revision+"/design.json",design)
        const change = {...swap.choice,sourceRevision:args.revision,revision:report.revision}
        report.spice = await simulate(design,report.revision,undefined,change)
        report.simulations.push({arguments:{parts:swap.parts},revision:report.revision,...report.spice})
        report.substitution = Object.assign(change,report.spice)
        if (change.pass) {
          // Rebuild the new part's manufacturing layers on the original copper.
          const original = JSON.parse(await base.circuit.async("string"))
          const routed = original.filter(e=>!e.type.startsWith("pcb_silkscreen_"))
          report.board = await checkAndExport(design,report.revision,true,routed,{project:base.project,ref:change.ref})
          if (report.board.errors || !report.board.brokenErrors) throw Error("原版铜线未通过换料后的板级检查")
        } else {
          change.hold = "换料后未达到原版指标，保留原版。"
        }
        result = change
      } else if (name === "plan_design") {
        if (plan) throw Error("本轮目标已锁定")
        plan = report.plan = measurementPlan(args)
        result = plan
      } else if (name === "search_parts") {
        result = {groups:searchParts(args.queries)}
        for (const {candidates} of result.groups) for (const p of candidates) discovered.add(p.code)
        ;(report.searches ??= []).push({queries:args.queries,...result})
      } else if (name === "plan_rc_turn") {
        if (plan || report.simulations.length || !Number.isFinite(args.targetHz) || args.targetHz <= 0 ||
            ![0, 270, 330].includes(args.lockedCapNf) || !Number.isInteger(args.r1Xmm) || Math.abs(args.r1Xmm) > 4)
          throw Error("不支持的 RC 设计参数")
        plan = report.plan = args
        result = plan
      } else if (name === "apply_and_simulate" || name === "simulate_design") {
        if (report.simulations.length >= 3 || report.board) throw Error("Design attempts exhausted")
        report.spice = report.revision = report.layoutReview = undefined
        design = name==="simulate_design" ? catalogDesign(args.parts,plan,discovered,
          location.search==="?replay" && args.scaleProbe ? 196 : undefined) : snapshot(args)
        if (plan && !design.catalog) {
          if (plan.lockedCapNf && plan.lockedCapNf !== args.capNf) throw Error("所选电容与用户指定值不符")
          design.parts.find(p => p.ref === "R1").x = plan.r1Xmm
          design.testbench.targetHz = plan.targetHz
        }
        report.revision = await revisionOf(design, engines)
        json(report.revision + "/design.json", design)
        let measured = await simulate(design, report.revision, plan?.targetHz)
        if (design.layout && measured.pass && !plan.r1Xmm) {
          const trial = await reviewLayout(design,async candidate=>{
            const revision = await revisionOf(candidate,engines)
            json(revision+"/design.json",candidate)
            return {revision,board:await inspectBoard(candidate,revision,routeChannels(candidate))}
          })
          if (trial) {
            report.layoutReview = trial.review
            if (!trial.winner) throw Error("没有合格布局，已阻止导出。"+trial.review.rounds.map(r=>r.rejected).join("；"))
            if (trial.winner!==design) {
              design = trial.winner
              report.revision = trial.review.revision
              measured = await simulate(design,report.revision,plan?.targetHz)
            }
          }
        }
        report.spice = measured
        result = {revision: report.revision, ...report.spice}
        if (!result.pass && result.type==="measurements") {
          const candidates=searchParts([{kind:"resistor"},{kind:"capacitor"}])
            .flatMap(group=>group.candidates).filter(p=>discovered.has(p.code))
          result.estimatedOptions=passiveChoices(design,candidates,result.readings)
        }
        if (design.catalog && !design.testbench.circuitType && !result.pass) {
          result.tuning = result.outputs.flatMap((o,i) => {
            const goal = plan.outputs[i]
            const cap = design.parts.find(p=>p.kind==="capacitor" && p.pins.includes(o.net) && p.pins.includes("0"))
            if (!cap || !o.cutoff || !goal.hz || o.pass) return []
            const estimate = cap.value*o.cutoff/goal.hz
            const choices = searchParts([{kind:"capacitor"}])[0].candidates.filter(p=>discovered.has(p.code))
              .sort((a,b)=>Math.abs(a.value-estimate)-Math.abs(b.value-estimate)).slice(0,2)
            return [{net:o.net,ref:cap.ref,currentNf:cap.value*1e9,estimatedNf:estimate*1e9,
              choices:choices.map(p=>({code:p.code,nF:p.value*1e9,parameters:p.parameters}))}]
          })
        }
        if (plan) result.canExport = design.catalog || (args.upperOhm === 10000 && args.lowerOhm === 15000 && args.capNf === 270)
        report.simulations.push({arguments: args, ...result})
      } else if (name === "route_and_export" || name === "preview_board") {
        const exporting = name === "route_and_export"
        if (!report.spice || args.revision !== report.revision) throw Error("Unverified design revision")
        if (exporting && !report.spice.pass) throw Error("仿真指标未通过，已阻止导出")
        report.board = await route(design, report.revision, exporting)
        if (report.board.errors || !report.board.brokenErrors) throw Error("板级检查失败，请查看 checks.json")
        result = {revision: report.revision, ...report.board}
      } else if (name === "finish") {
        if (!args.error && !args.hold && (!report.spice?.pass || !report.board || report.board.errors ||
            !report.board.brokenErrors || !evidence.file(report.revision+"/RC-P0.eprj3.zip") ||
            args.revision !== report.revision)) throw Error("Incomplete run")
        if (args.error || args.hold) {
          evidence.remove(report.revision + "/RC-P0.eprj3.zip")
          evidence.remove(report.revision + "/RC-P0-gerber.zip")
        } else {
          await publish(report.revision)
        }
        if (args.provider === "sample") report.mode = "offline-sample"
        if (args.provider === "local") report.mode = "local-substitution"
        report.agent = args
        json("report.json", report)
        Probe.record(0, await evidence.generateAsync({type: "base64", compression: "DEFLATE"}))
        document.querySelector("#save").disabled = false
        result = {status: args.error ? "FAILED" : args.hold ? "HELD" : "EXPORTED"}
        if (location.search === "?chat") {
          Object.assign(result, {plan, revision: report.revision, simulations: report.simulations, board: report.board})
          if (report.layoutReview) result.layoutReview = report.layoutReview
          if (report.substitution) result.substitution = report.substitution
          if (result.status==="EXPORTED") result.substitutions = substitutions(design)
          const geometry = evidence.file(report.revision + "/circuit.json")
          if (geometry) result.preview = boardPreview(JSON.parse(await geometry.async("string")))
        }
      } else throw Error("Unknown EDA tool")
      log(name + " " + JSON.stringify(result))
      KoogBridge.complete(id, JSON.stringify(result), "")
    } catch (error) {
      log(name + " " + String(error))
      KoogBridge.complete(id, "", String(error))
    }
  }
  log("等待 Koog 调度")
  KoogBridge.ready()
}
const task = ["?live", "?chat", "?replay"].includes(location.search) ? live : run
task().catch(e => log("ERROR " + e))
