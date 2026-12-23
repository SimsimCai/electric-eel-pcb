import JSZip from "jszip"

const schematicPath = "sch/Schematic1/P1.esch2"
const boardPath = "pcb/PCB1.epcb2"
const mil = mm => Math.round(mm / 0.0254 * 1e5) / 1e5
const netName = net => net === "0" ? "GND" : net.toUpperCase()

// Earlier library documents are opaque. Only edit the last document of the requested type.
function documentRecords(text, expected) {
  const rows = text.trimEnd().split("\n").map(line => {
    const split = line.indexOf("||")
    const header = JSON.parse(line.slice(0, split))
    const body = line.slice(split + 2).replace(/\|$/, "")
    return {header, body: body ? JSON.parse(body) : null}
  })
  const start = rows.findLastIndex(r => r.header.type === "DOCHEAD")
  if (rows[start].body.docType !== expected) throw Error("Unexpected native document")
  const entries = rows.slice(start)
  let ticket = Math.max(...rows.map(r => r.header.ticket))
  function append(type, body, explicitId) {
    ticket++
    const id = explicitId ?? "ac000000" + ticket.toString(16).padStart(8, "0")
    rows.push({header: {type, ticket, id}, body})
    return id
  }
  function serialize() {
    return rows.map(r => JSON.stringify(r.header) + "||" + (r.body ? JSON.stringify(r.body) : "") + "|\n").join("")
  }
  return {entries, rows, append, serialize}
}

// Instantiate only the selected devices. Library documents and the drawing frame stay intact.
export async function instantiateLibrary(bytes, design) {
  const zip = await JSZip.loadAsync(bytes)
  for (const [path, type] of [[schematicPath,"SCH_PAGE"],[boardPath,"PCB"]]) {
    const doc = documentRecords(await zip.file(path).async("string"),type)
    const refs = doc.entries.filter(r => r.header.type === "ATTR" && r.body.key === "Designator" && /^[RCJDQ]\d+$/.test(r.body.value))
    const owners = new Set(refs.map(r=>r.body.parentId))
    const instanceRows = doc.entries.filter(({header,body}) => owners.has(header.id) || owners.has(body?.parentId) ||
      (header.type==="PAD_NET" && owners.has(JSON.parse(header.id)[1])))
    const removed = new Set(instanceRows)
    for (let i=doc.rows.length-1;i>=0;i--) if (removed.has(doc.rows[i])) doc.rows.splice(i,1)
    for (const [index,p] of design.parts.entries()) {
      const sample = refs.find(r=>r.body.value===p.sample).body.parentId
      const original = instanceRows.find(r=>r.header.id===sample).body
      const number = {R:100,C:200,J:300,D:400,Q:500}[p.ref[0]] + Number(p.ref.slice(1))
      const id = "ab000000" + number.toString(16).padStart(8,"0")
      const body = structuredClone(original)
      const dx = type==="SCH_PAGE" ? 140+(index%4)*210-original.x : 0
      const dy = type==="SCH_PAGE" ? 400-Math.floor(index/4)*140-original.y : 0
      body.x += dx
      body.y += dy
      if (type === "PCB") {
        body.attrs["Unique ID"] = "gge" + number
        body.attrs["Channel ID"] = "$1I" + (number+1)
        body.pinSwapInfo = Object.fromEntries(Object.entries(body.pinSwapInfo ?? {}).map(([key,v])=>[key.replace(sample,id),v]))
      }
      doc.append("COMPONENT",body,id)
      for (const r of instanceRows.filter(r=>r.body?.parentId===sample)) {
        const a = {...r.body,parentId:id}
        if (a.key==="Designator") a.value=p.ref
        if (a.key==="Unique ID") a.value="gge"+number
        if (a.key==="Channel ID") a.value="$1I"+(number+1)
        if (a.x!=null) a.x+=dx
        if (a.y!=null) a.y+=dy
        if (type==="PCB" && a.key==="Designator") {
          const lowerRC = !design.testbench.circuitType && p.y < 0
          const [labelX,labelY] = p.kind==="pinheader" ? [-4,2.3] : lowerRC ? [3.1,-0.4] : [1.9,0.8]
          a.x = body.x + mil(labelX)
          a.y = body.y + mil(labelY)
        }
        doc.append(r.header.type,a,type==="PCB" ? r.header.id.replace(sample,id) : undefined)
      }
      for (const r of instanceRows.filter(r=>r.header.type==="PAD_NET" && JSON.parse(r.header.id)[1]===sample)) {
        doc.append("PAD_NET",{...r.body},r.header.id.replace(sample,id))
      }
    }
    zip.file(path,doc.serialize(),{date:zip.file(path).date,createFolders:false})
  }
  return zip.generateAsync({type:"uint8array"})
}

