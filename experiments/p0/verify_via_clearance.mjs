import assert from "node:assert/strict"
import {readFile} from "node:fs/promises"
import JSZip from "jszip"
import {physicalNets, viaToSmdErrors} from "./physical.js"

const path = new URL("../../research/general-avd/size-matrix-avd.zip",import.meta.url)
const archive = await JSZip.loadAsync(await readFile(path))
const results = {}
for (const [name,pin,gap] of [
  ["ladder-12","R2.1",0.10001],["mixed-20","C1.2",0.14774],["mixed-16"],["parallel-16"]
]) {
  const run = await JSZip.loadAsync(await archive.file(name+"/run.zip").async("uint8array"))
  const json = async key=>JSON.parse(await run.file(key).async("string"))
  const {revision} = await json("report.json")
  const circuit = await json(revision+"/circuit.json")
  const design = await json(revision+"/design.json")
  const errors = viaToSmdErrors(circuit,physicalNets(circuit,design).pins)
  assert.equal(errors.length,pin ? 1 : 0,name)
  if (pin) {
    assert.equal(errors[0].pin,pin)
    assert.ok(Math.abs(errors[0].actualMm-gap)<0.00001)
    assert.equal(errors[0].minimumMm,0.1524)
  }
  results[name] = errors
}
console.log(JSON.stringify(results,null,2))
