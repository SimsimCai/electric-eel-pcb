"""Check a Universal preview APK against its pinned offline engines."""
import base64
from hashlib import sha256
import json
from pathlib import Path
import sys
from zipfile import ZipFile

apk = Path(sys.argv[1])
engine = Path(__file__).parent / "node_modules/eecircuit-engine"
with ZipFile(apk) as z:
    assert z.testzip() is None
    assert not any(n.startswith("lib/") or n.endswith((".so", ".dll", ".jnilib")) for n in z.namelist())
    assert z.read("assets/EEcircuit-LICENSE.txt") == (engine / "LICENSE").read_bytes()
    hashes = json.loads(z.read("assets/engines.json"))
    assert {"spice.wasm", "spice.mjs", "route-worker.js", "main.js", "board-check.js"} <= hashes.keys()
    for name, digest in hashes.items():
        assert sha256(z.read("assets/" + name)).hexdigest() == digest, name

    # Reconstruct the two upstream files byte-for-byte from the shipped assets.
    spice = z.read("assets/spice.mjs")
    binary = z.read("assets/spice.wasm")
    url = b"data:application/wasm;base64," + base64.b64encode(binary)
    restored = spice.replace(b'new URL("spice.wasm"', b'new URL("' + url + b'"')
    assert restored == (engine / "dist/eecircuit-engine.mjs").read_bytes()
    declaration, worker = z.read("assets/route-worker.js").split(b"\n", 1)
    assert declaration.startswith(b'const eelManifold="') and declaration.endswith(b'";')
    encoded = declaration.split(b'"')[1]
    worker = worker.replace(b'"data:application/wasm;base64,"+eelManifold', b'"data:application/wasm;base64,' + encoded + b'"')
    worker = worker.replace(b'eelManifold', b'"' + encoded + b'"')
    assert sha256(worker).hexdigest() == "360b933639f257668b96009bd7529699c29ed01237a76aed63129793d61da306"
    print(apk.name, apk.stat().st_size, sha256(apk.read_bytes()).hexdigest())
    print(len(hashes), "asset hashes OK. Both original engines reconstructed. No ABI libraries.")