// For a verified same-footprint swap only the target device identity can change.
export async function patchNativePart(original, candidate, ref) {
  const source = await JSZip.loadAsync(original)
  const next = await JSZip.loadAsync(candidate)
  for (const [path,type] of [[schematicPath,"SCH_PAGE"],[boardPath,"PCB"]]) {
    const before = documentRecords(await source.file(path).async("string"),type)
    const after = documentRecords(await next.file(path).async("string"),type)
    const id = before.entries.find(r=>r.header.type==="ATTR" && r.body.key==="Designator" && r.body.value===ref).body.parentId
    for (const {header,body} of before.entries) {
      if (header.type==="COMPONENT" && header.id===id) {
        const target = after.entries.find(r=>r.header.id===id).body
        if (type==="SCH_PAGE") {
          body.partId = target.partId
          target.zIndex = body.zIndex
        } else body.attrs.DeviceName = target.attrs.DeviceName
      } else if (header.type==="ATTR" && body.parentId===id && ["Symbol","Device"].includes(body.key)) {
        body.value = after.entries.find(r=>r.header.id===header.id).body.value
      }
    }
    const patched = before.serialize()
    if (patched!==after.serialize()) throw Error("换料涉及目标器件身份以外的工程改动，已停止导出："+path)
    source.file(path,patched,{date:source.file(path).date,createFolders:false})
  }
  return source.generateAsync({type:"uint8array",compression:"DEFLATE"})
}

export async function manufacturingLayers(template, design, circuit) {
  const zip = await JSZip.loadAsync(template)
  const {rows, entries} = documentRecords(await zip.file(boardPath).async("string"), "PCB")
  const footprints = new Map()
  let footprint
  for (const {header, body} of rows) {
    if (header.type === "DOCHEAD") {
      footprint = body.docType === "FOOTPRINT" ? [] : undefined
      if (footprint) footprints.set(body.uuid, footprint)
    } else if (footprint && body) footprint.push({type: header.type, ...body})
  }
  const result = circuit.filter(e => e.type !== "pcb_solder_paste")
  for (const t of result.filter(e=>e.type==="pcb_trace")) {
    // Merge sub-0.1 mil jogs before either export. Keep port endpoints and layer transitions.
    const route = [...t.route]
    for (let i=route.length-2;i>=1;i--) {
      const a=route[i-1], b=route[i], c=route[i+1]
      if (b.start_pcb_port_id || b.end_pcb_port_id ||
          ![a,b,c].every(p=>p.route_type==="wire" && p.layer===b.layer && p.width===b.width)) continue
      if (Math.min(Math.hypot(a.x-b.x,a.y-b.y),Math.hypot(b.x-c.x,b.y-c.y))<=0.00254) route.splice(i,1)
    }
    t.route = route
  }
  const expansion = name => entries.find(r=>r.header.type==="RULE" && JSON.parse(r.header.id)[2]===name).body.ruleContext.padTopExpan
  for (const p of design.parts) {
    const attr = entries.find(r => r.header.type === "ATTR" && r.body.key === "Designator" && r.body.value === p.ref).body
    const native = entries.find(r => r.header.id === attr.parentId).body
    const fp = entries.find(r => r.header.type === "ATTR" && r.body.parentId === attr.parentId && r.body.key === "Footprint")
    const sign = p.angle === 180 ? -1 : 1
    const point = (x, y) => ({x: p.x + sign * x * 0.0254, y: p.y + sign * y * 0.0254})
    const src = circuit.find(e => e.type === "source_component" && e.name === p.ref)
    const comp = circuit.find(e => e.type === "pcb_component" && e.source_component_id === src.source_component_id)
    const common = {pcb_component_id: comp.pcb_component_id, layer: "top"}
    const start = result.length
    for (const record of footprints.get(fp.body.value)) {
      if (record.type === "PAD") {
        const pad = result.find(e => ["pcb_smtpad", "pcb_plated_hole"].includes(e.type) &&
          e.pcb_component_id === comp.pcb_component_id && e.port_hints.includes(record.num))
        const center = point(record.centerX, record.centerY)
        if (!pad || Math.hypot(center.x - pad.x, center.y - pad.y) > 0.001) throw Error("Native pad centre mismatch " + p.ref + "." + record.num)
        pad.soldermask_margin = (record.topSolderExpansion ?? expansion("solderMaskExpansion")) * 0.0254
        const paste = (record.topPasteExpansion ?? expansion("pasteMaskExpansion")) * 0.0254
        if (pad.type==="pcb_smtpad" && pad.width+2*paste>0 && pad.height+2*paste>0) {
          result.push({...common,type:"pcb_solder_paste",pcb_solder_paste_id:"paste_"+result.length,
            shape:"rect",x:pad.x,y:pad.y,width:pad.width+2*paste,height:pad.height+2*paste})
        }
      }
      if (record.type === "FILL" && record.layerId === 7) {
        const coords = record.path[0].filter(v => v !== "L")
        const points = []
        for (let i = 0; i < coords.length; i += 2) points.push(point(coords[i], coords[i+1]))
        result.push({...common, type: "pcb_solder_paste", pcb_solder_paste_id: "paste_" + result.length, shape: "polygon", points})
      }
      if (record.type === "POLY" && record.layerId === 3) {
        if (record.path[0]==="CIRCLE") {
          const [,x,y,r]=record.path
          const route=Array.from({length:33},(_,i)=>point(x+r*Math.cos(i*Math.PI/16),y+r*Math.sin(i*Math.PI/16)))
          result.push({...common,type:"pcb_silkscreen_path",pcb_silkscreen_path_id:"silk_"+result.length,route,stroke_width:record.width*0.0254})
          continue
        }
        const [x, y, command, ...values] = record.path
        const route = [point(x, y)]
        if (command === "L") {
          for (let i = 0; i < values.length; i += 2) route.push(point(values[i], values[i+1]))
        } else if (command === "ARC") {
          const [degrees, endX, endY] = values, angle = degrees * Math.PI / 180
          const cx = (x + endX)/2 - (endY - y)/(2*Math.tan(angle/2))
          const cy = (y + endY)/2 + (endX - x)/(2*Math.tan(angle/2))
          for (let i = 1; i <= 8; i++) {
            const a = angle*i/8
            route.push(point(cx+(x-cx)*Math.cos(a)-(y-cy)*Math.sin(a), cy+(x-cx)*Math.sin(a)+(y-cy)*Math.cos(a)))
          }
        } else throw Error("Unknown silkscreen path " + command)
        result.push({...common, type: "pcb_silkscreen_path", pcb_silkscreen_path_id: "silk_" + result.length, route, stroke_width: record.width*0.0254})
      }
    }
    const anchor = {x: p.x+(attr.x-native.x)*0.0254, y: p.y+(attr.y-native.y)*0.0254}
    if (design.layout) {
      // Gerber text extends down from the anchor. Native designators use a different baseline.
      const axis = p.kind==="pinheader" ? "y" : "x"
      const offset = axis==="y" ? attr.fontSize*0.0254 : 0
      for (const path of result.slice(start)) if (path.type==="pcb_silkscreen_path")
        for (const v of path.route) anchor[axis] = Math.max(anchor[axis],v[axis]+path.stroke_width/2+0.4+offset)
    }
    result.push({...common, type: "pcb_silkscreen_text", pcb_silkscreen_text_id: "label_" + p.ref, text: p.ref,
      anchor_position: anchor,
      anchor_alignment: "top_left", font_size: attr.fontSize*0.0254/0.7, ccw_rotation: 0})
  }
  return result
}

