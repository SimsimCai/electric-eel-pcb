import {checkEachPcbPortConnectedToPcbTraces, checkEachPcbTraceNonOverlapping,
  checkPadPadClearance, checkPadTraceClearance, checkViaPadClearance,
  checkViaTraceClearance, checkCopperToBoardEdgeClearance} from "@tscircuit/checks"
import {convertCircuitJsonToGerberFiles} from "circuit-json-to-gerber"
import {physicalNets, viaToSmdErrors} from "./physical.js"

function check(circuit) {
  const errors = circuit.filter(e => e.type.endsWith("_error"))
  for (const test of [checkEachPcbPortConnectedToPcbTraces, checkEachPcbTraceNonOverlapping,
    checkPadPadClearance, checkPadTraceClearance, checkViaPadClearance,
    checkViaTraceClearance, checkCopperToBoardEdgeClearance]) errors.push(...test(circuit))
  return errors
}
self.onmessage = ({data: {circuit, design}}) => {
  try {
    const trace = circuit.find(e => e.type === "pcb_trace" && e.route.length >= 2)
    if (!trace) throw Error("Router produced no copper tracks")
    const physical = physicalNets(circuit, design)
    const checks = [...check(circuit), ...physical.errors, ...viaToSmdErrors(circuit,physical.pins)]
    const cut = circuit.filter(e => e !== trace)
    const errors = [...check(cut), ...physicalNets(cut, design).errors]
    self.postMessage({checks, physical, broken: {removedTrace: trace.pcb_trace_id, errors},
      files: convertCircuitJsonToGerberFiles(circuit)})
  } catch (error) { self.postMessage({error: String(error)}) }
}
