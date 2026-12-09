import JSZip from "jszip"

const schematicPath = "sch/Schematic1/P1.esch2"
const boardPath = "pcb/PCB1.epcb2"
const mil = mm => Math.round(mm / 0.0254 * 1e5) / 1e5
const netName = net => ({in: "IN", out: "OUT", "0": "GND"})[net]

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
  return {entries, append, serialize}
}

export async function nativeProject(template, design, circuit, physical) {
  if (design.parts[1].value !== 10000 || design.parts[2].value !== 15000 ||
      Math.abs(design.parts[3].value - 270e-9) > 1e-16) throw Error("No native device fixture for these values")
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
    p.pins.forEach((net, i) => {
      const [x, y, side] = anchors[p.ref][i]
      const end = x + 32 * side
      const wire = sch.append("WIRE", {zIndex: 1})
      sch.append("LINE", {fillColor: null, fillStyle: null, strokeColor: null, strokeStyle: null, strokeWidth: null,
        startX: x, startY: y, endX: end, endY: y, lineGroup: wire, yAxisDirection: "up"})
      sch.append("ATTR", {x: end, y, rotation: null, color: null, fontFamily: null, fontSize: null,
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
  for (const net of ["IN", "OUT", "GND"]) pcb.append("NET", {...emptyNet}, JSON.stringify(["NET", net]))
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
  const corners = [[-w,-h],[w,-h],[w,h],[-w,h]]
  corners.forEach(([startX,startY], i) => {
    const [endX,endY] = corners[(i+1)%4]
    pcb.append("LINE", {partitionId: "", groupId: 0, netName: "", layerId: 11, startX, startY, endX, endY,
      width: 2, locked: false, zIndex: -1})
  })
  zip.file(schematicPath, sch.serialize(), {date: zip.file(schematicPath).date, createFolders: false})
  zip.file(boardPath, pcb.serialize(), {date: zip.file(boardPath).date, createFolders: false})
  return zip.generateAsync({type: "uint8array", compression: "DEFLATE"})
}
