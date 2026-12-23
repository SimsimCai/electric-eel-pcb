import library from "./page/catalog.json"
import limits from "./page/design-limits.json"
import {validateContract} from "./measurement-bench.js"
import {placeChannels} from "./channel-router.js"

export function searchParts(queries) {
  if (!Array.isArray(queries) || !queries.length) throw Error("请提供器件类别和可选的 SI 数值范围")
  return queries.map(({kind, min, max, code, online}) => ({
    kind, candidates: library.filter(p => p.kind === kind && (!code || p.code === code) &&
      (!online || online.hits.some(hit=>hit.code===p.code && hit.mpn===p.mpn)) &&
      (min == null || p.value >= min) && (max == null || p.value <= max))
      .map(({code, mpn, kind, value, footprint, parameters, pads, pinRoles}) =>
        ({code, mpn, kind, value, footprint, parameters, pins: pads.map(p => p.num),pinRoles}))
  }))
}

const validNet = n => typeof n === "string" && (n === "0" || (/^[a-z][a-z0-9_]{0,15}$/.test(n) && n !== "gnd"))

export function measurementPlan({outputs, lockedCapNf, r1Xmm, circuitType="rc", targetMa, contract, wish}) {
  if (circuitType==="measurements") return {circuitType, contract:validateContract(contract,validNet,wish)}
  if (["led","mosfet","switch_led"].includes(circuitType)) {
    if (circuitType!=="mosfet" && !(targetMa>0 && targetMa<=30)) throw Error("LED 目标电流须在 0 至 30 mA 范围内")
    return {circuitType,fullScale:5,temperature:25,...(circuitType==="led" ? {targetMa} :
      {gateVolts:3.3,loadOhm:1000,maxDropV:0.1,maxLeakA:1e-6,...(circuitType==="switch_led"?{targetMa}:{})}),outputs:[],lockedCapNf:0,r1Xmm:0}
  }
  if (circuitType!=="rc") throw Error("不支持的测试台")
  if (!Array.isArray(outputs) || !outputs.length || outputs.some(o => !validNet(o.net) || ["in","0","src"].includes(o.net) ||
      !Number.isFinite(o.volts) || o.volts <= 0 || o.volts > 5 ||
      !Number.isFinite(o.hz) || o.hz < 0 || o.hz > 9000) ||
      new Set(outputs.map(o => o.net)).size !== outputs.length) throw Error("输出节点或测量目标无效")
  if (!Number.isFinite(lockedCapNf) || lockedCapNf < 0 || !Number.isInteger(r1Xmm) || Math.abs(r1Xmm) > 4)
    throw Error("超出电容或 R1 位置约束")
  return {outputs, lockedCapNf, r1Xmm}
}

