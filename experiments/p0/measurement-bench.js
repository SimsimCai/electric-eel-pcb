export function validateContract({source, loads, checks, requiredParts=[], partCount, ports, portGroups, fixedPortNets}, validNet, wish="") {
  const signal = net => validNet(net) && net !== "0"
  const positive = value => Number.isFinite(value) && value > 0
  if (!signal(source.net) || !Number.isFinite(source.dcV) || !Number.isFinite(source.resistanceOhm) || source.resistanceOhm < 0)
    throw Error("信号源需要节点、直流电压和非负串联阻抗")
  if (!Array.isArray(loads) || loads.some(l=>!signal(l.net) || !positive(l.ohms)))
    throw Error("测试台负载需要节点和正电阻值")
  if (partCount!==undefined && (!Number.isInteger(partCount) || partCount<1))
    throw Error("实物位号总数必须是正整数")
  if (ports!==undefined && (!Array.isArray(ports) || ports.some(p=>!Array.isArray(p) || !p.length || !p.every(validNet))))
    throw Error("接口约束应按物理脚号列出网络")
  if (portGroups!==undefined && (!Array.isArray(portGroups) || !portGroups.length ||
      portGroups.some(g=>!Array.isArray(g) || !g.length || g.some(n=>!loads.some(l=>l.net===n))) ||
      new Set(portGroups.flat()).size!==portGroups.flat().length))
    throw Error("每组接口须指定负载网络，同一个输出只能分组一次")
  if (fixedPortNets!==undefined && (!Array.isArray(fixedPortNets) || fixedPortNets.some(n=>!ports?.some(p=>p.includes(n)))))
    throw Error("锁定原位的接口须指定已声明的端口网络")
  if (!Array.isArray(checks) || !checks.length || checks.some(c=>
    !signal(c.net) || !["dc_voltage","ac_gain"].includes(c.kind) ||
    (c.kind==="ac_gain" ? !positive(c.hz) : c.hz!==undefined) ||
    (c.min===undefined && c.max===undefined) || (c.min!==undefined && !Number.isFinite(c.min)) ||
    (c.max!==undefined && !Number.isFinite(c.max)) || c.min>c.max))
    throw Error("每个指标须提供测量节点、类型、对应频点和有效上下限")
  if (!Array.isArray(requiredParts) || requiredParts.some(p=>
    !["led","mosfet","resistor","capacitor","pinheader"].includes(p.kind) || !Number.isInteger(p.count) || p.count<1 ||
    (p.net!==undefined && !validNet(p.net)) || (p.value!==undefined && !positive(p.value)) ||
    (p.exact!==undefined && typeof p.exact!=="boolean")))
    throw Error("requiredParts 需要目录类别和整数 count。可选 net 是单个节点。电阻电容的 value 须填欧姆或法拉数值，例如 100 nF 填 1e-7。红灯用 kind=led，省略 value。")
  const limits=checks.map(({kind,net,hz,min,max})=>({kind,net,hz,min,max}))
  const dc=limits.filter(c=>c.kind==="dc_voltage")
  // A single explicitly bounded DC magnitude implies a signed two-sided interval.
  const magnitude=wish.match(/(?:\bdc\s+(?:output\s+)?(?:voltage\s+)?magnitude\s*(?:at most|no more than|<=|≤)|直流(?:输出)?(?:电压)?(?:的)?绝对值\s*(?:不超过|至多|<=|≤))\s*(\d+(?:\.\d+)?)\s*(mV|V|毫伏|伏)(?![a-z])/i)
  if (dc.length===1 && magnitude) {
    const bound=Number(magnitude[1])*(/^(mv|毫伏)$/i.test(magnitude[2]) ? 0.001 : 1)
    dc[0].min=-bound
    dc[0].max=bound
  }
  return {...(requiredParts.length ? {requiredParts:requiredParts.map(({kind,count,net,value,exact})=>({kind,count,net,value,exact}))} : {}),
    ...(partCount!==undefined ? {partCount} : {}), ...(ports ? {ports} : {}),
    ...(portGroups ? {portGroups} : {}), ...(fixedPortNets ? {fixedPortNets} : {}),
    source:{net:source.net,dcV:source.dcV,resistanceOhm:source.resistanceOhm},
    loads:loads.map(({net,ohms})=>({net,ohms})),checks:limits}
}

