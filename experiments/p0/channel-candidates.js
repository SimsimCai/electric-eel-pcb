// Place independent connector branches on the existing two-layer channel grid.
// Groups contain output net names. A shared branch or an unassigned part needs
// the original placement, since moving it with just one port would be ambiguous.
export function* channelCandidates(design, groups, baseline) {
  if (!design.layout || !groups.length || groups.some(g=>!g.length)) return
  const {width,height} = design.layout
  const ports = design.parts.filter(p=>p.pads.every(pad=>pad.hole))
  if (ports.length<2) return
  const rails = new Set(ports[0].pins.filter(n=>ports.every(p=>p.pins.includes(n))))
  const remaining = new Set(design.parts)
  const anchors = new Map()
  const stations = []
  for (const group of groups) {
    const branches = []
    for (const output of group) {
      const nets = new Set([output]), parts = []
      for (const net of nets) for (const part of remaining) {
        if (!part.pins.includes(net)) continue
        remaining.delete(part)
        parts.push(part)
        for (const pin of part.pins) if (!rails.has(pin)) nets.add(pin)
      }
      const headers = parts.filter(p=>ports.includes(p))
      if (headers.length!==1 || !headers[0].pins.includes(output)) return
      const [port] = headers
      const pad = port.pads.find(p=>port.pins[p.num-1]===output)
      anchors.set(output,{port,dx:pad.centerX*0.0254,dy:pad.centerY*0.0254})
      const length = [...nets].reduce((sum,n)=>sum+baseline.lengths[n],0)
      branches.push({parts:[port,...parts.filter(p=>p!==port)],length})
    }
    // Balance whole branches across rows, prioritizing long private nets on ties.
    stations.push(branches.sort((a,b)=>b.parts.length-a.parts.length || b.length-a.length))
  }
  if (remaining.size) return

  const start = -width/2+rails.size+6
  const emitted = new Set()
  for (const name of ["aligned","inside"]) {
    const positions = new Map(), rows = []
    for (const station of stations) {
      // Use the fewest rows that fit without changing the original outline.
      for (let count=1;count<=station.length;count++) {
        const buckets = Array.from({length:count},()=>[])
        for (const branch of station) {
          const lightest = buckets.reduce((a,b)=>a.flat().length<=b.flat().length ? a : b)
          lightest.push(branch.parts)
        }
        const offset = Math.floor(Math.min(...buckets.map(b=>b.flat().length-b.length))/2)
        const lanes = buckets.map(bucket=>{
          const left = bucket.filter((_,i)=>i%2===0).flatMap(b=>b.slice().reverse())
          const right = bucket.filter((_,i)=>i%2).reverse().flat()
          const all = left.concat(right)
          const parts = all.filter(p=>!ports.includes(p))
          const headers = all.filter(p=>ports.includes(p))
          if (name==="aligned") parts.splice(offset,0,...headers)
          const lane = name==="aligned" ? parts : all
          let x = start
          for (const [i,p] of lane.entries()) {
            // Preserve extra room for the preceding part's right-hand designator.
            if (i) x+=ports.includes(p) && !ports.includes(lane[i-1]) ? 10 : 8.5
            positions.set(p,{x})
          }
          return {lane,end:x,nets:new Set(lane.flatMap(p=>p.pins))}
        })
        if (lanes.some(l=>l.end>width/2-7)) continue
        rows.push(...lanes)
        break
      }
    }
    if (rows.reduce((n,r)=>n+r.lane.length,0)!==design.parts.length) continue
    // One mm per bus. The final bus stays at least 3.5 mm from the next row.
    const minimum = 1+rows.reduce((sum,r)=>sum+5+r.nets.size,0)
    if (minimum>height) continue
    const extra = Math.min(1,(height-minimum)/rows.length)
    let y = height/2-3.5
    for (const {lane,nets} of rows) {
      for (const p of lane) positions.get(p).y=y
      y-=5+extra+nets.size
    }
    const spans = groups.map(group=>{
      const points = group.map(n=>{
        const {port,dx,dy} = anchors.get(n)
        const {x,y} = positions.get(port)
        return {x:x+dx,y:y+dy}
      })
      return Math.max(...points.flatMap(a=>points.map(b=>Math.hypot(a.x-b.x,a.y-b.y))))
    })
    if (spans.some((v,i)=>v>baseline.spans[i]+0.01) || !spans.some((v,i)=>v<baseline.spans[i]-0.01)) continue

    for (const {lane,nets} of rows) {
      // The channel router joins each local bus from its leftmost to its
      // rightmost pad. Shared trunks are fixed, so only the right end changes.
      const loose = lane.filter(p=>!ports.includes(p))
      function length() {
        const xs = new Map([...nets].map(n=>[n,rails.has(n) ? [-width/2] : []]))
        for (const p of lane) for (const pad of p.pads)
          xs.get(p.pins[pad.num-1]).push(positions.get(p).x+pad.centerX*0.0254)
        return [...xs.values()].reduce((sum,v)=>sum+Math.max(...v)-Math.min(...v),0)
      }
      let best = length(), improved
      do {
        improved = false
        for (const [i,a] of loose.entries()) for (const b of loose.slice(i+1)) {
          const pa = positions.get(a), pb = positions.get(b)
          positions.set(a,pb).set(b,pa)
          const trial = length()
          if (trial<best-1e-6) {
            best=trial
            improved=true
          } else positions.set(a,pa).set(b,pb)
        }
      } while (improved)
    }
    const parts = design.parts.map(p=>({...p,...positions.get(p)}))
    const key = JSON.stringify(parts.map(p=>[p.x,p.y]))
    if (emitted.has(key)) continue
    emitted.add(key)
    yield {name,design:{...design,parts}}
  }
}
