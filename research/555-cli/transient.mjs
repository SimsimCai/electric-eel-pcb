import {readFileSync, writeFileSync} from "node:fs"
import {join} from "node:path"
import {createHash} from "node:crypto"

globalThis.window = globalThis
globalThis.self = globalThis
globalThis.location = {href:"https://localhost/"}
const {Simulation} = await import("../../experiments/p0/node_modules/eecircuit-engine/dist/eecircuit-engine.mjs")
const work = process.argv[2]
const raw = readFileSync(new URL("design.json", import.meta.url))
const design = JSON.parse(raw)
const parts = Object.fromEntries(design.parts.map(p=>[p.ref,p]))
const native = JSON.parse(readFileSync(join(work,"sch-netlist.json")))
const pins = {}
for (const c of Object.values(native.components)) {
  const ref = c.props.Designator
  if (c.props["Supplier Part"] !== parts[ref].code) throw Error("BOM mismatch "+ref)
  const aliases = {GND:"0",TIME:"n_timing"}
  pins[ref] = Object.fromEntries(Object.values(c.pinInfoMap).map(p=>[p.number,aliases[p.net]??p.net]))
}
const models = JSON.parse(readFileSync(new URL("../../experiments/android/build/eda-assets/vendor-models.json",import.meta.url)))
const led = models[parts.D1.code]
const spice = new Simulation()
await spice.start()
const report = []
for (const [battery,usb] of [[3,0],[3.7,0],[4.2,0],[3.7,5]]) {
  const pin = (ref,...nums) => nums.map(n=>pins[ref][n]).join(" ")
  const passives = design.parts.filter(p=>/^[RC]/.test(p.ref)).map(p=>p.ref+" "+pin(p.ref,1,2)+" "+p.value)
  const deck = [
    "555 breathing light; native schematic pin order; 25 C",
    "VBAT "+pin("J2",1,2)+" "+battery,
    ...(usb ? ["VUSB "+pin("J1","A4B9","A1B12")+" "+usb] : []), ...passives,
    "MQ1 "+pin("Q1",3,1,2,2)+" PM", ".model PM PMOS(level=1 vto=-1 kp=1)",
    "MQ2 "+pin("Q2",3,1,2,2)+" NM", ".model NM NMOS(level=1 vto=1.4 kp=0.12)",
    "XD1 "+pin("D1",2,1)+" "+led.entry, led.text,
    "XU2 "+pin("U2",1,2,3,4,5,6,8)+" TIMER",
    ".subckt TIMER g trig out reset ctrl thr vcc",
    "Rtop vcc ctrl 100k", "Rbot ctrl g 200k",
    // Pins 2 and 6 are physically tied. Hysteresis trips at CTRL/2 and CTRL.
    "Bcmp cmp g V=(v(trig,g)+v(thr,g))/(2*max(v(ctrl,g),0.05))-0.75",
    "Sc state g cmp g HYST OFF", ".model HYST SW(Ron=1 Roff=1e12 Vt=0 Vh=0.25)",
    "Rpull vcc state 1meg", "Bdr drive g V=(v(reset,g)>0.5 ? v(state,g) : 0)",
    "Rout drive out 60", "Ridle vcc g 30k", ".ends TIMER",
    ".options method=gear", ".temp 25", ".save v(RUN) v(OUT) v(n_timing) v(ENV) v(SENSE)",
    ".tran 2m 18 0 2m uic", ".end"
  ].join("\n")
  spice.setNetList(deck)
  const result = await spice.runSim()
  if (!result.numPoints || spice.getError().length) throw Error(JSON.stringify(spice.getError()))
  const series = Object.fromEntries(result.data.map(d=>[d.name,d.values]))
  const t = series.time, run = series["v(run)"], out = series["v(out)"]
  // Source resistor is the sole DC path for D1/Q2. Current is in milliamperes.
  const current = series["v(sense)"].map(v=>1000*v/Number(parts.R7.value))
  if (t.at(-1)<17.999) throw Error("Truncated transient")
  const stable = current.filter((_,i)=>t[i]>=5)
  const min = Math.min(...stable), max = Math.max(...stable)
  const edges = []
  for (let i=1;i<t.length;i++) if (t[i]>4 && out[i]>battery/2 && out[i-1]<=battery/2) edges.push(i)
  const cycles = []
  for(let n=1;n<edges.length;n++){
    const i0=edges[n-1], i1=edges[n]
    const window = current.slice(i0,i1+1)
    const lo = Math.min(...window), hi = Math.max(...window)
    const low = lo+0.1*(hi-lo), high = lo+0.9*(hi-lo)
    const crosses = (threshold,rising) => {
      for(let i=i0+1;i<=i1;i++) {
        if (rising ? current[i-1]<threshold && current[i]>=threshold : current[i-1]>threshold && current[i]<=threshold)
          return t[i-1]+(t[i]-t[i-1])*(threshold-current[i-1])/(current[i]-current[i-1])
      }
      throw Error("Missing current crossing")
    }
    cycles.push({periodS:t[i1]-t[i0],riseS:crosses(high,true)-crosses(low,true),
      fallS:crosses(low,false)-crosses(high,false)})
  }
  const pass = usb ? max<0.001 : min<0.02 && max>0.5 && max<12 && cycles.length>=3 &&
    cycles.every(c=>c.periodS>2.5 && c.periodS<3.6 && c.riseS>0.1 && c.fallS>0.1)
  const entry={batteryV:battery,usbV:usb,points:t.length,minLedMA:min,maxLedMA:max,cycles,pass}
  report.push(entry)
  if (battery===3.7 && !usb) {
    const rows = ["time_s,run_V,out_V,timing_V,envelope_V,led_mA"]
    for (let i=0;i<t.length;i+=5) rows.push([t[i],run[i],out[i],series["v(n_timing)"][i],series["v(env)"][i],current[i]].map(x=>x.toPrecision(7)).join(","))
    writeFileSync(join(work,"waveform.csv"),rows.join("\n")+"\n")
    writeFileSync(join(work,"nominal.cir"),deck.replace(led.text,'.include "WL-SMCW.lib"')+"\n")
  }
  console.log(JSON.stringify(entry))
}
writeFileSync(join(work,"transient.json"),JSON.stringify({engine:"ngspice via eecircuit-engine",
  designSHA256:createHash("sha256").update(raw).digest("hex"),report},null,2)+"\n")
if (report.some(r=>!r.pass)) process.exitCode=1
