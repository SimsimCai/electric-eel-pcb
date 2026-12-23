import {build} from "esbuild"
import JSZip from "jszip"
import {createHash} from "node:crypto"
import {execFileSync} from "node:child_process"
import {copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync} from "node:fs"
import {fileURLToPath} from "node:url"
import {packageVendorModels} from "./vendor-models.mjs"

process.chdir(fileURLToPath(new URL(".", import.meta.url)))
const output = "../android/build/eda-assets"
mkdirSync(output, {recursive: true})
const router = "../android/build/tscircuit-0.0.3315-worker.js"
if (!existsSync(router)) {
  const tar = "../android/build/tscircuit-0.0.3315.tgz"
  execFileSync("curl", ["-fLsS", "--retry", "2", "https://registry.npmjs.org/tscircuit/-/tscircuit-0.0.3315.tgz", "-o", tar])
  writeFileSync(router, execFileSync("tar", ["-xzOf", tar, "package/dist/webworker.min.js"], {maxBuffer: 32 * 1024 * 1024}))
}
const hash = data => createHash("sha256").update(data).digest("hex")
const worker = readFileSync(router, "utf8")
if (hash(worker) !== "360b933639f257668b96009bd7529699c29ed01237a76aed63129793d61da306") throw Error("Unexpected routing worker")
// The pinned worker embeds Manifold twice as base64 and once as a data URL.
const manifold = worker.match(/manifold_wasm_base64_default="([A-Za-z0-9+/=]+)"/)[1]
const sharedWorker = worker.replaceAll('"'+manifold+'"', "eelManifold")
  .replace('"data:application/wasm;base64,'+manifold+'"', '"data:application/wasm;base64,"+eelManifold')
if (sharedWorker.includes(manifold)) throw Error("Unexpected Manifold embedding")
writeFileSync(output + "/route-worker.js", 'const eelManifold="'+manifold+'";\n'+sharedWorker)
// EEcircuit 1.9.0 embeds the same ngspice binary in both browser and Node URLs.
const spice = readFileSync("node_modules/eecircuit-engine/dist/eecircuit-engine.mjs", "utf8")
const urls = spice.match(/data:application\/wasm;base64,[A-Za-z0-9+/=]+/g)
if (urls?.length!==2 || urls[0]!==urls[1]) throw Error("Unexpected EEcircuit WASM URLs")
const wasm = Buffer.from(urls[0].split(",")[1],"base64")
if (!WebAssembly.validate(wasm)) throw Error("Invalid ngspice WASM")
writeFileSync(output + "/spice.wasm", wasm)
writeFileSync(output + "/spice.mjs", spice.replaceAll(urls[0],"spice.wasm"))
copyFileSync("node_modules/eecircuit-engine/LICENSE", output + "/EEcircuit-LICENSE.txt")
copyFileSync("sim-worker.js", output + "/sim-worker.js")
await build({absWorkingDir: process.cwd(), entryPoints: ["main.js", "board-check.js"], bundle: true, platform: "browser",
  minify:true, keepNames:true, legalComments:"eof", outdir: output})
await packageVendorModels(output)
// This benchmark supplies only the acceptance criteria. No netlist or proposed BOM.
const spec = JSON.parse(readFileSync("monitor-100.json"))
const contract = {source:spec.source,partCount:spec.partCount,loads:[],ports:[],checks:[],requiredParts:[]}
contract.portGroups = Array.from({length:spec.stations},(_,i)=>Object.keys(spec.outputs).map(name=>name+(i+1)))
for (const [name, checks] of Object.entries(spec.outputs)) {
  for (let station=1; station<=spec.stations; station++) {
    const net = name+station
    contract.loads.push({net,ohms:spec.loadOhms})
    contract.ports.push([spec.source.net,"0",net])
    contract.checks.push(...checks.map(c=>({...c,net})))
    for (const kind of spec.required[name] ?? []) contract.requiredParts.push({kind,net,count:1})
  }
}
writeFileSync(output+"/monitor-100.json",JSON.stringify({title:spec.title,wish:spec.wish,contract}))
// Only ship the final tool inputs. Recompute all measurements, copper and exports on the phone.
for (const [name, path] of [["triple", "general-avd/triple-live"], ["mixed", "20-avd/mixed-live"],
  ["hundred", "100-avd/independent-replay"]]) {
  const archive = await JSZip.loadAsync(readFileSync("../../research/" + path + ".zip"))
  const report = JSON.parse(await archive.file("report.json").async("string"))
  if (name==="hundred") report.plan.contract.portGroups = contract.portGroups
  writeFileSync(output + "/" + name + ".json", JSON.stringify({
    sourceRevision: report.revision, plan: report.plan, design: report.simulations.at(-1).arguments,
    searches: report.searches.map(({queries}) => ({queries}))
  }))
}
const inputs = ["route-worker.js", "spice.mjs", "spice.wasm", "sim-worker.js", "main.js", "board-check.js", "vendor-models.json"]
const hashes = Object.fromEntries(inputs.map(n => [n, hash(readFileSync(output + "/" + n))]))
hashes["blank.zip"] = hash(readFileSync("page/blank.zip"))
hashes["catalog-library.zip"] = hash(readFileSync("page/catalog-library.zip"))
writeFileSync(output + "/engines.json", JSON.stringify(hashes))
