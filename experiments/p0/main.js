import {wrap} from "comlink"
import JSZip from "jszip"
import {boardElement, snapshot, spice} from "./design.js"
import {manufacturingLayers, nativeProject} from "./native.js"

const evidence = new JSZip()
const status = document.querySelector("#status")
function log(message) {
  status.textContent += "\n" + message
  console.info(message)
}
function json(name, value) { evidence.file(name, JSON.stringify(value, null, 2)) }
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
function request(worker, data) {
  return bounded(worker, () => new Promise((resolve, reject) => {
    worker.onerror = e => reject(Error(e.message))
    worker.onmessage = ({data}) => data.error ? reject(Error(data.error)) : resolve(data)
    worker.postMessage(data)
  }))
}
async function simulate(design, dir) {
  const decks = [".dc Vstim 0 5 0.5", ".ac dec 80 0.1 10000"].map(a => spice(design, a))
  decks.forEach((deck, i) => evidence.file(dir + ["/dc.cir", "/ac.cir"][i], deck))
  const {runs: [dc, ac]} = await request(new Worker("sim-worker.js", {type: "module"}), decks)
  json(dir + "/dc.json", dc)
  json(dir + "/ac.json", ac)
  const out = run => run.data.find(col => ["v(out)", "out"].includes(col.name.toLowerCase())).values
  const freq = ac.data.find(col => col.type === "frequency").values.map(f => f.real ?? f)
  const mag = out(ac).map(p => Math.hypot(p.real, p.img))
  const target = mag[0] / Math.sqrt(2)
  const hi = mag.findIndex(g => g <= target)
  if (hi < 1) throw Error("Missing -3 dB crossing")
  const lo = hi - 1
  const ratio = Math.log(target / mag[lo]) / Math.log(mag[hi] / mag[lo])
  const cutoff = freq[lo] * (freq[hi] / freq[lo]) ** ratio
  const zero = out(dc)[0], full = out(dc).at(-1)
  return {zero, full, cutoff, pass: Math.abs(zero) <= 0.001 && Math.abs(full - 3) <= 0.15 && Math.abs(cutoff - 100) <= 10}
}
async function route(design, dir) {
  const worker = new Worker("route-worker.js", {type: "module"})
  const routed = await bounded(worker, async () => {
    const router = wrap(worker)
    await router.setDisableCdnLoading(true)
    await router.setPlatformConfigProperty("partsEngineDisabled", true)
    await router.executeComponent(boardElement(design))
    await router.renderUntilSettled()
    return router.getCircuitJson()
  })
  const template = await (await fetch("blank.zip")).arrayBuffer()
  const circuit = await manufacturingLayers(template, design, routed)
  json(dir + "/circuit.json", circuit)
  const {checks, physical, broken, files} = await request(new Worker("board-check.js"), {circuit, design})
  json(dir + "/physical.json", physical)
  json(dir + "/checks.json", checks)
  json(dir + "/broken-trace.json", broken)
  if (checks.length === 0 && broken.errors.length > 0) {
    const projectBytes = await nativeProject(template, design, circuit, physical)
    const cam = new JSZip()
    for (const [name, content] of Object.entries(files)) cam.file(name, content)
    const camBytes = await cam.generateAsync({type: "uint8array"})
    evidence.file(dir + "/RC-P0.eprj3.zip", projectBytes)
    evidence.file(dir + "/RC-P0-gerber.zip", camBytes)
    Probe.record(1, new Uint8Array(projectBytes).toBase64())
    Probe.record(2, new Uint8Array(camBytes).toBase64())
    document.querySelector("#project").disabled = document.querySelector("#cam").disabled = false
  }
  return {errors: checks.length, brokenErrors: broken.errors.length, removedTrace: broken.removedTrace, layers: Object.keys(files)}
}

async function run() {
  const plan = await (await fetch("plan.json")).json()
  const engines = await (await fetch("engines.json")).json()
  const design = snapshot(plan.arguments)
  const revision = async (d, manifest = engines) => Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",
    new TextEncoder().encode(JSON.stringify({design: d, engines: manifest})))), n => n.toString(16).padStart(2, "0")).join("")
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
  }
  json("report.json", report)
  Probe.record(0, await evidence.generateAsync({type: "base64", compression: "DEFLATE"}))
  document.querySelector("#save").disabled = false
}
run().catch(e => log("ERROR " + e))