export function measurementBench(design, models) {
  const {source,loads,checks} = design.testbench.contract
  const lines = ["Measured design", "Vstim "+(source.resistanceOhm ? "_src" : source.net)+" 0 DC "+source.dcV+" AC 1"]
  if (source.resistanceOhm) lines.push("Rsource _src "+source.net+" "+source.resistanceOhm)
  loads.forEach((load,i)=>lines.push("Rload"+i+" "+load.net+" 0 "+load.ohms))
  const definitions = new Set()
  for (const p of design.parts) {
    if (p.kind==="pinheader") continue
    if (p.kind==="resistor" || p.kind==="capacitor") {
      lines.push([p.ref,...p.pins,p.value].join(" "))
    } else {
      const model = models[p.code]
      if (!model || !p.modelPins) throw Error("缺少已核准的模型或脚号："+p.ref)
      lines.push(["X"+p.ref,...p.modelPins.map(i=>p.pins[i-1]),model.entry].join(" "))
      definitions.add(model.text)
    }
  }
  const analyses = checks.map(c=>c.kind==="dc_voltage" ? ".op" : ".ac lin 2 "+c.hz+" "+(c.hz*1.01))
  const unique = [...new Set(analyses)]
  const decks = unique.map(a=>[...lines,...definitions,a,".end"].join("\n"))
  function measure(runs) {
    const readings = checks.map((check,i)=>{
      const data = runs[unique.indexOf(analyses[i])].data
      const first = data.find(col=>col.name.toLowerCase()==="v("+check.net+")")?.values[0]
      let value = first
      if (check.kind==="ac_gain") {
        const f = data.find(col=>col.type==="frequency")?.values[0]
        if (Math.abs((f?.real ?? f)/check.hz-1)>1e-8 || !Number.isFinite(f?.real ?? f)) throw Error("AC 频点不匹配")
        value = Math.hypot(first?.real,first?.img)
      }
      if (!Number.isFinite(value)) throw Error("仿真未返回有效的 "+check.kind+"："+check.net)
      return {...check,value,pass:(check.min===undefined || value>=check.min) && (check.max===undefined || value<=check.max)}
    })
    const op=runs[unique.indexOf(".op")]
    const ledBias=op && design.parts.filter(p=>p.kind==="led").map(p=>{
      const [anode,cathode]=p.modelPins.map(i=>p.pins[i-1])
      const volts=n=>n==="0" ? 0 : op.data.find(col=>col.name.toLowerCase()==="v("+n+")")?.values[0]
      const forwardV=volts(anode)-volts(cathode)
      if (!Number.isFinite(forwardV)) throw Error("缺少 LED 工作点："+p.ref)
      return {ref:p.ref,anode,cathode,forwardV}
    })
    return {type:"measurements",readings,...(ledBias?.length ? {ledBias} : {}),pass:readings.every(r=>r.pass)}
  }
  return {decks,measure}
}

// Two-node nodal admittance estimate for small passive networks. The submitted
// pin graph decides which branch a part belongs to. ngspice still decides pass.
export function passiveChoices(design, candidates, readings) {
  const {source,loads,checks} = design.testbench.contract
  const results=[]
  for (const net of new Set(readings.filter(r=>!r.pass).map(r=>r.net))) {
    const parts=design.parts.filter(p=>p.kind!=="pinheader" && p.pins.includes(net))
    if (net===source.net || parts.length<1 || parts.length>3 || parts.some(p=>
      !["resistor","capacitor"].includes(p.kind) || p.pins.some(n=>!["0",source.net,net].includes(n)))) continue
    const options=twoNodeChoices(parts,source,loads.filter(l=>l.net===net),checks.filter(c=>c.net===net),candidates)
    if (options.length) results.push({net,options})
  }
  return results
}

function twoNodeChoices(parts,source,loads,checks,candidates) {
  const loadG = loads.reduce((s,l)=>s+1/l.ohms,0)
  let combinations=[[]]
  for (const part of parts) {
    const options=candidates.filter(c=>c.kind===part.kind)
    combinations=combinations.flatMap(combo=>options.map(p=>[...combo,p]))
  }
  const choices = []
  for (const pair of combinations) {
    const values=checks.map(c=>{
      // A is the input shunt, B the output shunt and X the coupling branch.
      const g=[0,loadG,0], b=[0,0,0]
      parts.forEach((p,i)=>{
        if (p.pins[0]===p.pins[1]) return
        const k=p.pins.includes("0") ? (p.pins.includes(source.net)?0:1) : 2
        if (p.kind==="resistor") g[k]+=1/pair[i].value
        else b[k]+=2*Math.PI*(c.hz??0)*pair[i].value
      })
      // Vout/Vsrc = X / (B+X + Rs*(A*B+A*X+B*X)).
      let real=g[1]+g[2], imag=b[1]+b[2]
      for (const [i,j] of [[0,1],[0,2],[1,2]]) {
        real+=source.resistanceOhm*(g[i]*g[j]-b[i]*b[j])
        imag+=source.resistanceOhm*(g[i]*b[j]+b[i]*g[j])
      }
      return c.kind==="dc_voltage" ? source.dcV*g[2]/real : Math.hypot(g[2],b[2])/Math.hypot(real,imag)
    })
    if (values.every((v,i)=>Number.isFinite(v) && v>=(checks[i].min??-Infinity) && v<=(checks[i].max??Infinity))) {
      choices.push({parts:parts.map((p,i)=>({ref:p.ref,code:pair[i].code,value:pair[i].value})),predicted:values})
    }
  }
  const changes=c=>c.parts.filter((p,i)=>p.code!==parts[i].code).length
  return choices.filter(c=>changes(c)>0).sort((a,b)=>changes(a)-changes(b)).slice(0,3)
}
