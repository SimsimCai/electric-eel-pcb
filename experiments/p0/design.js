export function snapshot({upperOhm, lowerOhm, capNf}) {
  if (![10000, 15000].includes(upperOhm) || ![10000, 15000].includes(lowerOhm) || ![270, 330].includes(capNf)) {
    throw Error("Tool values outside whitelist")
  }
  return {
    testbench: {sourceOhm: 50, loadOhm: 1e6, fullScale: 5},
    parts: [
      {ref: "J1", kind: "pinheader", pins: ["in", "0", "out"], x: 0, y: 0, angle: 0},
      {ref: "R1", kind: "resistor", model: "R", value: upperOhm, footprint: "0603", pins: ["in", "out"], x: 0, y: 4, angle: 0},
      {ref: "R2", kind: "resistor", model: "R", value: lowerOhm, footprint: "0603", pins: ["out", "0"], x: 1.27, y: -2.5, angle: 180},
      {ref: "C1", kind: "capacitor", model: "C", value: capNf * 1e-9, footprint: "0805", pins: ["out", "0"], x: 1.27, y: -5, angle: 180}
    ]
  }
}

export function spice(design, analysis) {
  const {sourceOhm, loadOhm, fullScale} = design.testbench
  const lines = design.parts.filter(p => p.kind !== "pinheader").map(p => {
    if (p.model !== ({resistor: "R", capacitor: "C"})[p.kind]) throw Error("Missing model for " + p.ref)
    return [p.ref, ...p.pins, p.value].join(" ")
  })
  const loads = design.catalog ? design.testbench.outputs.map((o,i) => "Rload" + i + " " + o.net + " 0 " + loadOhm) : ["Rload out 0 " + loadOhm]
  return ["RC P0", ...lines, "Vstim src 0 DC " + fullScale + " AC 1",
    "Rsrc src in " + sourceOhm, ...loads, analysis, ".end"].join("\n")
}

export function boardElement(design) {
  const element = (type, props) => ({__isSerializedReactElement: true, type, props})
  const elements = []
  const nets = new Map()
  for (const p of design.parts) {
    const header = p.kind === "pinheader", capacitor = p.kind === "capacitor"
    const attrs = p.modelPins ? {} : header ? (design.catalog ? {} : {pinLabels: {pin1: "IN", pin2: "GND", pin3: "OUT"}}) :
      {[p.model === "R" ? "resistance" : "capacitance"]: p.value}
    const pads = p.pins.map((_, i) => {
      const portHints = [String(i + 1)]
      if (p.pads) {
        const pad = p.pads[i], mm = n => n * 0.0254
        const at = {portHints,pcbX:mm(pad.centerX),pcbY:mm(pad.centerY)}
        const width=mm(pad.defaultPad.width), height=mm(pad.defaultPad.height)
        if (!pad.hole && pad.defaultPad.padType === "RECT") return element("smtpad",{...at,shape:"rect",width,height})
        if (pad.hole?.holeType !== "ROUND" || !pad.plated) throw Error("Unsupported physical pad for " + p.code)
        const holeDiameter=mm(pad.hole.width)
        return element("platedhole",pad.defaultPad.padType === "RECT" ?
          {...at,holeDiameter,shape:"circular_hole_with_rect_pad",rectPadWidth:width,rectPadHeight:height} :
          {...at,holeDiameter,shape:"circle",outerDiameter:width})
      }
      if (header) {
        const hole = {portHints, pcbX: (i - 1) * 2.54, holeDiameter: 43.308 * 0.0254}
        return element("platedhole", i === 0 ?
          {...hole, shape: "circular_hole_with_rect_pad", rectPadWidth: 62 * 0.0254, rectPadHeight: 62.992 * 0.0254} :
          {...hole, shape: "circle", outerDiameter: 62.992 * 0.0254})
      }
      return element("smtpad", {shape: "rect", portHints, pcbX: (2 * i - 1) * (capacitor ? 39.37 : 29.66) * 0.0254,
        width: (capacitor ? 55.512 : 31.751) * 0.0254, height: (capacitor ? 53.15 : 34.016) * 0.0254})
    })
    elements.push(element(header || p.modelPins ? "chip" : p.kind, {key: p.ref, name: p.ref, pcbX: p.x, pcbY: p.y,
      pcbRotation: p.angle, ...attrs, children: element("footprint", {children: pads})}))
    p.pins.forEach((net, i) => {
      const pin = "." + p.ref + " > .pin" + (i + 1)
      if (nets.has(net)) elements.push(element("trace", {from: nets.get(net), to: pin}))
      nets.set(net, pin)
    })
  }
  const span = design.catalog ? Math.max(...design.parts.map(p=>Math.abs(p.x)))*2+14 : 24
  // The 0.35 mm gate/source pitch leaves 0.19 mm between two 0.16 mm tracks.
  const finePitch = design.parts.some(p => p.code === "C179868")
  return element("board", {width: Math.max(24,span)+"mm", height: "16mm", layers: 2, autorouter: "auto-local",
    minTraceWidth: finePitch ? 0.16 : 0.25, minTraceToPadEdgeClearance: finePitch ? 0.17 : 0.30,
    minViaEdgeToPadEdgeClearance: 0.20, minViaHoleDiameter: 0.3, minViaPadDiameter: 0.65, children: elements})
}