export function catalogDesign(list, plan, discovered, limit=limits.maxParts) {
  if (!Array.isArray(list) || !list.length || list.length > limit) throw Error("单板最多 "+limit+" 个实物器件，含接口")
  if (plan.contract?.partCount && list.length!==plan.contract.partCount)
    throw Error("需要 "+plan.contract.partCount+" 个实物位号，当前 "+list.length+" 个，含接口")
  const refs = new Set(), nets = new Map(), external = new Set()
  const slots = new Map()
  const mixed = plan.circuitType==="switch_led"
  const active = mixed || ["led","mosfet"].includes(plan.circuitType)
  const general = plan.circuitType==="measurements"
  const groupNets = general ? plan.contract.loads.map(l=>l.net) : plan.outputs.map(o => o.net)
  let connectors = 0, components = 0
  const parts = list.map(({ref, code, pins}) => {
    const p = library.find(row => row.code === code)
    if (!p || !discovered.has(code)) throw Error("须先检索并选择真实料号：" + code)
    const prefix = {resistor:"R", capacitor:"C", pinheader:"J",led:"D",mosfet:"Q"}[p.kind]
    if (p.modelPins && !general && !mixed && p.kind!==plan.circuitType) throw Error("所选有源器件与测试台不符")
    if (!new RegExp("^" + prefix + "(?:[1-9][0-9]?|100)$").test(ref) || refs.has(ref)) throw Error("无效或重复的位号：" + ref)
    refs.add(ref)
    if (!Array.isArray(pins) || pins.length !== p.pads.length) throw Error("物理脚号映射无效：" + ref + " 需要 " + p.pads.length + " 个引脚网络")
    if (!pins.every(validNet)) throw Error(ref+" 网络名无效："+JSON.stringify(pins.filter(n=>!validNet(n)))+"。地必须写成字符串 0，其他节点用小写字母开头，限小写字母、数字或下划线，最长 16 位。")
    if (!general && pins.includes("src")) throw Error("旧版测试台保留 src，请改用其他节点名")
    if (p.kind!=="pinheader" && new Set(pins).size===1) throw Error(ref+" 的全部引脚被短接")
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
    const column = active ? 0 : (group - (groupNets.length-1)/2)*16
    const index = general && (p.kind==="pinheader" ? connectors++ : components++)
    const [dx,dy] = general ? (p.kind==="pinheader" ? [-5-8*index,0] : [2+5*Math.floor(index/3),[3,-3,0][index%3]]) : (active ? {pinheader:[-5,0],led:mixed?[9,-3]:[4,-2],mosfet:[4,-2],"input resistor":[3,4],"other resistor":[0,4]} :
      {pinheader:[0,0],capacitor:[1.27,-5],"input resistor":[0,4],"other resistor":[1.27,-2.5]})[role] ?? []
    if (!Number.isFinite(dx)) throw Error("测试台尚未验证此类器件："+p.kind)
    const x = general ? dx : column + dx + slot*5 + (ref==="R1" ? plan.r1Xmm : 0)
    return {ref, code, kind:p.kind, model:prefix==="J"?undefined:prefix, value:p.value, mpn:p.mpn,
      ...(["resistor","capacitor"].includes(p.kind) ? {tolerance:Number(p.parameters.match(/±([\d.]+)%/)[1])/100} : {}),
      footprint:p.footprint, pads:p.pads, sample:p.sample, anchors:p.anchors, pins, x, y:dy,
      ...(p.modelPins ? {modelPins:p.modelPins} : {}),
      angle:general || active || p.kind === "pinheader" || pins[0] === "in" ? 0 : 180}
  })
  if (plan.lockedCapNf && !parts.some(p => p.ref==="C1" && Math.abs(p.value*1e9-plan.lockedCapNf)<0.001))
    throw Error("C1 必须保留用户指定的容值")
  if (plan.contract?.ports) {
    const available = parts.filter(p=>p.kind==="pinheader").map(p=>p.pins.join(","))
    for (const pins of plan.contract.ports) {
      const index = available.indexOf(pins.join(","))
      if (index<0) throw Error("缺少独立接口，按脚号连接 "+pins.join(","))
      available.splice(index,1)
    }
  }
  for (const req of plan.contract?.requiredParts ?? []) {
    const found=parts.filter(p=>p.kind===req.kind && (!req.net || p.pins.includes(req.net)) &&
      (req.value===undefined || Math.abs(p.value/req.value-1)<1e-9))
    if (req.exact ? found.length!==req.count : found.length<req.count)
      throw Error("未满足用户锁定的实物要求："+JSON.stringify(req)+"，当前匹配 "+found.length+" 件")
  }
  for (const kind of mixed ? ["mosfet","led"] : active ? [plan.circuitType] : [])
    if (parts.filter(p=>p.kind===kind).length!==1) throw Error("本测试台需一颗 "+kind)
  if (general) for (const {net} of plan.contract.checks) if (!nets.has(net)) throw Error("缺少测量节点："+net)
  for (const net of [general ? plan.contract.source.net : "in","0",...groupNets,...(active && plan.circuitType!=="led"?["gpio"]:[])]) if (!external.has(net))
    throw Error("接口上缺少 " + net + "。若分支节点使用了别名，把接口和分支各引脚统一改为冻结的目标名称：" + groupNets.join(", "))
  for (const [net,count] of nets) if (count < 2) {
    const pin = parts.find(p => p.pins.includes(net))
    throw Error("悬空网络 " + net + " 只接到 " + pin.ref + "." + (pin.pins.indexOf(net)+1) +
      "。每个网络至少连接两个实物引脚，外部信号源与负载不算。检查回流路径、拓扑和引脚名称后重新提交。输出目标：" + groupNets.join(", "))
  }
  const layout = parts.length>20 ? placeChannels(parts) : undefined
  return {catalog:true, testbench:active || general ? plan : {sourceOhm:50,loadOhm:1e6,fullScale:5,outputs:plan.outputs}, parts,
    ...(layout ? {layout} : {})}
}
