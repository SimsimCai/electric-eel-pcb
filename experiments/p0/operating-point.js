export function activeBench(design, models) {
  const plan = design.testbench
  const device = design.parts.find(p=>p.kind===plan.circuitType)
  const model = models[device.code]
  if (!model || !device.modelPins) throw Error("缺少料号对应的模型或端口映射："+device.code)
  const nodes = device.modelPins.map(n=>device.pins[n-1])
  const resistors = design.parts.filter(p=>p.kind==="resistor")
  const supply = "in", led = device.kind==="led"
  const load = resistors.find(p=>p.value===plan.loadOhm && p.pins.includes(supply) && p.pins.includes(nodes[0]))
  if (!resistors.length || (!led && !load)) throw Error(led ? "LED 缺少串联限流电阻" : "1 kΩ 实物负载须连接 5 V 的 in 与漏极")
  const sensor = "testprobe"
  if (design.parts.some(p=>p.pins.includes(sensor))) throw Error("testprobe 由测试台保留")
  const decks = (led ? [0] : [0,plan.gateVolts]).map(gate=>[
    "P1 "+device.code, ".temp "+plan.temperature, "Vstim in 0 "+plan.fullScale,
    ...(led?[]:["Vgate gpio 0 "+gate]),
    ...resistors.map(p=>[p.ref,...p.pins,p.value].join(" ")),
    "Vsense "+nodes[0]+" "+sensor+" 0",
    ["X"+device.ref,sensor,...nodes.slice(1),model.entry].join(" "),
    model.text,".op",".end"
  ].join("\n"))
  function measure(runs) {
    function value(run,key) {
      if (key==="v(0)") return 0
      const n=run.data.find(c=>c.name.toLowerCase()===key)?.values[0]
      if (!Number.isFinite(n)) throw Error("缺少工作点测量列 "+key)
      return n
    }
    const voltage=(run,net)=>value(run,"v("+net+")")
    const current=run=>value(run,"i(vsense)")
    if (led) {
      const [run]=runs, currentMa=current(run)*1000
      const forwardV=voltage(run,nodes[0])-voltage(run,nodes[1])
      const powers=resistors.map(p=>({ref:p.ref,mW:1000*(voltage(run,p.pins[0])-voltage(run,p.pins[1]))**2/p.value}))
      return {type:"led",currentMa,forwardV,powers,pass:forwardV>0 && Math.abs(currentMa-plan.targetMa)<=plan.targetMa*0.1 &&
        powers.every(p=>p.mW<=100) && powers.some(p=>p.mW>0)}
    }
    const [off,on]=runs, dropV=voltage(on,nodes[0])-voltage(on,nodes[2])
    const leakA=Math.abs((plan.fullScale-voltage(off,nodes[0]))/load.value)
    const onMa=current(on)*1000
    const offSupplyA=Math.abs(value(off,"i(vstim)"))
    const gpioInjectedA=Math.max(0,value(off,"i(vgate)"),value(on,"i(vgate)"))
    return {type:"mosfet",dropV,onMa,leakA,offSupplyA,gpioInjectedA,
      pass:dropV>=0 && dropV<=plan.maxDropV && Math.max(leakA,offSupplyA,gpioInjectedA)<=plan.maxLeakA &&
      Math.abs(onMa-1000*plan.fullScale/load.value)<=0.1}
  }
  return {decks,measure}
}
