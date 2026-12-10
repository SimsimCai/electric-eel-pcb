// P0 uses straight segments landing at pad centres, through vias, and two copper layers.
export function physicalNets(circuit, design) {
  const links = new Map()
  const key = (p, layer) => [layer, Math.round(p.x * 1e5), Math.round(p.y * 1e5)].join("/")
  function root(point) {
    while (links.has(point)) point = links.get(point)
    return point
  }
  function join(a, b) {
    const from = root(a), to = root(b)
    if (from !== to) links.set(from, to)
  }
  for (const t of circuit.filter(e => e.type === "pcb_trace")) {
    for (let i = 1; i < t.route.length; i++) {
      const a = t.route[i - 1], b = t.route[i]
      if (a.route_type === "wire" && b.route_type === "wire" && a.layer === b.layer) join(key(a, a.layer), key(b, b.layer))
    }
  }
  for (const p of circuit.filter(e => ["pcb_plated_hole", "pcb_via"].includes(e.type))) join(key(p, "top"), key(p, "bottom"))
  const byNet = new Map(), byCopper = new Map(), errors = [], pins = []
  for (const part of design.parts) {
    const src = circuit.find(e => e.type === "source_component" && e.name === part.ref)
    part.pins.forEach((net, i) => {
      const pin = part.ref + "." + (i + 1)
      const sp = circuit.find(e => e.type === "source_port" && e.source_component_id === src?.source_component_id && e.pin_number === i + 1)
      const port = circuit.find(e => e.type === "pcb_port" && e.source_port_id === sp?.source_port_id)
      const pads = circuit.filter(e => ["pcb_plated_hole", "pcb_smtpad"].includes(e.type) && e.pcb_port_id === port?.pcb_port_id)
      if (pads.length !== 1 || !pads[0].port_hints.includes(String(i + 1))) throw Error("Physical pad mapping " + pin)
      const [pad] = pads
      const copper = root(key(pad, pad.layer || "top"))
      if (byNet.has(net) && byNet.get(net) !== copper) errors.push("Open " + net + " at " + pin)
      if (byCopper.has(copper) && byCopper.get(copper) !== net) errors.push("Short " + net + " at " + pin)
      byNet.set(net, copper)
      byCopper.set(copper, net)
      pins.push({pin, net, x: pad.x, y: pad.y, portId: port.pcb_port_id, copper})
    })
  }
  return {errors, pins}
}

// The native 1 oz rule measures copper edge to copper edge (6 mil).
export function viaToSmdErrors(circuit, pins) {
  const byPort = new Map(pins.map(p=>[p.portId,p]))
  const bySource = new Map(circuit.filter(e=>e.type==="pcb_port").map(p=>[p.source_port_id,byPort.get(p.pcb_port_id)]))
  const netBySourceTrace = new Map(circuit.filter(e=>e.type==="source_trace").map(t=>
    [t.source_trace_id,bySource.get(t.connected_source_port_ids[0]).net]))
  const netByTrace = new Map(circuit.filter(e=>e.type==="pcb_trace").map(t=>[t.pcb_trace_id,netBySourceTrace.get(t.source_trace_id)]))
  const pads = circuit.filter(e=>e.type==="pcb_smtpad")
  const errors = []
  for (const via of circuit.filter(e=>e.type==="pcb_via")) {
    const net = netByTrace.get(via.pcb_trace_id)
    if (net===undefined) throw Error("过孔缺少走线网络："+via.pcb_via_id)
    for (const pad of pads) {
      const pin = byPort.get(pad.pcb_port_id)
      if (pin.net===net || !via.layers.includes(pad.layer)) continue
      if (pad.shape!=="rect") throw Error("未验证的 SMD 焊盘形状："+pad.shape)
      const dx = Math.max(0,Math.abs(via.x-pad.x)-pad.width/2)
      const dy = Math.max(0,Math.abs(via.y-pad.y)-pad.height/2)
      const gap = Math.hypot(dx,dy)-via.outer_diameter/2
      if (gap+1e-9<0.1524) errors.push({type:"via_smd_clearance_error",via:via.pcb_via_id,viaNet:net,
        pin:pin.pin,padNet:pin.net,actualMm:gap,minimumMm:0.1524})
    }
  }
  return errors
}
