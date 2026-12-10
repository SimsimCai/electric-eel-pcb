import {createHash} from "node:crypto"
import {execFileSync} from "node:child_process"
import {existsSync, mkdirSync, readFileSync, writeFileSync} from "node:fs"
import JSZip from "jszip"

// Keep the upstream binaries in the build cache. Production EDA never downloads a model.
export async function packageVendorModels(output) {
  const cache = "../android/build/vendor-models"
  mkdirSync(cache, {recursive:true})
  function upstream(file, url, expected) {
    const path = cache + "/" + file
    const bytes = existsSync(path) ? readFileSync(path) : execFileSync("curl", ["-fLsS","--retry","2",url])
    if (createHash("sha256").update(bytes).digest("hex") !== expected) throw Error("Unexpected model hash: "+file)
    writeFileSync(path,bytes)
    return bytes
  }
  const library = upstream("WL-SMCW.lib",
    "https://raw.githubusercontent.com/WurthElektronik/LTspice-Library/1bee3b805fbf84138e07315c862fed2d44d68b33/sub/WL-SMCW.lib",
    "99e53e2fcbaa449e23a3b9b381ee6d5ff0e5a6419195c45216057199413f32c2").toString("latin1")
  const led = library.match(/^\.subckt 0603_150060RS75000\b[\s\S]*?^\.ends\s*$/im)[0]
  const zip = await JSZip.loadAsync(upstream("slpm075b.zip","https://www.ti.com/lit/zip/slpm075",
    "0ce4852cc3ceb880e47ab21f17305dcc02201b9f090bdaaad1c8080c42655da9"))
  const mos = (await zip.file("CSD13381F4.lib").async("string")).replaceAll("\r","")
    .replace(/^(\.param\s+\w+)\s+([^\n]+)/gim,"$1=$2")
    .replace("LEVEL  = 7","LEVEL  = 49").replace("DBD {1/14}","DBD area={1/14}")
  writeFileSync(output+"/vendor-models.json",JSON.stringify({
    C3030991:{entry:"0603_150060RS75000",text:led}, C179868:{entry:"CSD13381F4",text:mos}
  }))
}
