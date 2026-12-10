const checked = r => {
  if (!r.ok) throw Error(JSON.stringify(r.error))
  return r.value
}
const directions = {left:[-1,0],right:[1,0],top:[0,1],bottom:[0,-1]}
const placed = []
for (const p of design.parts) {
  const libraryUuid = '0819f05c4eef4c71ace90d822a990e87'
  const device = checked(await eda.sch_SourcePrimitiveComponent.add({...id, libraryUuid,
    name:p.name, designator:p.ref, x:p.sch[0], y:p.sch[1]}))
  const pins = checked(await eda.sch_SourcePin.getGeometry({...id,primitiveId:device.primitiveId}))
  if (pins.length !== Object.keys(p.pins).length) throw Error('Pin count '+p.ref)
  for (const pin of pins) {
    if (!(pin.pinNumber in p.pins)) throw Error('Unknown pin '+p.ref+'.'+pin.pinNumber)
    const net = p.pins[pin.pinNumber]
    if (net === null) continue
    const [dx,dy] = directions[pin.side]
    checked(await eda.sch_SourcePrimitiveWire.add({...id,net,
      line:[pin.x,pin.y,pin.x+25*dx,pin.y+25*dy]}))
  }
  placed.push({ref:p.ref,pins:pins.length})
}
checked(await eda.sch_SourceDocument.waitForPersistReady({projectId:id.projectId,timeoutMs:30000}))
return placed
