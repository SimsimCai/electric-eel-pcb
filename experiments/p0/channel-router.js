// Dimensions in mm. Each component row has a separate bank of bottom-layer
// tracks. Only nets present in multiple rows need a top-layer spine at left.
const columns = 12, columnPitch = 10, busPitch = 1
const layers = ["top","bottom"]

export function placeChannels(parts) {
  const rows = [], used = new Set(), shared = new Set()
  for (let i=0; i<parts.length; i+=columns) {
    const row = parts.slice(i,i+columns)
    const nets = new Set(row.flatMap(p=>p.pins))
    for (const net of nets) {
      if (used.has(net)) shared.add(net)
      used.add(net)
    }
    rows.push({parts:row, height:6+nets.size*busPitch})
  }
  const width = Math.min(parts.length,columns)*columnPitch + shared.size*busPitch + 4
  const height = rows.reduce((sum,row)=>sum+row.height,1)
  let y = height/2 - 3.5
  for (const row of rows) {
    for (const [i,p] of row.parts.entries()) {
      if (p.kind==="mosfet") throw Error("通道布线暂不支持细间距 MOSFET："+p.ref)
      p.x = -width/2 + shared.size*busPitch + 6 + i*columnPitch
      p.y = y
      p.angle = 0
    }
    y -= row.height
  }
  return {width,height}
}

