import library from "./page/catalog.json"

export function searchParts(queries) {
  if (!Array.isArray(queries) || !queries.length) throw Error("请提供器件类别和可选的 SI 数值范围")
  return queries.map(({kind, min, max, code}) => ({
    kind, candidates: library.filter(p => p.kind === kind && (!code || p.code === code) &&
      (min == null || p.value >= min) && (max == null || p.value <= max))
      .map(({code, mpn, kind, value, footprint, parameters, pads}) =>
        ({code, mpn, kind, value, footprint, parameters, pins: pads.map(p => p.num)}))
  }))
}

const validNet = n => typeof n === "string" && (n === "0" || (/^[a-z][a-z0-9_]{0,15}$/.test(n) && !["src","gnd"].includes(n)))

export function measurementPlan({outputs, lockedCapNf, r1Xmm}) {
  if (!Array.isArray(outputs) || !outputs.length || outputs.some(o => !validNet(o.net) || ["in","0"].includes(o.net) ||
      !Number.isFinite(o.volts) || o.volts <= 0 || o.volts > 5 ||
      !Number.isFinite(o.hz) || o.hz < 0 || o.hz > 9000) ||
      new Set(outputs.map(o => o.net)).size !== outputs.length) throw Error("输出节点或测量目标无效")
  if (!Number.isFinite(lockedCapNf) || lockedCapNf < 0 || !Number.isInteger(r1Xmm) || Math.abs(r1Xmm) > 4)
    throw Error("超出电容或 R1 位置约束")
  return {outputs, lockedCapNf, r1Xmm}
}

export function catalogDesign(list, plan, discovered) {
  if (!Array.isArray(list) || !list.length || list.length > 8) throw Error("单板最多 8 个实物器件，含接口")
  const refs = new Set(), nets = new Map(), external = new Set()
  const slots = new Map()
  const groupNets = plan.outputs.map(o => o.net)
  const parts = list.map(({ref, code, pins}) => {
    const p = library.find(row => row.code === code)
    if (!p || !discovered.has(code)) throw Error("须先检索并选择真实料号：" + code)
    const prefix = {resistor:"R", capacitor:"C", pinheader:"J"}[p.kind]
    if (!new RegExp("^" + prefix + "[1-9][0-9]?$").test(ref) || refs.has(ref)) throw Error("无效或重复的位号：" + ref)
    refs.add(ref)
    if (!Array.isArray(pins) || pins.length !== p.pads.length || !pins.every(validNet)) throw Error("物理脚号映射无效：" + ref)
    for (const net of pins) {
      nets.set(net,(nets.get(net) ?? 0)+1)
      if (p.kind === "pinheader") external.add(net)
    }
    const group = Math.max(0, groupNets.findIndex(n => pins.includes(n)))
    let role = p.kind
    if (role === "resistor") role = pins.includes("in") ? "input resistor" : "other resistor"
    const key = group + "/" + role
    const slot = slots.get(key) ?? 0
    slots.set(key,slot+1)
    const column = (group - (groupNets.length-1)/2)*16
    const [dx,dy] = {pinheader:[0,0],capacitor:[1.27,-5],"input resistor":[0,4],"other resistor":[1.27,-2.5]}[role]
    const x = column + dx + slot*5 + (ref==="R1" ? plan.r1Xmm : 0)
    return {ref, code, kind:p.kind, model:prefix==="J"?undefined:prefix, value:p.value, mpn:p.mpn,
      footprint:p.footprint, pads:p.pads, sample:p.sample, anchors:p.anchors, pins, x, y:dy,
      angle:p.kind === "pinheader" || pins[0] === "in" ? 0 : 180}
  })
  if (plan.lockedCapNf && !parts.some(p => p.ref==="C1" && Math.abs(p.value*1e9-plan.lockedCapNf)<0.001))
    throw Error("C1 必须保留用户指定的容值")
  for (const net of ["in","0",...groupNets]) if (!external.has(net))
    throw Error("接口上缺少 " + net + "。若分支节点使用了别名，把接口和分支各引脚统一改为冻结的目标名称：" + groupNets.join(", "))
  for (const [net,count] of nets) if (count < 2) {
    const pin = parts.find(p => p.pins.includes(net))
    throw Error("悬空网络 " + net + " 只接到 " + pin.ref + "." + (pin.pins.indexOf(net)+1) +
      "。同一节点用完全相同的名字连接，直接改引脚网络名即可，无需增加器件。输出目标：" + groupNets.join(", "))
  }
  return {catalog:true, testbench:{sourceOhm:50,loadOhm:1e6,fullScale:5,outputs:plan.outputs}, parts}
}
