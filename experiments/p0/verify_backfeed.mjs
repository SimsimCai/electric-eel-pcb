import assert from "node:assert/strict"
import {readFileSync} from "node:fs"
import JSZip from "jszip"
import {activeBench} from "./operating-point.js"

const archive = await JSZip.loadAsync(readFileSync(process.argv[2]))
const [snapshot] = archive.file(/\/design\.json$/)
const design = JSON.parse(await snapshot.async("string"))
const runs = JSON.parse(await archive.file(snapshot.name.replace("design.json","op.json")).async("string"))
const models = JSON.parse(readFileSync(new URL("../android/build/eda-assets/vendor-models.json",import.meta.url)))
const measured = activeBench(design,models).measure(runs)
assert(measured.leakA < 1e-6 && measured.gpioInjectedA > 0.0049 && measured.offSupplyA > 0.0049)
assert.equal(measured.pass,false)
assert.throws(()=>activeBench(design,{}),/缺少料号对应的模型/)
console.log(JSON.stringify({measured,missingModelRejected:true},null,2))