export function routeChannels(design) {
  const subcircuit_id = "subcircuit_source_group_0", source_group_id = "source_group_0"
  const circuit = [
    {type:"source_group",source_group_id,subcircuit_id,is_subcircuit:true},
    {type:"source_board",source_board_id:"source_board_0",source_group_id},
    {type:"pcb_board",pcb_board_id:"pcb_board_0",source_board_id:"source_board_0",subcircuit_id,
      center:{x:0,y:0},...design.layout,thickness:1.6,num_layers:2,material:"fr4",
      min_trace_width:0.25,min_via_hole_diameter:0.3,min_via_pad_diameter:0.65,
      min_via_hole_edge_to_via_hole_edge_clearance:0.1,min_via_edge_to_pad_edge_clearance:0.2,
      min_trace_to_hole_edge_clearance:0.2,min_trace_to_pad_edge_clearance:0.3,
      min_pad_edge_to_pad_edge_clearance:0.1,min_plated_hole_drill_edge_to_drill_edge_clearance:0.15,
      min_board_edge_clearance:0.2}
  ]
  const nets = new Map(), rowCounts = new Map()
  let portIndex = 0
  for (const [index,p] of design.parts.entries()) {
    const source_component_id = "source_component_"+index, pcb_component_id = "pcb_component_"+index
    const model = p.kind==="resistor" ? {ftype:"simple_resistor",resistance:p.value} :
      p.kind==="capacitor" ? {ftype:"simple_capacitor",capacitance:p.value} : {ftype:"simple_chip"}
    circuit.push({type:"source_component",source_component_id,source_group_id,name:p.ref,...model})
    const center = {x:p.x,y:p.y}
    const extent = axis=>Math.max(...p.pads.map(pad=>
      (2*Math.abs(pad[axis==="width"?"centerX":"centerY"])+pad.defaultPad[axis])*0.0254))
    circuit.push({type:"pcb_component",pcb_component_id,source_component_id,subcircuit_id,
      center,footprint_origin:center,width:extent("width"),height:extent("height"),layer:"top",rotation:0})
    for (const pad of p.pads) {
      const pin_number = Number(pad.num), net = p.pins[pin_number-1]
      const x = p.x + pad.centerX*0.0254, y = p.y + pad.centerY*0.0254
      const width = pad.defaultPad.width*0.0254, height = pad.defaultPad.height*0.0254
      const source_port_id = "source_port_"+portIndex, pcb_port_id = "pcb_port_"+portIndex
      const port_hints = [pad.num]
      circuit.push({type:"source_port",source_port_id,source_component_id,subcircuit_id,
        name:"pin"+pin_number,pin_number,port_hints})
      circuit.push({type:"pcb_port",pcb_port_id,pcb_component_id,source_port_id,subcircuit_id,
        x,y,layers:pad.hole ? layers : ["top"]})
      const common = {x,y,pcb_port_id,pcb_component_id,subcircuit_id,port_hints,is_covered_with_solder_mask:false}
      if (pad.hole) {
        const shape = pad.defaultPad.padType==="RECT" ?
          {shape:"circular_hole_with_rect_pad",hole_shape:"circle",pad_shape:"rect",
            rect_pad_width:width,rect_pad_height:height,rect_border_radius:0,rect_ccw_rotation:0} :
          {shape:"circle",outer_diameter:width}
        circuit.push({type:"pcb_plated_hole",pcb_plated_hole_id:"pcb_plated_hole_"+portIndex,
          ...common,...shape,layers,hole_diameter:pad.hole.width*0.0254})
      } else {
        circuit.push({type:"pcb_smtpad",pcb_smtpad_id:"pcb_smtpad_"+portIndex,...common,
          shape:"rect",layer:"top",width,height})
      }
      portIndex++
      if (!nets.has(net)) nets.set(net,new Map())
      const rows = nets.get(net)
      if (!rows.has(p.y)) {
        const slot = rowCounts.get(p.y) ?? 0
        rows.set(p.y,{bus:p.y-2.5-slot*busPitch,pins:[]})
        rowCounts.set(p.y,slot+1)
      }
      rows.get(p.y).pins.push({x,y,pcb_port_id,source_port_id})
    }
  }

  const wire = (x,y,layer)=>({route_type:"wire",x,y,layer,width:0.25})
  let traceIndex = 0, viaIndex = 0, spineIndex = 0
  for (const [net,rows] of nets) {
    const source_trace_id = "source_trace_"+net
    const ports = [...rows.values()].flatMap(row=>row.pins.map(p=>p.source_port_id))
    circuit.push({type:"source_trace",source_trace_id,subcircuit_id,connected_source_port_ids:ports,
      connected_source_net_ids:[],display_name:net})
    function trace() {
      const item = {type:"pcb_trace",pcb_trace_id:"pcb_trace_"+traceIndex++,subcircuit_id,
        source_trace_id,connection_name:net,route:[],connectsTo:[]}
      circuit.push(item)
      return item
    }
    function via(t,x,y,from_layer,to_layer) {
      const pcb_via_id = "pcb_via_"+viaIndex++
      circuit.push({type:"pcb_via",pcb_via_id,pcb_trace_id:t.pcb_trace_id,subcircuit_id,
        x,y,layers,from_layer,to_layer,outer_diameter:0.65,hole_diameter:0.3})
      t.route.push(wire(x,y,from_layer),{route_type:"via",x,y,from_layer,to_layer,
        via_diameter:0.65,via_hole_diameter:0.3},wire(x,y,to_layer))
      return pcb_via_id
    }
    const spine = rows.size>1 ? trace() : null
    const spineX = spine ? -design.layout.width/2+1.5+spineIndex++*busPitch : null
    for (const {bus,pins} of rows.values()) {
      pins.sort((a,b)=>b.x-a.x)
      const main = trace()
      for (const [i,p] of pins.entries()) {
        if (!spine && i===pins.length-1) {
          via(main,p.x,bus,"bottom","top")
          main.route.push({...wire(p.x,p.y,"top"),end_pcb_port_id:p.pcb_port_id})
          main.connectsTo.push(p.pcb_port_id)
        } else {
          const branch = i===0 ? main : trace()
          branch.route.push({...wire(p.x,p.y,"top"),start_pcb_port_id:p.pcb_port_id})
          branch.connectsTo.push(p.pcb_port_id)
          const join = via(branch,p.x,bus,"top","bottom")
          if (i>0) {
            // Split the bus at every via centre for both the native PCB and physicalNets.
            main.route.push(wire(p.x,bus,"bottom"))
            branch.connectsTo.push(join)
          }
        }
      }
      if (spine) {
        const join = via(main,spineX,bus,"bottom","top")
        main.connectsTo.push(join)
        spine.route.push(wire(spineX,bus,"top"))
        spine.connectsTo.push(join)
      }
    }
  }
  return circuit
}
