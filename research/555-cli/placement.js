if (!await eda.pcb_Document.importChanges(undefined,true)) throw Error('Import failed')
const parts = await eda.pcb_PrimitiveComponent.getAll()
if (parts.length !== design.parts.length) throw Error('Expected 20 footprints, got '+parts.length)
const mil = mm => mm/0.0254
for (const part of parts) {
  const p = design.parts.find(p=>p.ref===part.getState_Designator())
  await eda.pcb_PrimitiveComponent.modify(part.getState_PrimitiveId(),
    {x:mil(p.pcb[0]),y:mil(p.pcb[1]),rotation:0})
}
const [w,h] = design.boardMm.map(mil)
const outline = eda.pcb_MathPolygon.createPolygon([0,0,'L',w,0,w,h,0,h,0,0])
await eda.pcb_PrimitivePolyline.create('',11,outline,4,false)
// Join the two VBUS pads behind the contact row, clear of the alignment holes.
const [jx,jy] = design.parts.find(p=>p.ref==='J1').pcb.map(mil)
const xa = jx-94.49, xb = jx+94.5, y = jy+97.405, back = y+70
for (const [x1,y1,x2,y2] of [[xa,y,xa,back],[xa,back,jx,back],[jx,back,xb,back],[xb,back,xb,y]]) {
  await eda.pcb_PrimitiveLine.create('VBUS',1,x1,y1,x2,y2,8,true)
}
// Escape on the outer side of each pad. Bottom copper carries the 5 V bus.
const behind = back*0.0254
const vias = [[8,behind],[15.6,5],[20.4,11.15],[12.7,22],[21,21.05]]
const paths = [
  [1,[[18-62.7*0.0254,5],vias[1]]],
  [1,[[18+37.4*0.0254,10+45.42*0.0254],vias[2]]],
  [1,[[14.5-29.66*0.0254,22],vias[3]]],
  [1,[[19+39.37*0.0254,22-37.4*0.0254],vias[4]]],
  [2,[vias[0],[behind,8],[12.6,8],[13.8,8],[15.6,6.2],vias[1]]],
  [2,[[13.8,8],[17.25,8],vias[2]]],
  [2,[[12.6,8],[12.6,21.9],vias[3],[20.05,22],vias[4]]]
]
for (const [x,y] of vias) await eda.pcb_PrimitiveVia.create('VBUS',mil(x),mil(y),12,25,0,null,null,true)
for (const [layer,points] of paths) for (let i=1;i<points.length;i++) {
  await eda.pcb_PrimitiveLine.create('VBUS',layer,...points[i-1].map(mil),...points[i].map(mil),8,true)
}
await eda.pcb_PrimitiveString.create(3,mil(2),mil(29.3),'J2  1+  2-', 'default',40,6,3,0,false,0,false,false)
await eda.pcb_Document.save()
return {footprints:parts.length,boardMm:design.boardMm}
