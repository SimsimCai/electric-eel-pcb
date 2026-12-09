import {Simulation} from "./spice.mjs"

self.onmessage = async ({data: decks}) => {
  try {
    const engine = new Simulation()
    await engine.start()
    const runs = []
    for (const deck of decks) {
      engine.setNetList(deck)
      const run = await engine.runSim()
      if (!run.numPoints || engine.getError().length) throw Error(JSON.stringify(engine.getError()))
      runs.push(run)
    }
    self.postMessage({runs})
  } catch (error) {
    self.postMessage({error: String(error)})
  }
}