export async function nativeProject(template, design, circuit, physical) {
  if (!design.catalog && (design.parts[1].value !== 10000 || design.parts[2].value !== 15000 ||
      Math.abs(design.parts[3].value - 270e-9) > 1e-16)) throw Error("No native device fixture for these values")
  const zip = await JSZip.loadAsync(template)
  const sch = documentRecords(await zip.file(schematicPath).async("string"), "SCH_PAGE")
  const pcb = documentRecords(await zip.file(boardPath).async("string"), "PCB")
  // These desktop-generated display overrides omit defaults required by the 4.1.126 validator.
  for (const {header, body} of pcb.entries) {
    if (header.type === "PREFERENCE") body.preferenceConfig ??= ""
    if (header.type === "PRIMITIVE" && body.display === undefined) {
      const [, kind] = JSON.parse(header.id)
      const base = pcb.entries.find(r => r.header.id === JSON.stringify(["PRIMITIVE", kind]))
      body.display = kind === "DRC" ? true : base.body.display
    }
  }
  const anchors = {J1: [[85,130,-1],[85,120,-1],[85,110,-1]], R1: [[180,200,-1],[220,200,1]],
    R2: [[380,240,-1],[420,240,1]], C1: [[380,100,-1],[420,100,1]]}
  for (const p of design.parts) {
    if (design.catalog) {
      const attr = sch.entries.find(r=>r.header.type==="ATTR" && r.body.key==="Designator" && r.body.value===p.ref)
      const comp = sch.entries.find(r=>r.header.id===attr.body.parentId).body
      anchors[p.ref] = p.anchors.map(([,x,y,rot])=>{
        const outward = {0:[-1,0],90:[0,-1],180:[1,0],270:[0,1]}[rot]
        if (!outward) throw Error("符号引脚角度未验证："+p.ref)
        return [comp.x+x,comp.y+y,...outward]
      })
    }
    p.pins.forEach((net, i) => {
      const [x, y, side, vertical=0] = anchors[p.ref][i]
      const end = x + 32 * side
      const endY = y + 32 * vertical
      const wire = sch.append("WIRE", {zIndex: 1})
      sch.append("LINE", {fillColor: null, fillStyle: null, strokeColor: null, strokeStyle: null, strokeWidth: null,
        startX: x, startY: y, endX: end, endY, lineGroup: wire, yAxisDirection: "up"})
      sch.append("ATTR", {x: end, y:endY, rotation: null, color: null, fontFamily: null, fontSize: null,
        fontWeight: null, italic: null, underline: null, align: null, value: netName(net), keyVisible: false,
        valueVisible: true, key: "NET", fillColor: null, parentId: wire, zIndex: null, yAxisDirection: "up"})
    })
  }
  const padNets = pcb.entries.filter(r => r.header.type === "PAD_NET")
  if (padNets.length !== physical.pins.length) throw Error("Native pad count mismatch")
  for (const p of design.parts) {
    const attrs = pcb.entries.filter(r => r.header.type === "ATTR")
    const id = attrs.find(r => r.body.key === "Designator" && r.body.value === p.ref).body.parentId
    const comp = pcb.entries.find(r => r.header.type === "COMPONENT" && r.header.id === id).body
    const x = mil(p.x), y = mil(p.y)
    for (const {body: a} of attrs.filter(r => r.body.parentId === id && r.body.x !== null)) {
      a.x += x - comp.x
      a.y += y - comp.y
    }
    Object.assign(comp, {x, y, angle: p.angle})
    p.pins.forEach((net, i) => {
      const pin = padNets.find(r => {
        const [, parent, number] = JSON.parse(r.header.id)
        return parent === id && number === String(i + 1)
      })
      if (!pin) throw Error("Native pad missing " + p.ref + "." + (i + 1))
      pin.body.padNet = netName(net)
    })
  }
  const emptyNet = pcb.entries.find(r => r.header.type === "NET").body
  for (const net of new Set(design.parts.flatMap(p=>p.pins.map(netName)))) pcb.append("NET", {...emptyNet}, JSON.stringify(["NET", net]))
  const tracks = circuit.filter(e => e.type === "pcb_trace")
  for (const t of tracks) {
    const source = circuit.find(e => e.type === "source_trace" && e.source_trace_id === t.source_trace_id)
    const port = circuit.find(e => e.type === "pcb_port" && e.source_port_id === source.connected_source_port_ids[0])
    const net = netName(physical.pins.find(p => p.portId === port.pcb_port_id).net)
    for (let i = 1; i < t.route.length; i++) {
      const a = t.route[i-1], b = t.route[i]
      if (a.route_type === "wire" && b.route_type === "wire" && a.layer === b.layer) {
        pcb.append("LINE", {partitionId: "", groupId: 0, netName: net, layerId: {top: 1, bottom: 2}[a.layer],
          startX: mil(a.x), startY: mil(a.y), endX: mil(b.x), endY: mil(b.y), width: mil(a.width), locked: false, zIndex: -1})
      }
    }
    for (const v of circuit.filter(e => e.type === "pcb_via" && e.pcb_trace_id === t.pcb_trace_id)) {
      pcb.append("VIA", {partitionId: "", groupId: 0, netName: net, ruleName: "", centerX: mil(v.x), centerY: mil(v.y),
        holeDiameter: mil(v.hole_diameter), viaDiameter: mil(v.outer_diameter), viaType: "NORMAL", topSolderExpansion: null,
        bottomSolderExpansion: null, locked: false, unusedInnerLayers: [], propagationDelay: 0})
    }
  }
  const board = circuit.find(e => e.type === "pcb_board")
  const w = mil(board.width / 2), h = mil(board.height / 2)
  pcb.append("POLY", {partitionId: "", groupId: 0, netName: "", layerId: 11, width: mil(0.05),
    path: [-w,-h,"L",w,-h,"L",w,h,"L",-w,h,"L",-w,-h], locked: false, zIndex: -1, polyType: "BOARD_OUTLINE"})
  zip.file(schematicPath, sch.serialize(), {date: zip.file(schematicPath).date, createFolders: false})
  zip.file(boardPath, pcb.serialize(), {date: zip.file(boardPath).date, createFolders: false})
  return zip.generateAsync({type: "uint8array", compression: "DEFLATE"})
}
