import {build} from "esbuild"
import {createHash} from "node:crypto"
import {execFileSync} from "node:child_process"
import {copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync} from "node:fs"
import {fileURLToPath} from "node:url"
import {packageVendorModels} from "./vendor-models.mjs"

process.chdir(fileURLToPath(new URL(".", import.meta.url)))
const output = "../android/build/eda-assets"
mkdirSync(output, {recursive: true})
const router = output + "/route-worker.js"
if (!existsSync(router)) {
  const tar = "../android/build/tscircuit-0.0.3315.tgz"
  execFileSync("curl", ["-fLsS", "--retry", "2", "https://registry.npmjs.org/tscircuit/-/tscircuit-0.0.3315.tgz", "-o", tar])
  writeFileSync(router, execFileSync("tar", ["-xzOf", tar, "package/dist/webworker.min.js"], {maxBuffer: 32 * 1024 * 1024}))
}
const hash = data => createHash("sha256").update(data).digest("hex")
if (hash(readFileSync(router)) !== "360b933639f257668b96009bd7529699c29ed01237a76aed63129793d61da306") throw Error("Unexpected routing worker")
copyFileSync("node_modules/eecircuit-engine/dist/eecircuit-engine.mjs", output + "/spice.mjs")
copyFileSync("sim-worker.js", output + "/sim-worker.js")
await build({absWorkingDir: process.cwd(), entryPoints: ["main.js", "board-check.js"], bundle: true, platform: "browser", outdir: output})
await packageVendorModels(output)
const inputs = ["route-worker.js", "spice.mjs", "sim-worker.js", "main.js", "board-check.js", "vendor-models.json"]
const hashes = Object.fromEntries(inputs.map(n => [n, hash(readFileSync(output + "/" + n))]))
hashes["blank.zip"] = hash(readFileSync("page/blank.zip"))
hashes["catalog-library.zip"] = hash(readFileSync("page/catalog-library.zip"))
writeFileSync(output + "/engines.json", JSON.stringify(hashes))
